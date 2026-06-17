package settingdust.janet.classtransform;

import com.janetfilter.core.commons.DebugInfo;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import settingdust.janet.classtransform.compile.EcjCompilationResult;
import settingdust.janet.classtransform.compile.IsolatedEcjRuntimeCompiler;
import settingdust.janet.classtransform.compile.JavaSourceUnit;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadata;

import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;

final class InstrumentationSourceRuntime implements ClassFileTransformer {
    private final Path compiledOutputDir;
    private final ClassLoader pluginClassLoader;
    private final SourceIndexManager sourceIndexManager;
    private final IsolatedEcjRuntimeCompiler compiler;
    private final RuntimeClassProvider classProvider;
    private final Object managerLock = new Object();
    private final Map<RuntimePolicyKeys.CompileCacheKey, CompileOutcome> compileCache = new ConcurrentHashMap<RuntimePolicyKeys.CompileCacheKey, CompileOutcome>();
    private final KeyedOnce<RuntimePolicyKeys.RegistrationKey> registrationOnce = new KeyedOnce<RuntimePolicyKeys.RegistrationKey>();
    private final Map<String, byte[]> compiledClassBytes = new ConcurrentHashMap<String, byte[]>();
    private final Map<String, byte[]> registeredRuntimeTransformers = new ConcurrentHashMap<String, byte[]>();
    private volatile TransformerManager transformerManager;
    private volatile long appliedSnapshotVersion;

    InstrumentationSourceRuntime(final Path sourceRoot, final Path compiledOutputDir, final ClassLoader pluginClassLoader, final SourceIndexManager sourceIndexManager) {
        this(sourceRoot, compiledOutputDir, pluginClassLoader, sourceIndexManager, java.util.Collections.<Path>emptyList(), null);
    }

    InstrumentationSourceRuntime(final Path sourceRoot, final Path compiledOutputDir, final ClassLoader pluginClassLoader, final SourceIndexManager sourceIndexManager, final List<Path> ecjRuntimeFallbackCandidates, final String pluginEntry) {
        this.compiledOutputDir = compiledOutputDir;
        this.pluginClassLoader = pluginClassLoader;
        this.sourceIndexManager = sourceIndexManager;
        this.compiler = new IsolatedEcjRuntimeCompiler(compiledOutputDir, pluginClassLoader, ecjRuntimeFallbackCandidates, pluginEntry);
        this.classProvider = new RuntimeClassProvider(sourceRoot, compiledOutputDir, pluginClassLoader);
        this.transformerManager = newManager();
        final SourceIndexSnapshot startupSnapshot = sourceIndexManager.replaceSnapshot().getSnapshot();
        this.appliedSnapshotVersion = startupSnapshot.getVersion();
        logRecognizedRuntimeJavaTransformers(startupSnapshot);
    }

    SourceIndexRefreshResult rescanSources() {
        return sourceIndexManager.replaceSnapshot();
    }

    void install(final Instrumentation instrumentation) {
        instrumentation.addTransformer(this, instrumentation.isRetransformClassesSupported());
        logStartupDiagnosticsMarker(sourceIndexManager.currentSnapshot());
    }

    @Override
    public byte[] transform(final ClassLoader loader, final String className, final Class<?> classBeingRedefined, final ProtectionDomain protectionDomain, final byte[] classfileBuffer) {
        if (className == null) {
            return null;
        }
        final RuntimePolicyKeys.TransformDispatchKey dispatchKey = RuntimePolicyKeys.transformDispatchKey(className, loader);
        final String targetClassName = dispatchKey.getNormalizedTargetClassName();
            final SourceIndexSnapshot snapshot = sourceIndexManager.currentSnapshot();
        try {
            reconcile(snapshot);
            ensureRegistered(snapshot, targetClassName, loader);
            final byte[] transformed;
            try (RuntimeClassProvider.Scope ignored = classProvider.enter(targetClassName, classfileBuffer, loader, compiledClassBytes)) {
                transformed = transformerManager.transform(loader, targetClassName, classBeingRedefined, protectionDomain, classfileBuffer);
            }
            if (transformed != null) {
                DebugInfo.info("ClassTransform transform applied: target=" + targetClassName + ", loader=" + identityKey(loader) + ", originalLength=" + byteLength(classfileBuffer) + ", newLength=" + byteLength(transformed));
            }
            return transformed;
        } catch (final RuntimeException e) {
            DebugInfo.error("Failed to apply runtime Java ClassTransform transformers to " + targetClassName, e);
            throw e;
        } catch (final Exception e) {
            DebugInfo.error("Failed to apply runtime Java ClassTransform transformers to " + targetClassName, e);
            throw new IllegalStateException("Failed to apply runtime Java transformers for " + targetClassName, e);
        }
    }

