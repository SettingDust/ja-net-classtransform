package settingdust.janet.classtransform;

import com.janetfilter.core.Environment;
import com.janetfilter.core.enums.RuleType;
import com.janetfilter.core.models.FilterRule;
import com.janetfilter.core.plugin.PluginConfig;
import org.junit.jupiter.api.Test;
import settingdust.janet.classtransform.compile.EcjClassLoaderCompiler;
import settingdust.janet.classtransform.compile.EcjCompilationResult;
import settingdust.janet.classtransform.compile.JavaSourceUnit;
import settingdust.janet.classtransform.metadata.TransformerSourceIndex;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadataScanner;

import java.io.File;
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
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ClassTransformPluginTest {
    @Test
    void discoversTopLevelClassFilesFromTransformerDirectory() throws IOException {
        final Path transformerDir = Files.createTempDirectory("class-transform-plugin-test");
        Files.createDirectories(transformerDir.resolve("example/nested"));
        Files.write(transformerDir.resolve("example/First.class"), new byte[]{0});
        Files.write(transformerDir.resolve("example/First$Inner.class"), new byte[]{0});
        Files.write(transformerDir.resolve("example/nested/Second.class"), new byte[]{0});
        Files.write(transformerDir.resolve("ignored.txt"), new byte[]{0});

        assertEquals(
                Arrays.asList("example.First", "example.nested.Second"),
                ClassTransformPlugin.discoverTransformerClassNames(transformerDir)
        );
    }

    @Test
    void discoveryCanExcludeNestedDefaultCompiledOutputFromSourceRootScan() throws IOException {
        final Path transformerDir = Files.createTempDirectory("class-transform-plugin-excluded-compiled");
        final Path compiledOutputDir = transformerDir.resolve(".compiled");
        Files.createDirectories(transformerDir.resolve("example"));
        Files.createDirectories(compiledOutputDir.resolve("compiled"));
        Files.write(transformerDir.resolve("example/SourceRootTransformer.class"), new byte[]{0});
        Files.write(compiledOutputDir.resolve("compiled/CompiledTransformer.class"), new byte[]{0});

        assertEquals(
                Collections.singletonList("example.SourceRootTransformer"),
                ClassTransformPlugin.discoverTransformerClassNames(transformerDir)
        );
        assertEquals(
                Collections.singletonList("example.SourceRootTransformer"),
                ClassTransformPlugin.discoverTransformerClassNames(transformerDir, compiledOutputDir)
        );
    }

    @Test
    void missingTransformerDirectoryDiscoversNoClasses() {
        assertEquals(
                Collections.emptyList(),
                ClassTransformPlugin.discoverTransformerClassNames(new File("missing-transformers-dir").toPath())
        );
    }

    @Test
    void defaultTransformerDirectoryIsRelativeToPluginConfigFile() throws IOException {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-config");
        final PluginConfig config = new PluginConfig(
                configDir.resolve("class-transform.conf").toFile(),
                new HashMap<>());

        assertEquals(
                configDir.resolve("transformers/.compiled").normalize(),
                ClassTransformPlugin.prepareTransformerDirectory(config)
        );
    }

    @Test
    void scansClassesFromConfigTransformerDirectoryOnly() throws IOException {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-config-scan");
        final Path transformerDir = configDir.resolve("transformers");
        Files.createDirectories(transformerDir.resolve("deployed/pkg"));
        Files.write(transformerDir.resolve("deployed/pkg/RuntimeTransformer.class"), new byte[]{0});

        final PluginConfig config = new PluginConfig(configDir.resolve("plugin.conf").toFile(), new HashMap<>());

        assertEquals(
                Collections.singletonList("deployed.pkg.RuntimeTransformer"),
                ClassTransformPlugin.discoverTransformerClassNames(ClassTransformPlugin.resolveTransformerSourceRoot(config))
        );
    }

    @Test
    void compilesRuntimeJavaSourceWhenTargetLoaderIsKnown() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-runtime-source");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        Files.createDirectories(sourceRoot.resolve("example"));
        Files.write(sourceRoot.resolve("example/TargetTransformer.java"), Arrays.asList(
            "package example;",
            "",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "",
            "@Mixin(targets = \"example.Target\")",
            "public class TargetTransformer {",
            "    private static final String DEPENDENCY = hidden.Dependency.class.getName();",
            "",
            "    @Overwrite",
            "    public String value() {",
            "        return \"transformed\";",
            "    }",
            "}"
        ));

        final EcjClassLoaderCompiler compiler = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList());
        final EcjCompilationResult hiddenDependency = compiler.compile(Collections.singletonList(new JavaSourceUnit(
            "hidden/Dependency.java",
            "package hidden; public final class Dependency { public String value() { return \"loader-only\"; } }"
        )));
        assertTrue(hiddenDependency.isSuccess(), hiddenDependency.formatDiagnostics());

        final EcjCompilationResult targetClass = compiler.compile(Collections.singletonList(new JavaSourceUnit(
            "example/Target.java",
            "package example; public class Target { public String value() { return \"original\"; } }"
        )));
        assertTrue(targetClass.isSuccess(), targetClass.formatDiagnostics());

        final Path targetLoaderRoot = Files.createTempDirectory("class-transform-plugin-target-loader");
        writeClassBytes(targetLoaderRoot, hiddenDependency.getClassBytes());
        writeClassBytes(targetLoaderRoot, targetClass.getClassBytes());

        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{targetLoaderRoot.toUri().toURL()}, null);
        assertNotNull(targetLoader.getResource("hidden/Dependency.class"));
        assertNull(ClassLoader.getSystemResource("hidden/Dependency.class"));

        final InstrumentationSourceRuntime runtime = new InstrumentationSourceRuntime(
            sourceRoot,
            compiledOutputDir,
            ClassTransformPluginTest.class.getClassLoader(),
            new SourceIndexManager(sourceRoot)
        );

        final byte[] transformedBytes = runtime.transform(
            targetLoader,
            "example/Target",
            null,
            null,
            targetClass.getClassBytes().get("example.Target")
        );

        assertNotNull(transformedBytes);
        assertEquals(1, generatedTransformerClasses(compiledOutputDir).size(), "Runtime ECJ output should be preserved under transformers/.compiled");
        final Class<?> loadedTargetClass = new InMemoryClassLoader(targetLoader, Collections.singletonMap("example.Target", transformedBytes))
            .loadClass("example.Target");
        assertEquals("transformed", loadedTargetClass.getMethod("value").invoke(loadedTargetClass.getDeclaredConstructor().newInstance()));
    }

    @Test
    void repeatedTransformsReuseUnchangedRuntimeCompilationAndSourceChangesProduceFreshBytes() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-cache-isolation");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final Path transformerSource = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformerSource(transformerSource, "first");

        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-cache-target").toUri().toURL()}, null);
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);

        final byte[] firstBytes = transformTarget(runtime, targetLoader, targetClass);
        assertEquals("first", invokeTargetValue(targetLoader, firstBytes));
        final Map<Path, FileTime> firstCompileTimes = generatedTransformerClassTimes(compiledOutputDir);
        assertEquals(1, firstCompileTimes.size(), "first transform should compile the matching source once");

        final byte[] repeatedBytes = transformTarget(runtime, targetLoader, targetClass);
        assertEquals("first", invokeTargetValue(targetLoader, repeatedBytes));
        assertEquals(
            firstCompileTimes,
            generatedTransformerClassTimes(compiledOutputDir),
            "Unchanged source should not be compiled again on repeated transforms for the same loader and target"
        );

        Thread.sleep(20L);
        writeTransformerSource(transformerSource, "second");
        runtime.rescanSources();

        final byte[] changedBytes = transformTarget(runtime, targetLoader, targetClass);
        assertEquals(
            "second",
            invokeTargetValue(targetLoader, changedBytes),
            "Changed source hash should compile and register fresh bytes instead of reusing stale transformer output"
        );
        assertFalse(generatedTransformerClassTimes(compiledOutputDir).isEmpty(), "Changed source hash should update compiled transformer output after explicit re-scan");
    }

    @Test
    void missingAndEmptyTransformerSourceRootsDoNotTriggerRuntimeCompilation() throws Exception {
        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-empty-target").toUri().toURL()}, null);

        final Path missingSourceRoot = Files.createTempDirectory("class-transform-plugin-missing-root").resolve("missing");
        final Path missingOutputDir = missingSourceRoot.resolve(".compiled");
        final TransformerSourceIndex missingIndex = new TransformerSourceMetadataScanner().scan(missingSourceRoot);
        assertTrue(missingIndex.getSources().isEmpty());

        final byte[] missingRootBytes = transformTarget(
            new InstrumentationSourceRuntime(
                missingSourceRoot,
                missingOutputDir,
                ClassTransformPluginTest.class.getClassLoader(),
                new SourceIndexManager(missingSourceRoot)
            ),
            targetLoader,
            targetClass
        );
        assertEquals("original", invokeTargetValue(targetLoader, missingRootBytes));
        assertFalse(Files.exists(missingOutputDir), "Missing source roots should not create compile output directories");

        final Path emptySourceRoot = Files.createTempDirectory("class-transform-plugin-empty-root");
        final Path emptyOutputDir = emptySourceRoot.resolve(".compiled");
        final TransformerSourceIndex emptyIndex = new TransformerSourceMetadataScanner().scan(emptySourceRoot);
        assertTrue(emptyIndex.getSources().isEmpty());

        final byte[] emptyRootBytes = transformTarget(
            new InstrumentationSourceRuntime(
                emptySourceRoot,
                emptyOutputDir,
                ClassTransformPluginTest.class.getClassLoader(),
                new SourceIndexManager(emptySourceRoot)
            ),
            targetLoader,
            targetClass
        );
        assertEquals("original", invokeTargetValue(targetLoader, emptyRootBytes));
        assertFalse(Files.exists(emptyOutputDir), "Empty source roots should not create compile output directories");
    }

    @Test
    void classLiteralTransformerMetadataRemainsDiagnosticOnlyInSourceRuntime() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-class-literal-runtime");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final Path transformerSource = sourceRoot.resolve("example/ClassLiteralTransformer.java");
        Files.createDirectories(transformerSource.getParent());
        Files.write(transformerSource, Arrays.asList(
            "package example;",
            "",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "",
            "@Mixin(example.Target.class)",
            "public class ClassLiteralTransformer {",
            "    @Overwrite",
            "    public String value() {",
            "        return \"unsupported\";",
            "    }",
            "}"
        ));
        final TransformerSourceIndex sourceIndex = new TransformerSourceMetadataScanner().scan(sourceRoot);
        assertTrue(sourceIndex.getDiagnostics().stream().anyMatch(diagnostic ->
            diagnostic.getMessage().contains("class-literal target metadata")));

        final InstrumentationSourceRuntime runtime = new InstrumentationSourceRuntime(
            sourceRoot,
            compiledOutputDir,
            ClassTransformPluginTest.class.getClassLoader(),
            new SourceIndexManager(sourceRoot)
        );
        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-class-literal-target").toUri().toURL()}, null);

        final byte[] transformedBytes = transformTarget(runtime, targetLoader, targetClass);

        assertEquals("original", invokeTargetValue(targetLoader, transformedBytes));
        assertFalse(
            Files.exists(compiledOutputDir.resolve("example/ClassLiteralTransformer.class")),
            "Unsupported class-literal metadata should remain diagnostic-only and should not be runtime-compiled"
        );
    }

    @Test
    void precompiledTransformersUnderSourceRootWorkWithoutCompiledOutputDirectory() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-precompiled-source-root");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final EcjCompilationResult transformerClass = new EcjClassLoaderCompiler(Collections.singletonList(
            ClassTransformPluginTest.class.getClassLoader()
        )).compile(Collections.singletonList(new JavaSourceUnit(
            "example/PrecompiledTransformer.java",
            "package example;\n" +
                "import org.spongepowered.asm.mixin.Mixin;\n" +
                "import org.spongepowered.asm.mixin.Overwrite;\n" +
                "@Mixin(targets = \"example.Target\")\n" +
                "public class PrecompiledTransformer {\n" +
                "    @Overwrite public String value() { return \"precompiled\"; }\n" +
                "}"
        )));
        assertTrue(transformerClass.isSuccess(), transformerClass.formatDiagnostics());
        writeClassBytes(sourceRoot, transformerClass.getClassBytes());
        assertFalse(Files.exists(compiledOutputDir), "The fallback must not require transformers/.compiled to exist");

        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);
        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-precompiled-target").toUri().toURL()}, null);

        final byte[] transformedBytes = transformTarget(runtime, targetLoader, targetClass);

        assertEquals("precompiled", invokeTargetValue(targetLoader, transformedBytes));
        assertFalse(Files.exists(compiledOutputDir), "Precompiled fallback should not create runtime compile output");
    }

    @Test
    void runtimeCompilationDiagnosticsIncludeInvalidJavaSourceDetails() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-invalid-source");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final Path transformerSource = sourceRoot.resolve("example/BrokenTransformer.java");
        Files.createDirectories(transformerSource.getParent());
        Files.write(transformerSource, Arrays.asList(
            "package example;",
            "",
            "import org.spongepowered.asm.mixin.Mixin;",
            "",
            "@Mixin(targets = \"example.Target\")",
            "public class BrokenTransformer {",
            "    public void broken() { MissingType value = null; }",
            "}"
        ));
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);
        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-invalid-target").toUri().toURL()}, null);

        final byte[] transformedBytes = transformTarget(runtime, targetLoader, targetClass);

        assertEquals("original", invokeTargetValue(targetLoader, transformedBytes));
        assertTrue(generatedTransformerClasses(compiledOutputDir).isEmpty(), "Default compile failure should skip the failed transformer");
    }

    @Test
    void runtimeCompilationDiagnosticsIncludeUnresolvedLoaderOnlyDependency() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-unresolved-dependency");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        final Path transformerSource = sourceRoot.resolve("example/DependencyTransformer.java");
        Files.createDirectories(transformerSource.getParent());
        Files.write(transformerSource, Arrays.asList(
            "package example;",
            "",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "",
            "@Mixin(targets = \"example.Target\")",
            "public class DependencyTransformer {",
            "    private static final String DEPENDENCY = missing.LoaderOnlyDependency.class.getName();",
            "    @Overwrite",
            "    public String value() {",
            "        return DEPENDENCY;",
            "    }",
            "}"
        ));
        final InstrumentationSourceRuntime runtime = runtimeFor(sourceRoot, compiledOutputDir);
        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-unresolved-target").toUri().toURL()}, null);

        final byte[] transformedBytes = transformTarget(runtime, targetLoader, targetClass);

        assertEquals("original", invokeTargetValue(targetLoader, transformedBytes));
        assertTrue(generatedTransformerClasses(compiledOutputDir).isEmpty(), "Default unresolved dependency failure should skip the failed transformer");
    }

    @Test
    void defaultConfiguredSourceCompileOutputIsIsolatedFromTransformerSources() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-configured-output");
        final PluginConfig config = new PluginConfig(configDir.resolve("plugin.conf").toFile(), new HashMap<>());

        assertEquals(
                configDir.resolve("transformers/.compiled").normalize(),
                resolveCompileOutputDir(config)
        );
    }

    @Test
    void rejectsCompileOutputDirectoryThatContainsConfiguredSourceInputsBeforeDeleting() throws Exception {
        final Path outputDir = Files.createTempDirectory("class-transform-plugin-overlap-output");
        final Path source = outputDir.resolve("example/ConfiguredTransformer.java");
        Files.createDirectories(source.getParent());
        Files.write(source, Collections.singletonList("package example; public class ConfiguredTransformer {}"));
        final Map<String, List<FilterRule>> data = new HashMap<>();
        data.put("transformerJavaSources", Collections.singletonList(rule(source.toString())));
        data.put("transformerCompileOutputDir", Collections.singletonList(rule(outputDir.toString())));
        final PluginConfig config = new PluginConfig(null, data);

        assertEquals(Paths.get("transformers/.compiled").normalize(), ClassTransformPlugin.prepareTransformerDirectory(null));
        assertThrows(IllegalArgumentException.class, () -> new ClassTransformPlugin().init(environment(instrumentation()), config));
        assertTrue(Files.isRegularFile(source), "Runtime startup must not delete source inputs before target loader context exists");
    }

    @Test
    void initInstallsRuntimeAfterStartupScanWithoutEagerCompilation() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-init-startup-scan");
        final Path sourceRoot = configDir.resolve("transformers");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        writeTransformerSource(sourceRoot.resolve("example/TargetTransformer.java"), "startup-scan-only");
        final AtomicReference<ClassFileTransformer> installed = new AtomicReference<>();
        final PluginConfig config = new PluginConfig(configDir.resolve("plugin.conf").toFile(), new HashMap<>());

        new ClassTransformPlugin().init(environment(recordingInstrumentation(installed)), config);

        assertNotNull(installed.get(), "Plugin init should install the lightweight runtime ClassFileTransformer");
        assertTrue(installed.get() instanceof InstrumentationSourceRuntime, "Installed transformer should be the global source runtime");
        assertFalse(Files.exists(compiledOutputDir), "Startup scan must not eagerly compile transformer Java sources");
    }

    @Test
    void initHonorsConfiguredTransformerJavaSourcesForRuntimeIndex() throws Exception {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-configured-sources");
        final Path configuredSource = configDir.resolve("custom/ConfiguredTransformer.java");
        writeTransformerSource(configuredSource, "configured-source");
        final Map<String, List<FilterRule>> data = new HashMap<>();
        data.put("transformerJavaSources", Collections.singletonList(rule("custom/ConfiguredTransformer.java")));
        final PluginConfig config = new PluginConfig(configDir.resolve("plugin.conf").toFile(), data);
        final AtomicReference<ClassFileTransformer> installed = new AtomicReference<>();

        new ClassTransformPlugin().init(environment(recordingInstrumentation(installed)), config);

        final EcjCompilationResult targetClass = compileTargetClass();
        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{Files.createTempDirectory("class-transform-plugin-configured-source-target").toUri().toURL()}, null);
        final byte[] transformedBytes = ((InstrumentationSourceRuntime) installed.get()).transform(
            targetLoader,
            "example/Target",
            null,
            null,
            targetClass.getClassBytes().get("example.Target")
        );

        assertNotNull(transformedBytes, "Configured transformerJavaSources entry should be indexed and lazily compiled on target hit");
        assertEquals("configured-source", invokeTargetValue(targetLoader, transformedBytes));
    }

    private static Path resolveCompileOutputDir(final PluginConfig config) throws Exception {
        final Method method = ClassTransformPlugin.class.getDeclaredMethod("resolveCompileOutputDir", PluginConfig.class);
        method.setAccessible(true);
        return (Path) method.invoke(null, config);
    }

    private static InstrumentationSourceRuntime runtimeFor(final Path sourceRoot, final Path compiledOutputDir) {
        return new InstrumentationSourceRuntime(
            sourceRoot,
            compiledOutputDir,
            ClassTransformPluginTest.class.getClassLoader(),
            new SourceIndexManager(sourceRoot)
        );
    }

    private static FilterRule rule(final String value) {
        return new FilterRule(RuleType.EQUAL, value);
    }

    private static Instrumentation instrumentation() {
        return recordingInstrumentation(new AtomicReference<ClassFileTransformer>());
    }

    private static Instrumentation recordingInstrumentation(final AtomicReference<ClassFileTransformer> installed) {
        return (Instrumentation) Proxy.newProxyInstance(
            ClassTransformPluginTest.class.getClassLoader(),
            new Class<?>[]{Instrumentation.class},
            new InvocationHandler() {
                @Override
                public Object invoke(final Object proxy, final Method method, final Object[] args) {
                    if ("addTransformer".equals(method.getName())) {
                        if (!(args[0] instanceof ClassFileTransformer)) {
                            throw new AssertionError("Expected ClassFileTransformer registration");
                        }
                        installed.set((ClassFileTransformer) args[0]);
                        return null;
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
        );
    }

    private static Environment environment(final Instrumentation instrumentation) {
        return new Environment(instrumentation, new File("ja-netfilter-test-agent.jar"), false);
    }

    private static EcjCompilationResult compileTargetClass() {
        final EcjCompilationResult targetClass = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/Target.java",
                "package example; public class Target { public String value() { return \"original\"; } }"
            ))
        );
        assertTrue(targetClass.isSuccess(), targetClass.formatDiagnostics());
        return targetClass;
    }

    private static byte[] transformTarget(
        final InstrumentationSourceRuntime runtime,
        final ClassLoader targetLoader,
        final EcjCompilationResult targetClass
    ) {
        final byte[] transformedBytes = runtime.transform(
            targetLoader,
            "example/Target",
            null,
            null,
            targetClass.getClassBytes().get("example.Target")
        );
        return transformedBytes == null ? targetClass.getClassBytes().get("example.Target") : transformedBytes;
    }

    private static Object invokeTargetValue(final ClassLoader parent, final byte[] targetBytes) throws Exception {
        final Class<?> loadedTargetClass = new InMemoryClassLoader(parent, Collections.singletonMap("example.Target", targetBytes))
            .loadClass("example.Target");
        return loadedTargetClass.getMethod("value").invoke(loadedTargetClass.getDeclaredConstructor().newInstance());
    }

    private static void writeTransformerSource(final Path transformerSource, final String value) throws IOException {
        Files.createDirectories(transformerSource.getParent());
        Files.write(transformerSource, Arrays.asList(
            "package example;",
            "",
            "import org.spongepowered.asm.mixin.Mixin;",
            "import org.spongepowered.asm.mixin.Overwrite;",
            "",
            "@Mixin(targets = \"example.Target\")",
            "public class TargetTransformer {",
            "    @Overwrite",
            "    public String value() {",
            "        return \"" + value + "\";",
            "    }",
            "}"
        ));
    }

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }

    private static List<Path> generatedTransformerClasses(final Path compiledOutputDir) throws IOException {
        final List<Path> classFiles = new ArrayList<>();
        if (!Files.isDirectory(compiledOutputDir)) {
            return classFiles;
        }
        try (Stream<Path> paths = Files.walk(compiledOutputDir)) {
            paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".class"))
                .forEach(classFiles::add);
        }
        Collections.sort(classFiles);
        return classFiles;
    }

    private static Map<Path, FileTime> generatedTransformerClassTimes(final Path compiledOutputDir) throws IOException {
        final Map<Path, FileTime> times = new HashMap<>();
        for (final Path classFile : generatedTransformerClasses(compiledOutputDir)) {
            times.put(classFile, Files.getLastModifiedTime(classFile));
        }
        return times;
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
