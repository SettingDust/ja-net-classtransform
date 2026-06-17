package settingdust.janet.classtransform.compile;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Enumeration;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class IsolatedEcjRuntimeCompilerTest {
    private static final Path ECJ_RUNTIME_JAR = Paths.get("build", "janet", "ecj", "ecj-runtime.jar");
    private static final String PLUGIN_ENTRY = "settingdust.janet.classtransform.ClassTransformPlugin";

    @Test
    void extractsNestedRuntimeJarToContentAddressedCacheAndReusesValidEntry() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-cache");
        final Path compiledOutputDir = root.resolve("compiled");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(compiledOutputDir, pluginLoader(root.resolve("plugin")));

        assertTrue(compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/CacheProbe.java", "package example; public final class CacheProbe {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        ).isSuccess());

        final Path cachedJar = cachedJar(root.resolve(IsolatedEcjRuntimeCompiler.CACHE_DIRECTORY_NAME));
        final long firstModified = Files.getLastModifiedTime(cachedJar).toMillis();

        assertTrue(compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/CacheProbeAgain.java", "package example; public final class CacheProbeAgain {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        ).isSuccess());

        assertEquals(firstModified, Files.getLastModifiedTime(cachedJar).toMillis());
    }

    @Test
    void replacesCorruptCacheEntryWithFreshTempMove() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-corrupt-cache");
        final Path compiledOutputDir = root.resolve("compiled");
        final URLClassLoader pluginLoader = pluginLoader(root.resolve("plugin"));
        final Path cachedJar = root.resolve(IsolatedEcjRuntimeCompiler.CACHE_DIRECTORY_NAME)
            .resolve("dev")
            .resolve(sha256(Files.readAllBytes(ECJ_RUNTIME_JAR)))
            .resolve("ecj-runtime.jar");
        Files.createDirectories(cachedJar.getParent());
        Files.write(cachedJar, "corrupt".getBytes(StandardCharsets.UTF_8));

        assertTrue(new IsolatedEcjRuntimeCompiler(compiledOutputDir, pluginLoader).compile(
            Collections.singletonList(new JavaSourceUnit("example/Second.java", "package example; public final class Second {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        ).isSuccess());

        assertEquals(Files.size(ECJ_RUNTIME_JAR), Files.size(cachedJar));
    }

    @Test
    void isolatedLoaderUsesChildFirstEcjAndIsolatedResourcesButNotHostileParent() throws Exception {
        try (IsolatedEcjRuntimeCompiler.IsolatedRuntimeClassLoader loader = new IsolatedEcjRuntimeCompiler.IsolatedRuntimeClassLoader(ECJ_RUNTIME_JAR.toUri().toURL())) {
            final Class<?> facade = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME, true, loader);
            final Class<?> problemFactory = Class.forName("org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory", true, loader);
            final String facadeResource = IsolatedEcjCompilerContract.FACADE_CLASS_NAME.replace('.', '/') + ".class";

            assertTrue(facade.getClassLoader() == loader);
            assertTrue(problemFactory.getClassLoader() == loader);
            assertTrue(loader.getResource("org/eclipse/jdt/internal/compiler/problem/messages.properties") != null);
            final Enumeration<java.net.URL> resources = loader.getResources("org/eclipse/jdt/internal/compiler/problem/messages.properties");
            assertTrue(resources.hasMoreElements());
            assertTrue(resources.nextElement().toString().contains("ecj-runtime.jar"));
            assertTrue(loader.getResource(facadeResource) != null);
            final Enumeration<java.net.URL> facadeResources = loader.getResources(facadeResource);
            assertTrue(facadeResources.hasMoreElements());
            assertTrue(facadeResources.nextElement().toString().contains("ecj-runtime.jar"));
        }
    }

    @Test
    void missingNestedRuntimeJarReturnsCompileDiagnosticInsteadOfThrowing() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-missing-resource");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(root.resolve("compiled"), new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, null));

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/MissingRuntime.java", "package example; public final class MissingRuntime {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertFalse(result.isSuccess());
        assertTrue(result.formatDiagnostics().contains(IsolatedEcjRuntimeCompiler.NESTED_RUNTIME_RESOURCE));
    }

    @Test
    void bootstrapLookupFallsBackToCandidateAllJarWhenSystemResourceIsUnavailable() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-fallback-all-jar");
        final Path candidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(candidate, PLUGIN_ENTRY, true);
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            null,
            Collections.singletonList(candidate),
            PLUGIN_ENTRY,
            (pluginClassLoader, path) -> null
        );

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/FallbackRuntime.java", "package example; public final class FallbackRuntime {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
        assertTrue(Files.isRegularFile(cachedJar(root.resolve(IsolatedEcjRuntimeCompiler.CACHE_DIRECTORY_NAME))));
    }

    @Test
    void fallbackCandidateWithoutNestedRuntimeReturnsDiagnosticWithSearchedCandidates() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-fallback-missing");
        final Path candidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(candidate, PLUGIN_ENTRY, false);
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            new URLClassLoader(new java.net.URL[]{root.resolve("empty").toUri().toURL()}, null),
            Collections.singletonList(candidate),
            PLUGIN_ENTRY,
            (pluginClassLoader, path) -> null
        );

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/MissingFallbackRuntime.java", "package example; public final class MissingFallbackRuntime {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertFalse(result.isSuccess());
        assertTrue(result.formatDiagnostics().contains(IsolatedEcjRuntimeCompiler.NESTED_RUNTIME_RESOURCE));
        assertTrue(result.formatDiagnostics().contains(candidate.toAbsolutePath().normalize().toString()));
    }

    @Test
    void pluginClassLoaderResourceTakesPriorityOverFallbackCandidate() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-loader-first");
        final Path badCandidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(badCandidate, PLUGIN_ENTRY, false);
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            pluginLoader(root.resolve("plugin")),
            Collections.singletonList(badCandidate),
            PLUGIN_ENTRY
        );

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/LoaderFirst.java", "package example; public final class LoaderFirst {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
    }

    @Test
    void bootstrapPluginLoaderUsesSystemResourceForNestedRuntimeJar() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-bootstrap-resource");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(root.resolve("compiled"), pluginLoader(root.resolve("plugin")));
        final Field pluginClassLoaderField = IsolatedEcjRuntimeCompiler.class.getDeclaredField("pluginClassLoader");
        pluginClassLoaderField.setAccessible(true);
        pluginClassLoaderField.set(compiler, null);

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit("example/BootstrapRuntime.java", "package example; public final class BootstrapRuntime {}")),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
        assertTrue(Files.isRegularFile(cachedJar(root.resolve(IsolatedEcjRuntimeCompiler.CACHE_DIRECTORY_NAME))));
    }

    @Test
    void hostileThreadContextLoaderDoesNotAffectMainRuntimeFacadeInvocation() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-hostile-tccl");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(root.resolve("compiled"), pluginLoader(root.resolve("plugin")));
        final ClassLoader previous = Thread.currentThread().getContextClassLoader();
        final ClassLoader hostile = new ClassLoader(null) { };
        Thread.currentThread().setContextClassLoader(hostile);
        try {
            assertTrue(compiler.compile(
                Collections.singletonList(new JavaSourceUnit("example/Tccl.java", "package example; public final class Tccl {}")),
                Collections.<String, byte[]>emptyMap(),
                Collections.<ClassLoader>emptyList()
            ).isSuccess());
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    void concurrentFirstCompileInitializesAndExtractsOnce() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-concurrent-cache");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(root.resolve("compiled"), pluginLoader(root.resolve("plugin")));
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final Thread[] threads = new Thread[4];
        for (int index = 0; index < threads.length; index++) {
            final int threadIndex = index;
            threads[index] = new Thread(() -> {
                try {
                    start.await(5L, TimeUnit.SECONDS);
                    assertTrue(compiler.compile(
                        Collections.singletonList(new JavaSourceUnit("example/Concurrent" + threadIndex + ".java", "package example; public final class Concurrent" + threadIndex + " {}")),
                        Collections.<String, byte[]>emptyMap(),
                        Collections.<ClassLoader>emptyList()
                    ).isSuccess());
                } catch (final Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                }
            });
            threads[index].start();
        }

        start.countDown();
        for (final Thread thread : threads) {
            thread.join(10000L);
            assertFalse(thread.isAlive());
        }

        assertNull(failure.get(), failure.get() == null ? null : failure.get().toString());
        assertEquals(1L, countCachedJars(root.resolve(IsolatedEcjRuntimeCompiler.CACHE_DIRECTORY_NAME)));
    }

    @Test
    void holderDoesNotRetainTargetLoaderAfterCompile() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-holder-target-loader");
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(root.resolve("compiled"), pluginLoader(root.resolve("plugin")));
        final URLClassLoader dependencyLoader = new URLClassLoader(new java.net.URL[]{Files.createTempDirectory("isolated-ecj-runtime-target-loader").toUri().toURL()}, null);

        try {
            assertTrue(compiler.compile(
                Collections.singletonList(new JavaSourceUnit("example/NoRetain.java", "package example; public final class NoRetain {}")),
                Collections.<String, byte[]>emptyMap(),
                Collections.<ClassLoader>singletonList(dependencyLoader)
            ).isSuccess());

            final Field holderField = IsolatedEcjRuntimeCompiler.class.getDeclaredField("holder");
            holderField.setAccessible(true);
            final Object holder = holderField.get(compiler);
            final Field runtimeField = holder.getClass().getDeclaredField("runtime");
            runtimeField.setAccessible(true);
            final Object runtime = runtimeField.get(holder);
            for (final Field field : runtime.getClass().getDeclaredFields()) {
                field.setAccessible(true);
                assertFalse(field.get(runtime) == dependencyLoader, "Runtime holder retained target loader in " + field.getName());
            }
        } finally {
            dependencyLoader.close();
        }
    }

    @Test
    void bootstrapCompileResolvesMixinFromFallbackPluginAllJar() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-bootstrap-mixin");
        final Path candidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(candidate, PLUGIN_ENTRY, true, compileClasses(
            new JavaSourceUnit(
                "org/spongepowered/asm/mixin/Mixin.java",
                "package org.spongepowered.asm.mixin; public @interface Mixin { String[] targets() default {}; Class<?>[] value() default {}; }"
            )
        ));
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            null,
            Collections.singletonList(candidate),
            PLUGIN_ENTRY,
            (pluginClassLoader, path) -> null
        );

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/UsesMixin.java",
                "package example; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"example.Target\") public final class UsesMixin {}"
            )),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
        assertTrue(result.getClassBytes().containsKey("example.UsesMixin"));
    }

    @Test
    void targetLoaderDependencyRemainsPreferredOverFallbackPluginJar() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-target-first");
        final Map<String, byte[]> targetClasses = compileClasses(new JavaSourceUnit(
            "hidden/Dependency.java",
            "package hidden; public final class Dependency { public String value() { return \"target\"; } }"
        ));
        final Path dependencyRoot = root.resolve("target-classes");
        writeClassBytes(dependencyRoot, targetClasses);
        final Path candidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(candidate, PLUGIN_ENTRY, true, compileClasses(new JavaSourceUnit(
            "hidden/Dependency.java",
            "package hidden; public final class Dependency { }"
        )));
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            null,
            Collections.singletonList(candidate),
            PLUGIN_ENTRY,
            (pluginClassLoader, path) -> null
        );

        try (URLClassLoader dependencyLoader = new URLClassLoader(new java.net.URL[]{dependencyRoot.toUri().toURL()}, null)) {
            final EcjCompilationResult result = compiler.compile(
                Collections.singletonList(new JavaSourceUnit(
                    "example/UsesDependency.java",
                    "package example; public final class UsesDependency { public String call() { return new hidden.Dependency().value(); } }"
                )),
                Collections.<String, byte[]>emptyMap(),
                Collections.<ClassLoader>singletonList(dependencyLoader)
            );

            assertTrue(result.isSuccess(), result.formatDiagnostics());
        }
    }

    @Test
    void missingFallbackPluginMixinProducesUnresolvedDiagnostic() throws Exception {
        final Path root = Files.createTempDirectory("isolated-ecj-runtime-missing-mixin");
        final Path candidate = root.resolve("ja-netfilter-classtransform-plugin-all.jar");
        writePluginJar(candidate, PLUGIN_ENTRY, true);
        final IsolatedEcjRuntimeCompiler compiler = new IsolatedEcjRuntimeCompiler(
            root.resolve("compiled"),
            null,
            Collections.singletonList(candidate),
            PLUGIN_ENTRY,
            (pluginClassLoader, path) -> null
        );

        final EcjCompilationResult result = compiler.compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/MissingMixin.java",
                "package example; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"example.Target\") public final class MissingMixin {}"
            )),
            Collections.<String, byte[]>emptyMap(),
            Collections.<ClassLoader>emptyList()
        );

        assertFalse(result.isSuccess());
        assertTrue(result.formatDiagnostics().contains("Mixin"), result.formatDiagnostics());
    }

    private static URLClassLoader pluginLoader(final Path root) throws IOException {
        assertTrue(Files.isRegularFile(ECJ_RUNTIME_JAR), ECJ_RUNTIME_JAR + " must exist; test task depends on ecjRuntimeJar");
        final Path nested = root.resolve(IsolatedEcjRuntimeCompiler.NESTED_RUNTIME_RESOURCE);
        Files.createDirectories(nested.getParent());
        Files.copy(ECJ_RUNTIME_JAR, nested);
        return new URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, IsolatedEcjRuntimeCompilerTest.class.getClassLoader());
    }

    private static void writePluginJar(final Path jar, final String pluginEntry, final boolean includeNestedRuntime) throws IOException {
        writePluginJar(jar, pluginEntry, includeNestedRuntime, Collections.<String, byte[]>emptyMap());
    }

    private static void writePluginJar(final Path jar, final String pluginEntry, final boolean includeNestedRuntime, final Map<String, byte[]> classBytes) throws IOException {
        assertTrue(Files.isRegularFile(ECJ_RUNTIME_JAR), ECJ_RUNTIME_JAR + " must exist; test task depends on ecjRuntimeJar");
        Files.createDirectories(jar.getParent());
        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("JANF-Plugin-Entry", pluginEntry);
        try (OutputStream output = Files.newOutputStream(jar); JarOutputStream jarOutput = new JarOutputStream(output, manifest)) {
            jarOutput.putNextEntry(new JarEntry("plugin-marker.txt"));
            jarOutput.write(Arrays.asList("marker").toString().getBytes(StandardCharsets.UTF_8));
            jarOutput.closeEntry();
            if (includeNestedRuntime) {
                jarOutput.putNextEntry(new JarEntry(IsolatedEcjRuntimeCompiler.NESTED_RUNTIME_RESOURCE));
                Files.copy(ECJ_RUNTIME_JAR, jarOutput);
                jarOutput.closeEntry();
            }
            for (final Map.Entry<String, byte[]> entry : classBytes.entrySet()) {
                jarOutput.putNextEntry(new JarEntry(entry.getKey().replace('.', '/') + ".class"));
                jarOutput.write(entry.getValue());
                jarOutput.closeEntry();
            }
        }
    }

    private static Map<String, byte[]> compileClasses(final JavaSourceUnit source) {
        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(Collections.singletonList(source));
        assertTrue(result.isSuccess(), result.formatDiagnostics());
        return result.getClassBytes();
    }

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }

    private static Path cachedJar(final Path cacheRoot) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(cacheRoot)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().equals("ecj-runtime.jar"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing cached ecj-runtime.jar under " + cacheRoot));
        }
    }

    private static long countCachedJars(final Path cacheRoot) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(cacheRoot)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().equals("ecj-runtime.jar"))
                .count();
        }
    }

    private static String sha256(final byte[] bytes) throws Exception {
        final byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        final StringBuilder builder = new StringBuilder(hash.length * 2);
        for (final byte value : hash) {
            final int unsigned = value & 0xff;
            if (unsigned < 16) {
                builder.append('0');
            }
            builder.append(Integer.toHexString(unsigned));
        }
        return builder.toString();
    }
}