    private void reconcile(final SourceIndexSnapshot snapshot) {
        if (appliedSnapshotVersion == snapshot.getVersion()) {
            return;
        }
        synchronized (managerLock) {
            if (appliedSnapshotVersion == snapshot.getVersion()) {
                return;
            }
            final long previousVersion = appliedSnapshotVersion;
            compileCache.clear();
            registrationOnce.clear();
            compiledClassBytes.clear();
            registeredRuntimeTransformers.clear();
            clearGeneratedClassFiles();
            transformerManager = newManager();
            appliedSnapshotVersion = snapshot.getVersion();
            DebugInfo.info("ClassTransform runtime Java snapshot reconciled: previousGeneration=" + previousVersion + ", newGeneration=" + snapshot.getVersion() + ", reason=snapshot-generation-changed");
        }
    }

    private void ensureRegistered(final SourceIndexSnapshot snapshot, final String targetClassName, final ClassLoader loader) {
        final List<TransformerSourceMetadata> matchingSources = snapshot.findByTarget(targetClassName);
        if (matchingSources.isEmpty()) {
            return;
        }
        DebugInfo.info("ClassTransform runtime Java target-hit: target=" + targetClassName + ", sourceCount=" + matchingSources.size() + ", loader=" + identityKey(loader) + ", generation=" + snapshot.getVersion());
        for (final TransformerSourceMetadata metadata : matchingSources) {
            if (!isRecognizedRuntimeJavaTransformer(metadata)) {
                DebugInfo.info("ClassTransform runtime Java compile skipped: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", reason=unrecognized-runtime-transformer");
                continue;
            }
            final RuntimePolicyKeys.CompileCacheKey compileKey = compileCacheKey(snapshot, metadata, loader);
            final CompileOutcome cachedOutcome = compileCache.get(compileKey);
            if (cachedOutcome != null) {
                DebugInfo.info("ClassTransform runtime Java compile skipped: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", reason=" + (cachedOutcome.isSuccess() ? "compile-cache-hit" : "previous-compile-failure"));
            }
            final CompileOutcome outcome = compileCache.computeIfAbsent(compileKey, key -> compile(targetClassName, metadata, key, loader));
            if (!outcome.isSuccess()) {
                continue;
            }
            final RuntimePolicyKeys.RegistrationKey registrationKey = RuntimePolicyKeys.registrationKey(
                compileKey.getSourceFingerprint(),
                targetClassName,
                loader,
                outcome.getTransformerBinaryName()
            );
            final boolean registered = registrationOnce.run(registrationKey, () -> {
                registerCompiledTransformer(targetClassName, metadata, outcome, loader);
                return null;
            });
            if (!registered) {
                DebugInfo.info("ClassTransform runtime Java transformer registration skipped: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", generatedTransformer=" + outcome.getTransformerBinaryName() + ", reason=registration-once");
            }
        }
    }

    private RuntimePolicyKeys.CompileCacheKey compileCacheKey(final SourceIndexSnapshot snapshot, final TransformerSourceMetadata metadata, final ClassLoader loader) {
        return RuntimePolicyKeys.compileCacheKey(
            sourceFingerprint(snapshot, metadata),
            loader,
            RuntimePolicyKeys.CompilerVisibilityDomain.of(targetLoaderDependencies(loader)),
            metadataFingerprint(snapshot, metadata)
        );
    }

    private CompileOutcome compile(final String targetClassName, final TransformerSourceMetadata metadata, final RuntimePolicyKeys.CompileCacheKey compileKey, final ClassLoader loader) {
        final String sourceText = readSourceText(metadata.getSourcePath());
        if (sourceText == null) {
            DebugInfo.warn("ClassTransform runtime Java compile skipped: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", reason=missing-source");
            return CompileOutcome.skipped();
        }
        final String generatedBinaryName = generatedTransformerBinaryName(metadata, compileKey);
        final JavaSourceUnit sourceUnit = new JavaSourceUnit(metadata.getSourcePath().toString(), rewritePrimaryBinaryName(sourceText, generatedBinaryName));
        DebugInfo.info("ClassTransform ECJ compile start: source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", generatedTransformer=" + generatedBinaryName);
        final EcjCompilationResult result = compiler.compile(java.util.Collections.singletonList(sourceUnit), compiledClassBytes, targetLoaderDependencies(loader));
        if (!result.isSuccess()) {
            final CompileFailurePolicy.CompileFailureDecision decision = CompileFailurePolicy.skipAndContinue(compileKey, metadata.getSourcePath(), loader, result);
            for (final String message : decision.getDiagnosticMessages()) {
                DebugInfo.error(message);
            }
            return CompileOutcome.failed();
        }
        DebugInfo.info("ClassTransform ECJ compile success: source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", generatedTransformer=" + generatedBinaryName + ", generatedClassCount=" + result.getClassBytes().size() + ", diagnostics=" + diagnosticSummary(result));
        writeCompiledClasses(result);
        return CompileOutcome.success(generatedBinaryName, result.getClassBytes());
    }

    private void registerCompiledTransformer(final String targetClassName, final TransformerSourceMetadata metadata, final CompileOutcome outcome, final ClassLoader loader) {
        final byte[] transformerBytes = outcome.getClassBytes().get(outcome.getTransformerBinaryName());
        if (transformerBytes == null) {
            DebugInfo.warn("ClassTransform runtime Java transformer registration skipped missing bytecode: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", generatedTransformer=" + outcome.getTransformerBinaryName());
            return;
        }
        synchronized (managerLock) {
            registeredRuntimeTransformers.put(outcome.getTransformerBinaryName(), transformerBytes);
            transformerManager = newManager();
        }
        DebugInfo.info("ClassTransform runtime Java transformer registration: target=" + targetClassName + ", source=" + metadata.getSourcePath() + ", loader=" + identityKey(loader) + ", generatedTransformer=" + outcome.getTransformerBinaryName());
    }

    private TransformerManager newManager() {
        final TransformerManager manager = new TransformerManager(classProvider);
        manager.addTransformerPreprocessor(new MixinsTranslator());
        registerPrecompiledTransformers(manager);
        final List<String> transformerClassNames = new ArrayList<String>(registeredRuntimeTransformers.keySet());
        java.util.Collections.sort(transformerClassNames);
        for (final String transformerClassName : transformerClassNames) {
            manager.addTransformer(net.lenni0451.classtransform.utils.ASMUtils.fromBytes(registeredRuntimeTransformers.get(transformerClassName)), true, false);
        }
        return manager;
    }

    private void registerPrecompiledTransformers(final TransformerManager manager) {
        final Set<String> registeredClassNodeNames = new LinkedHashSet<String>();
        for (final Map.Entry<String, java.util.function.Supplier<byte[]>> entry : classProvider.getAllClasses().entrySet()) {
            final ClassNode classNode = net.lenni0451.classtransform.utils.ASMUtils.fromBytes(entry.getValue().get());
            if (!registeredClassNodeNames.add(classNode.name)) {
                continue;
            }
            manager.addTransformer(classNode, true, false);
            final List<String> targetClassNames = targetClassNames(classNode);
            DebugInfo.info("ClassTransform recognized precompiled transformer: transformer=" + classNode.name.replace('/', '.') + ", targetCount=" + targetClassNames.size() + ", targets=" + formatTargets(targetClassNames));
        }
    }

    private void writeCompiledClasses(final EcjCompilationResult result) {
        for (final Map.Entry<String, byte[]> entry : result.getClassBytes().entrySet()) {
            compiledClassBytes.put(entry.getKey(), entry.getValue());
            final Path classFile = compiledOutputDir.resolve(entry.getKey().replace('.', '/') + ".class");
            try {
                Files.createDirectories(classFile.getParent());
                Files.write(classFile, entry.getValue());
            } catch (final IOException e) {
                throw new IllegalStateException("Failed to write compiled transformer class " + classFile, e);
            }
        }
    }

    private void clearGeneratedClassFiles() {
        if (!Files.isDirectory(compiledOutputDir)) {
            return;
        }
        try (java.util.stream.Stream<Path> paths = Files.walk(compiledOutputDir)) {
            final List<Path> classFiles = new ArrayList<Path>();
            paths
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".class"))
                .forEach(classFiles::add);
            for (final Path classFile : classFiles) {
                Files.deleteIfExists(classFile);
            }
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to clear stale generated transformer classes in " + compiledOutputDir, e);
        }
    }

    private List<ClassLoader> targetLoaderDependencies(final ClassLoader loader) {
        final List<ClassLoader> classLoaders = new ArrayList<ClassLoader>();
        if (loader != null) {
            classLoaders.add(loader);
        }
        if (pluginClassLoader != null && pluginClassLoader != loader) {
            classLoaders.add(pluginClassLoader);
        }
        return classLoaders;
    }

    private static String sourceFingerprint(final SourceIndexSnapshot snapshot, final TransformerSourceMetadata metadata) {
        final String fingerprint = snapshot.getSourceHash(metadata.getSourcePath());
        if (fingerprint != null) {
            return fingerprint;
        }
        final String metadataFingerprint = metadataFingerprint(snapshot, metadata);
        return metadataFingerprint == null ? "missing:" + metadata.getSourcePath().toAbsolutePath().normalize() : metadataFingerprint;
    }

    private static String metadataFingerprint(final SourceIndexSnapshot snapshot, final TransformerSourceMetadata metadata) {
        final String fingerprint = snapshot.getMetadataFingerprint(metadata.getSourcePath());
        return fingerprint == null ? String.valueOf(metadata.getTransformerClassName()) + metadata.getTargetClassNames() + metadata.getDiagnostics() : fingerprint;
    }

    private static String readSourceText(final Path sourcePath) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return new String(Files.readAllBytes(sourcePath), StandardCharsets.UTF_8);
            } catch (final IOException e) {
                if (!Files.isRegularFile(sourcePath)) {
                    return null;
                }
                if (attempt == 2) {
                    throw new IllegalStateException("Failed to read transformer source " + sourcePath, e);
                }
                try {
                    Thread.sleep(10L);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while reading transformer source " + sourcePath, interrupted);
                }
            }
        }
        return null;
    }

    private static String generatedTransformerBinaryName(final TransformerSourceMetadata metadata, final RuntimePolicyKeys.CompileCacheKey compileKey) {
        return metadata.getTransformerClassName() + "$generated$" + sanitize(compileKey.getTargetLoaderIdentity()) + '$' + shortHash(compileKey.toString());
    }

    private static String rewritePrimaryBinaryName(final String sourceText, final String generatedBinaryName) {
        final int separator = generatedBinaryName.lastIndexOf('.');
        final String simpleName = separator < 0 ? generatedBinaryName : generatedBinaryName.substring(separator + 1);
        return sourceText.replaceFirst("(?m)(class\\s+)[A-Za-z_$][\\w$]*", Matcher.quoteReplacement("class " + simpleName));
    }

    private static String sanitize(final String value) {
        final StringBuilder builder = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            final char character = value.charAt(index);
            builder.append(Character.isJavaIdentifierPart(character) ? character : '_');
        }
        return builder.toString();
    }

    private static String shortHash(final String value) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            final StringBuilder builder = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                final int unsigned = hash[index] & 0xff;
                if (unsigned < 16) {
                    builder.append('0');
                }
                builder.append(Integer.toHexString(unsigned));
            }
            return builder.toString();
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("Missing SHA-256 digest implementation", e);
        }
    }

    private static List<String> targetClassNames(final ClassNode classNode) {
        final Set<String> targets = new LinkedHashSet<String>();
        collectTargetClassNames(classNode.visibleAnnotations, targets);
        collectTargetClassNames(classNode.invisibleAnnotations, targets);
        final List<String> sortedTargets = new ArrayList<String>(targets);
        java.util.Collections.sort(sortedTargets);
        return sortedTargets;
    }

    private static void collectTargetClassNames(final List<AnnotationNode> annotations, final Set<String> targets) {
        if (annotations == null) {
            return;
        }
        for (final AnnotationNode annotation : annotations) {
            if (annotation != null && isTransformerTargetAnnotation(annotation.desc)) {
                collectAnnotationTargetValues(annotation.values, targets);
            }
        }
    }

    private static boolean isTransformerTargetAnnotation(final String descriptor) {
        return descriptor != null && (descriptor.endsWith("/CTransformer;") || descriptor.endsWith("/Mixin;"));
    }

    private static void collectAnnotationTargetValues(final List<Object> values, final Set<String> targets) {
        if (values == null) {
            return;
        }
        for (int index = 1; index < values.size(); index += 2) {
            final Object name = values.get(index - 1);
            if (name instanceof String && isTargetAnnotationElement((String) name)) {
                collectAnnotationTargetValue(values.get(index), targets);
            }
        }
    }

    private static boolean isTargetAnnotationElement(final String name) {
        return "name".equals(name) || "value".equals(name) || "target".equals(name) || "targets".equals(name);
    }

    private static void collectAnnotationTargetValue(final Object value, final Set<String> targets) {
        if (value instanceof String) {
            addTargetClassName((String) value, targets);
        } else if (value instanceof Type) {
            addTargetClassName(((Type) value).getClassName(), targets);
        } else if (value instanceof List<?>) {
            for (final Object element : (List<?>) value) {
                collectAnnotationTargetValue(element, targets);
            }
        }
    }

    private static void addTargetClassName(final String targetClassName, final Set<String> targets) {
        final String trimmed = targetClassName == null ? "" : targetClassName.trim();
        if (!trimmed.isEmpty()) {
            targets.add(trimmed);
        }
    }

    private static String diagnosticSummary(final EcjCompilationResult result) {
        final String diagnostics = result.formatDiagnostics().trim();
        return diagnostics.isEmpty() ? "0" : result.getDiagnostics().size() + " (" + diagnostics.replace('\r', ' ').replace('\n', ' ') + ")";
    }

    private static void logRecognizedRuntimeJavaTransformers(final SourceIndexSnapshot sourceIndex) {
        for (final TransformerSourceMetadata metadata : sourceIndex.getSources()) {
            if (!isRecognizedRuntimeJavaTransformer(metadata)) {
                continue;
            }
            DebugInfo.info("ClassTransform recognized runtime Java transformer: transformer=" + metadata.getTransformerClassName() + ", targetCount=" + metadata.getTargetClassNames().size() + ", targets=" + formatTargets(metadata.getTargetClassNames()));
        }
    }

    private static void logStartupDiagnosticsMarker(final SourceIndexSnapshot sourceIndex) {
        DebugInfo.info("ClassTransform runtime Java diagnostics marker: markerSet=v2, generation=" + sourceIndex.getVersion() + ", targetCount=" + sourceIndex.allTargets().size() + ", targets=" + formatTargets(sourceIndex.allTargets()));
    }

    private static boolean isRecognizedRuntimeJavaTransformer(final TransformerSourceMetadata metadata) {
        return metadata.getTransformerClassName() != null && !metadata.getTransformerClassName().trim().isEmpty() && !metadata.getTargetClassNames().isEmpty();
    }

    static String identityKey(final Object value) {
        return value == null ? "bootstrap" : value.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(value));
    }

    private static int byteLength(final byte[] bytes) {
        return bytes == null ? -1 : bytes.length;
    }

    private static String formatTargets(final Collection<String> targets) {
        if (targets.isEmpty()) {
            return "[]";
        }
        final List<String> sortedTargets = new ArrayList<String>(targets);
        java.util.Collections.sort(sortedTargets);
        if (sortedTargets.size() <= 20) {
            return sortedTargets.toString();
        }
        return sortedTargets.subList(0, 20).toString() + "...(total=" + sortedTargets.size() + ")";
    }

    private static final class CompileOutcome {
        private final boolean success;
        private final String transformerBinaryName;
        private final Map<String, byte[]> classBytes;

        private CompileOutcome(final boolean success, final String transformerBinaryName, final Map<String, byte[]> classBytes) {
            this.success = success;
            this.transformerBinaryName = transformerBinaryName;
            this.classBytes = classBytes;
        }

        static CompileOutcome success(final String transformerBinaryName, final Map<String, byte[]> classBytes) {
            return new CompileOutcome(true, transformerBinaryName, new HashMap<String, byte[]>(classBytes));
        }

        static CompileOutcome failed() {
            return new CompileOutcome(false, null, java.util.Collections.<String, byte[]>emptyMap());
        }

        static CompileOutcome skipped() {
            return failed();
        }

        boolean isSuccess() {
            return success;
        }

        String getTransformerBinaryName() {
            return transformerBinaryName;
        }

        Map<String, byte[]> getClassBytes() {
            return classBytes;
        }
    }
}
