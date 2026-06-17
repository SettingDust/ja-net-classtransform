package settingdust.janet.classtransform;

import org.junit.jupiter.api.Test;
import settingdust.janet.classtransform.compile.EcjClassLoaderCompiler;
import settingdust.janet.classtransform.compile.EcjCompilationResult;
import settingdust.janet.classtransform.compile.IsolatedEcjRuntimeCompiler;
import settingdust.janet.classtransform.compile.JavaSourceUnit;

import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class InstrumentationSourceRuntimeTest {
    @Test
    void installRegistersRuntimeTransformerWithRecordingInstrumentation() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-install-source");
        final RecordingInstrumentation recordingInstrumentation = new RecordingInstrumentation();
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, sourceRoot.resolve(".compiled"));

        runtime.install(recordingInstrumentation.proxy());

        assertEquals(1, recordingInstrumentation.addTransformerCalls);
        assertSame(runtime, recordingInstrumentation.transformers.get(0));
    }

    @Test
    void installDoesNotScanLoadedClassesForProbeDiagnostics() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-no-loaded-scan-source");
        final RecordingInstrumentation recordingInstrumentation = new RecordingInstrumentation(String.class, Integer.class);
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, sourceRoot.resolve(".compiled"));

        runtime.install(recordingInstrumentation.proxy());

        assertEquals(0, recordingInstrumentation.getAllLoadedClassesCalls);
        assertTrue(recordingInstrumentation.modifiableClasses.isEmpty());
    }

    @Test
    void startupSnapshotDoesNotDiscoverAddedSourceUntilExplicitRescan() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-added-source");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original");
        final URLClassLoader targetLoader = isolatedLoader();

        assertEquals("original", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));

        writeTransformerSource(sourceRoot.resolve("example/TargetTransformer.java"), "example.Target", "added");

        assertEquals("original", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));
        assertFalse(Files.exists(compiledOutputDir), "Runtime should not hot-reload source changes between explicit scans");

        runtime.rescanSources();

        final byte[] transformed = transformTarget(runtime, targetLoader, "example.Target", targetClass);
        assertEquals("added", invokeValue(targetLoader, transformed));
        assertTrue(Files.isRegularFile(singleGeneratedTransformerClass(compiledOutputDir)));
    }

    @Test
    void sourceIndexReportsAddedDeletedRenamedRetargetedInvalidAndHashChanges() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-index-changes");
        final SourceIndexManager manager = new SourceIndexManager(sourceRoot);
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");

        writeTransformerSource(transformerSource, "example.Target", "first");
        final SourceIndexRefreshResult added = manager.replaceSnapshot();
        assertTrue(added.getAddedSources().contains(transformerSource.toAbsolutePath().normalize()));
        assertTrue(added.getAffectedTargets().contains("example.Target"));

        writeTransformerSource(transformerSource, "example.Retargeted", "first");
        final SourceIndexRefreshResult retargeted = manager.replaceSnapshot();
        assertTrue(retargeted.getChangedSources().contains(transformerSource.toAbsolutePath().normalize()));
        assertTrue(retargeted.getAffectedOldTargets().contains("example.Target"));
        assertTrue(retargeted.getAffectedNewTargets().contains("example.Retargeted"));

        writeTransformerSource(transformerSource, "example.Retargeted", "hash-only-change");
        final SourceIndexRefreshResult hashChanged = manager.replaceSnapshot();
        assertTrue(hashChanged.getChangedSources().contains(transformerSource.toAbsolutePath().normalize()));

        final Path renamed = sourceRoot.resolve("example/RenamedTransformer.java");
        Files.move(transformerSource, renamed);
        final SourceIndexRefreshResult renamedResult = manager.replaceSnapshot();
        assertTrue(renamedResult.getRemovedSources().contains(transformerSource.toAbsolutePath().normalize()));
        assertTrue(renamedResult.getAddedSources().contains(renamed.toAbsolutePath().normalize()));

        Files.write(renamed, Collections.singletonList("package example; public class RenamedTransformer {}"));
        final SourceIndexRefreshResult invalid = manager.replaceSnapshot();
        assertTrue(invalid.isDiagnosticsChanged());
        assertTrue(invalid.getSnapshot().findByTarget("example.Retargeted").isEmpty());

        Files.delete(renamed);
        final SourceIndexRefreshResult deleted = manager.replaceSnapshot();
        assertTrue(deleted.getRemovedSources().contains(renamed.toAbsolutePath().normalize()));
    }

    @Test
    void metadataTargetChangeInvalidatesAndRetargetsRuntimeWithoutStaleDuplicates() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-retarget");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformerSource(transformerSource, "example.Target", "first");
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original-target");
        final EcjCompilationResult otherClass = compileTargetClass("example.Other", "original-other");
        final URLClassLoader targetLoader = isolatedLoader();

        assertEquals("first", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));

        replaceTransformerSource(transformerSource, "example.Other", "second");

        assertEquals(
            "first",
            invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)),
            "Runtime should keep the startup snapshot until explicit re-scan"
        );

        runtime.rescanSources();

        assertEquals(
            "original-target",
            invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)),
            "Rebuilt manager must not retain a stale transformer for the old target"
        );
        assertEquals("second", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Other", otherClass)));
    }

    @Test
    void revertingSourceAfterExplicitRescanRegistersIntoRebuiltManagerAgain() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-revert-registration");
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformerSource(transformerSource, "example.Target", "first");
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, sourceRoot.resolve(".compiled"));
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original-target");
        final EcjCompilationResult otherClass = compileTargetClass("example.Other", "original-other");
        final URLClassLoader targetLoader = isolatedLoader();

        assertEquals("first", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));

        replaceTransformerSource(transformerSource, "example.Other", "second");
        runtime.rescanSources();

        assertEquals("original-target", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));
        assertEquals("second", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Other", otherClass)));

        replaceTransformerSource(transformerSource, "example.Target", "first");
        runtime.rescanSources();

        assertEquals("first", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));
    }

    @Test
    void sourceHashInvalidatesCachedRuntimeTransformerBytes() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-hash");
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformerSource(transformerSource, "example.Target", "first");
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, sourceRoot.resolve(".compiled"));
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original");
        final URLClassLoader targetLoader = isolatedLoader();

        assertEquals("first", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));

        replaceTransformerSource(transformerSource, "example.Target", "second");

        assertEquals("first", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));

        runtime.rescanSources();

        assertEquals("second", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));
    }

    @Test
    void concurrentTransformPlusSourceRefreshIsSafe() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-concurrent");
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformerSource(transformerSource, "example.Target", "initial");
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, sourceRoot.resolve(".compiled"));
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original");
        final URLClassLoader targetLoader = isolatedLoader();
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

        final Thread transformThread = new Thread(() -> {
            try {
                start.await(5L, TimeUnit.SECONDS);
                for (int i = 0; i < 8; i++) {
                    transformTarget(runtime, targetLoader, "example.Target", targetClass);
                }
            } catch (final Throwable throwable) {
                failure.compareAndSet(null, throwable);
            }
        });
        transformThread.start();
        start.countDown();
        for (int i = 0; i < 4; i++) {
            replaceTransformerSource(transformerSource, "example.Target", "value" + i);
            runtime.rescanSources();
            transformTarget(runtime, targetLoader, "example.Target", targetClass);
        }
        transformThread.join(10000L);

        assertFalse(transformThread.isAlive(), "Concurrent transform thread should finish");
        assertNull(failure.get(), failure.get() == null ? null : failure.get().toString());
        assertEquals("value3", invokeValue(targetLoader, transformTarget(runtime, targetLoader, "example.Target", targetClass)));
    }

    @Test
    void targetLoaderOnlyDependencyCompilesRuntimeTransformer() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("source-runtime-loader-dependency");
        Files.createDirectories(sourceRoot.resolve("example"));
        Files.write(sourceRoot.resolve("example/TargetTransformer.java"), java.util.Arrays.asList(
            "package example;",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "@Mixin(targets = \"example.Target\")",
            "public class TargetTransformer {",
            "  private static final String DEPENDENCY = hidden.Dependency.class.getName();",
            "  @Overwrite public String value() { return DEPENDENCY; }",
            "}"
        ));
        final EcjCompilationResult dependency = compileClass("hidden.Dependency");
        final EcjCompilationResult targetClass = compileTargetClass("example.Target", "original");
        final Path targetLoaderRoot = Files.createTempDirectory("source-runtime-loader-dependency-target");
        writeClassBytes(targetLoaderRoot, dependency.getClassBytes());
        writeClassBytes(targetLoaderRoot, targetClass.getClassBytes());
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{targetLoaderRoot.toUri().toURL()}, null);

        final byte[] transformed = transformTarget(runtimeFor(sourceRoot, sourceRoot.resolve(".compiled")), targetLoader, "example.Target", targetClass);

        assertEquals("hidden.Dependency", invokeValue(targetLoader, transformed));
    }

    private static InstrumentationSourceRuntime runtimeFor(final Path sourceRoot, final Path compiledOutputDir) {
        try {
            return new InstrumentationSourceRuntime(sourceRoot, compiledOutputDir, pluginLoaderWithNestedEcj(sourceRoot.resolve(".plugin")), new SourceIndexManager(sourceRoot));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static URLClassLoader pluginLoaderWithNestedEcj(final Path root) throws IOException {
        final Path ecjRuntimeJar = java.nio.file.Paths.get("build", "janet", "ecj", "ecj-runtime.jar");
        assertTrue(Files.isRegularFile(ecjRuntimeJar), ecjRuntimeJar + " must exist; test task depends on ecjRuntimeJar");
        final Path nested = root.resolve(IsolatedEcjRuntimeCompiler.NESTED_RUNTIME_RESOURCE);
        Files.createDirectories(nested.getParent());
        Files.copy(ecjRuntimeJar, nested, StandardCopyOption.REPLACE_EXISTING);
        return new URLClassLoader(new URL[]{root.toUri().toURL()}, InstrumentationSourceRuntimeTest.class.getClassLoader());
    }

    private static EcjCompilationResult compileClass(final String className) {
        final int separator = className.lastIndexOf('.');
        final String packageName = className.substring(0, separator);
        final String simpleName = className.substring(separator + 1);
        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(className.replace('.', '/') + ".java", "package " + packageName + "; public final class " + simpleName + " {}"))
        );
        assertTrue(result.isSuccess(), result.formatDiagnostics());
        return result;
    }

    private static EcjCompilationResult compileTargetClass(final String className, final String value) {
        final int separator = className.lastIndexOf('.');
        final String packageName = className.substring(0, separator);
        final String simpleName = className.substring(separator + 1);
        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                className.replace('.', '/') + ".java",
                "package " + packageName + "; public class " + simpleName + " { public String value() { return \"" + value + "\"; } }"
            ))
        );
        assertTrue(result.isSuccess(), result.formatDiagnostics());
        return result;
    }

    private static byte[] transformTarget(final InstrumentationSourceRuntime runtime, final ClassLoader targetLoader, final String targetClassName, final EcjCompilationResult targetClass) {
        final byte[] original = targetClass.getClassBytes().get(targetClassName);
        final byte[] transformed = runtime.transform(targetLoader, targetClassName.replace('.', '/'), null, null, original);
        return transformed == null ? original : transformed;
    }

    private static Object invokeValue(final ClassLoader parent, final byte[] targetBytes) throws Exception {
        final Class<?> loadedTargetClass = new InMemoryClassLoader(parent, Collections.singletonMap(readClassName(targetBytes), targetBytes)).loadClass(readClassName(targetBytes));
        return loadedTargetClass.getMethod("value").invoke(loadedTargetClass.getDeclaredConstructor().newInstance());
    }

    private static String readClassName(final byte[] classBytes) {
        return net.lenni0451.classtransform.utils.ASMUtils.fromBytes(classBytes).name.replace('/', '.');
    }

    private static URLClassLoader isolatedLoader() throws IOException {
        return new URLClassLoader(new URL[]{Files.createTempDirectory("source-runtime-target-loader").toUri().toURL()}, null);
    }

    private static void writeTransformerSource(final Path transformerSource, final String targetClassName, final String value) throws IOException {
        Files.createDirectories(transformerSource.getParent());
        Files.write(transformerSource, java.util.Arrays.asList(
            "package example;",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "@Mixin(targets = \"" + targetClassName + "\")",
            "public class TargetTransformer {",
            "  @Overwrite public String value() { return \"" + value + "\"; }",
            "}"
        ));
    }

    private static void replaceTransformerSource(final Path transformerSource, final String targetClassName, final String value) throws IOException {
        final Path temporary = transformerSource.resolveSibling(transformerSource.getFileName().toString() + ".tmp");
        writeTransformerSource(temporary, targetClassName, value);
        Files.move(temporary, transformerSource, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }

    private static Path singleGeneratedTransformerClass(final Path compiledOutputDir) throws IOException {
        final List<Path> classFiles = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(compiledOutputDir)) {
            paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".class"))
                .forEach(classFiles::add);
        }
        assertEquals(1, classFiles.size());
        return classFiles.get(0);
    }

    private static final class RecordingInstrumentation implements InvocationHandler {
        private int addTransformerCalls;
        private int getAllLoadedClassesCalls;
        private final List<ClassFileTransformer> transformers = new ArrayList<>();
        private final Class<?>[] loadedClasses;
        private final Set<Class<?>> modifiableClasses = new LinkedHashSet<>();

        private RecordingInstrumentation(final Class<?>... loadedClasses) {
            this.loadedClasses = loadedClasses;
        }

        private Instrumentation proxy() {
            return (Instrumentation) Proxy.newProxyInstance(InstrumentationSourceRuntimeTest.class.getClassLoader(), new Class<?>[]{Instrumentation.class}, this);
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            if ("addTransformer".equals(method.getName())) {
                addTransformerCalls++;
                transformers.add((ClassFileTransformer) args[0]);
                return null;
            }
            if ("isRetransformClassesSupported".equals(method.getName())) {
                return false;
            }
            if ("getAllLoadedClasses".equals(method.getName())) {
                getAllLoadedClassesCalls++;
                return loadedClasses;
            }
            if ("isModifiableClass".equals(method.getName())) {
                modifiableClasses.add((Class<?>) args[0]);
                return true;
            }
            final Class<?> returnType = method.getReturnType();
            if (returnType == Boolean.TYPE) {
                return false;
            }
            if (returnType == Integer.TYPE) {
                return 0;
            }
            if (returnType == Long.TYPE) {
                return 0L;
            }
            return null;
        }
    }

    private static final class InMemoryClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        private InMemoryClassLoader(final ClassLoader parent, final Map<String, byte[]> classes) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && classes.containsKey(name)) {
                    loaded = findClass(name);
                }
                if (loaded == null) {
                    loaded = super.loadClass(name, false);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            final byte[] bytes = classes.get(name);
            if (bytes == null) {
                return super.findClass(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
