package settingdust.janet.classtransform.compile;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EcjClassLoaderCompilerTest {
    @Test
    void ecjProblemMessagesBundleIsVisibleForNonEnglishDiagnostics() {
        assertNotNull(loadEcjProblemMessagesBundle(Locale.SIMPLIFIED_CHINESE));

        final Locale previousDefault = Locale.getDefault();
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE);

            final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
                Collections.singletonList(new JavaSourceUnit(
                    "example/BrokenLocaleDiagnostic.java",
                    "package example; public final class BrokenLocaleDiagnostic { MissingType value; }"
                ))
            );

            assertFalse(result.isSuccess());
            assertTrue(result.formatDiagnostics().contains("MissingType"), result.formatDiagnostics());
        } finally {
            Locale.setDefault(previousDefault);
        }
    }

    @Test
    void ecjProblemMessagesResourceDiagnosticsReportVisibleMessagesResource() {
        final String diagnostics = EcjClassLoaderCompiler.ecjProblemMessagesResourceDiagnostics();

        assertTrue(diagnostics.contains("baseName=" + EcjClassLoaderCompiler.ECJ_MESSAGES_BASE_NAME), diagnostics);
        assertTrue(diagnostics.contains("resourcePath=" + EcjClassLoaderCompiler.ECJ_MESSAGES_RESOURCE_PATH), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryLoader="), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryLoaderIdentity="), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryModule="), diagnostics);
        assertTrue(diagnostics.contains("isNamed="), diagnostics);
        assertTrue(diagnostics.contains("name="), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryCodeSource="), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryClassResource="), diagnostics);
        assertTrue(diagnostics.contains("DefaultProblemFactory.class"), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryLoaderResource="), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryPackageMessagesStreamAvailable=true"), diagnostics);
        assertTrue(diagnostics.contains("defaultProblemFactoryModuleMessagesStreamAvailable=true"), diagnostics);
        assertTrue(diagnostics.contains("ecjCompilerLoader="), diagnostics);
        assertTrue(diagnostics.contains("ecjCompilerCodeSource="), diagnostics);
        assertTrue(diagnostics.contains("ecjCompilerLoaderResource="), diagnostics);
    }

    @Test
    void ecjProblemMessagesResourceDiagnosticsUseCurrentContextLoaderWithoutHidingEcjLoaderResource() {
        final ClassLoader previousContextLoader = Thread.currentThread().getContextClassLoader();
        final ClassLoader hostileContextLoader = new ClassLoader(null) {
            @Override
            public URL getResource(final String name) {
                return null;
            }

            @Override
            public InputStream getResourceAsStream(final String name) {
                return null;
            }
        };

        Thread.currentThread().setContextClassLoader(hostileContextLoader);
        try {
            final String diagnostics = EcjClassLoaderCompiler.ecjProblemMessagesResourceDiagnostics();

            assertTrue(diagnostics.contains("tccl=" + hostileContextLoader.getClass().getName() + "@"), diagnostics);
            assertTrue(diagnostics.contains("tcclResource=null"), diagnostics);
            assertTrue(diagnostics.contains("defaultProblemFactoryPackageMessagesStreamAvailable=true"), diagnostics);
            assertTrue(diagnostics.contains("defaultProblemFactoryModuleMessagesStreamAvailable=true"), diagnostics);
            assertTrue(diagnostics.contains("defaultProblemFactoryLoaderResource="), diagnostics);
            assertTrue(diagnostics.contains("ecjCompilerLoaderResource="), diagnostics);
        } finally {
            Thread.currentThread().setContextClassLoader(previousContextLoader);
        }
    }

    @Test
    void ecjProblemMessagesResourceDiagnosticsMatchEcjProblemFactoryVisibility() throws Exception {
        final Class<?> problemFactory = Class.forName("org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory");

        assertNotNull(problemFactory.getResource("messages.properties"));
        assertNotNull(problemFactory.getResourceAsStream("messages.properties"));
        assertNotNull(problemFactory.getClassLoader().getResource(EcjClassLoaderCompiler.ECJ_MESSAGES_RESOURCE_PATH));
    }

    @Test
    void compileResolvesEcjProblemMessagesWhenThreadContextClassLoaderCannotSeeThem() throws Exception {
        final EcjCompilationResult dependency = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "hidden/Dependency.java",
                "package hidden; public final class Dependency { public String value() { return \"loader-only\"; } }"
            ))
        );
        assertTrue(dependency.isSuccess(), dependency.formatDiagnostics());

        final Path dependencyRoot = Files.createTempDirectory("ecj-hostile-tccl-dependency");
        writeClassBytes(dependencyRoot, dependency.getClassBytes());

        final ClassLoader previousContextLoader = Thread.currentThread().getContextClassLoader();
        final ClassLoader hostileContextLoader = new ClassLoader(null) {
            @Override
            public URL getResource(final String name) {
                return null;
            }

            @Override
            public Enumeration<URL> getResources(final String name) {
                return Collections.emptyEnumeration();
            }

            @Override
            public InputStream getResourceAsStream(final String name) {
                return null;
            }
        };
        final URLClassLoader dependencyLoader = new URLClassLoader(
            new URL[]{dependencyRoot.toUri().toURL()},
            null
        ) {
            @Override
            public InputStream getResourceAsStream(final String name) {
                if ("hidden/Dependency.class".equals(name)) {
                    ResourceBundle.getBundle(
                        "org.eclipse.jdt.internal.compiler.problem.messages",
                        Locale.ROOT,
                        Thread.currentThread().getContextClassLoader()
                    );
                }
                return super.getResourceAsStream(name);
            }
        };

        Thread.currentThread().setContextClassLoader(hostileContextLoader);
        try {
            final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>singletonList(dependencyLoader)).compile(
                Collections.singletonList(new JavaSourceUnit(
                    "example/UsesDependencyWithHostileContextLoader.java",
                    "package example; public final class UsesDependencyWithHostileContextLoader { hidden.Dependency value; }"
                ))
            );

            assertTrue(result.isSuccess(), result.formatDiagnostics());
            assertSame(hostileContextLoader, Thread.currentThread().getContextClassLoader());
        } finally {
            Thread.currentThread().setContextClassLoader(previousContextLoader);
            dependencyLoader.close();
        }
    }

    @Test
    void compilesAgainstDependencyVisibleOnlyThroughCustomClassLoaderResource() throws Exception {
        assertNull(ClassLoader.getSystemResource("hidden/Dependency.class"),
            "test fixture dependency must not be visible from the process class path");

        final EcjCompilationResult dependency = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "hidden/Dependency.java",
                "package hidden; public final class Dependency { public String value() { return \"loader-only\"; } }"
            ))
        );
        assertTrue(dependency.isSuccess(), dependency.formatDiagnostics());

        final Path dependencyRoot = Files.createTempDirectory("ecj-loader-only-dependency");
        writeClassBytes(dependencyRoot, dependency.getClassBytes());

        final URLClassLoader dependencyLoader = new URLClassLoader(
            new URL[]{dependencyRoot.toUri().toURL()},
            null
        );
        assertNotNull(dependencyLoader.getResource("hidden/Dependency.class"));

        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>singletonList(dependencyLoader)).compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/UsesDependency.java",
                "package example; public final class UsesDependency { public String call() { return new hidden.Dependency().value(); } }"
            ))
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
        assertTrue(result.getDiagnostics().isEmpty(), result.formatDiagnostics());
        assertTrue(result.getClassBytes().containsKey("example.UsesDependency"));

        final Class<?> compiled = new InMemoryClassLoader(dependencyLoader, result.getClassBytes())
            .loadClass("example.UsesDependency");
        assertEquals("loader-only", compiled.getMethod("call").invoke(compiled.getDeclaredConstructor().newInstance()));
    }

    @Test
    void diagnosticsIncludeSourcePathLineAndMessage() {
        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/Broken.java",
                "package example; public final class Broken { public void fail() { MissingType value = null; } }"
            ))
        );

        assertFalse(result.isSuccess());
        final String diagnostics = result.formatDiagnostics();
        assertTrue(diagnostics.contains("example/Broken.java"), diagnostics);
        assertTrue(diagnostics.contains(":1"), diagnostics);
        assertTrue(diagnostics.contains("MissingType"), diagnostics);
    }

    @Test
    void resolvesCurrentSourceUnitsAndPreviouslyGeneratedClassBytes() {
        final EcjCompilationResult generated = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "generated/Helper.java",
                "package generated; public final class Helper { public String value() { return \"generated\"; } }"
            ))
        );
        assertTrue(generated.isSuccess(), generated.formatDiagnostics());

        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            java.util.Arrays.asList(
                new JavaSourceUnit(
                    "example/Sibling.java",
                    "package example; public final class Sibling { public String value() { return new generated.Helper().value(); } }"
                ),
                new JavaSourceUnit(
                    "example/UsesSibling.java",
                    "package example; public final class UsesSibling { public String call() { return new Sibling().value(); } }"
                )
            ),
            Collections.singletonList(new CompiledClass("generated.Helper", generated.getClassBytes().get("generated.Helper")))
        );

        assertTrue(result.isSuccess(), result.formatDiagnostics());
        assertTrue(result.getClassBytes().containsKey("example.Sibling"));
        assertTrue(result.getClassBytes().containsKey("example.UsesSibling"));
    }

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }

    private static ResourceBundle loadEcjProblemMessagesBundle(final Locale locale) {
        try {
            return ResourceBundle.getBundle(
                "org.eclipse.jdt.internal.compiler.problem.messages",
                locale,
                EcjClassLoaderCompiler.class.getClassLoader()
            );
        } catch (final MissingResourceException e) {
            throw new AssertionError("ECJ problem messages bundle must be visible to ECJ's class loader", e);
        }
    }

    private static final class InMemoryClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        private InMemoryClassLoader(final ClassLoader parent, final Map<String, byte[]> classes) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            final byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
