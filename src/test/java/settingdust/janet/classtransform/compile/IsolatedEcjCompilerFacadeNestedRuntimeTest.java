package settingdust.janet.classtransform.compile;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class IsolatedEcjCompilerFacadeNestedRuntimeTest {
    private static final String ECJ_MESSAGES_BASE_NAME = "org.eclipse.jdt.internal.compiler.problem.messages";
    private static final String ECJ_MESSAGES_RESOURCE_PATH = "org/eclipse/jdt/internal/compiler/problem/messages.properties";
    private static final String DEFAULT_PROBLEM_FACTORY_CLASS = "org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory";
    private static final Path ECJ_RUNTIME_JAR = Paths.get("build", "janet", "ecj", "ecj-runtime.jar");

    @Test
    void nestedRuntimeFacadeExposesLockedReflectionShape() throws Exception {
        try (URLClassLoader isolatedLoader = isolatedEcjRuntimeLoader()) {
            final Class<?> facade = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME, true, isolatedLoader);

            final Method compile = facade.getMethod(
                IsolatedEcjCompilerContract.COMPILE_METHOD_NAME,
                List.class,
                Map.class,
                List.class,
                List.class
            );

            assertEquals(Map.class, compile.getReturnType());
        }
    }

    @Test
    void nestedRuntimeLoadsEcjProblemFactoryAndMessagesFromSameIsolatedLoader() throws Exception {
        try (URLClassLoader isolatedLoader = isolatedEcjRuntimeLoader()) {
            final Class<?> problemFactory = Class.forName(DEFAULT_PROBLEM_FACTORY_CLASS, true, isolatedLoader);

            assertSame(isolatedLoader, problemFactory.getClassLoader());
            assertNotNull(isolatedLoader.getResource(ECJ_MESSAGES_RESOURCE_PATH));
            assertNotNull(problemFactory.getResource("messages.properties"));
            assertNotNull(ResourceBundle.getBundle(ECJ_MESSAGES_BASE_NAME, Locale.ROOT, isolatedLoader));
        }
    }

    @Test
    void nestedRuntimeFacadeCompilesWithHostileThreadContextClassLoader() throws Exception {
        try (URLClassLoader isolatedLoader = isolatedEcjRuntimeLoader()) {
            final ClassLoader previousContextLoader = Thread.currentThread().getContextClassLoader();
            final ClassLoader hostileContextLoader = hostileResourceLoader();
            Thread.currentThread().setContextClassLoader(hostileContextLoader);
            try {
                final Map<String, Object> result = invokeCompile(
                    isolatedLoader,
                    Collections.singletonList(new JavaSourceUnit(
                        "example/CompiledByIsolatedFacade.java",
                        "package example; public final class CompiledByIsolatedFacade { public String value() { return \"ok\"; } }"
                    )),
                    Collections.<String, byte[]>emptyMap(),
                    Collections.<ClassLoader>emptyList()
                );

                assertEquals(Boolean.TRUE, result.get(IsolatedEcjCompilerContract.RESULT_SUCCESS));
                assertTrue(resultClasses(result).containsKey("example.CompiledByIsolatedFacade"));
                assertSame(hostileContextLoader, Thread.currentThread().getContextClassLoader());
            } finally {
                Thread.currentThread().setContextClassLoader(previousContextLoader);
            }
        }
    }

    @Test
    void nestedRuntimeFacadeResolvesTargetLoaderOnlyDependency() throws Exception {
        assertNull(ClassLoader.getSystemResource("hidden/Dependency.class"),
            "test fixture dependency must not be visible from the process class path");

        final EcjCompilationResult dependency = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "hidden/Dependency.java",
                "package hidden; public final class Dependency { public String value() { return \"loader-only\"; } }"
            ))
        );
        assertTrue(dependency.isSuccess(), dependency.formatDiagnostics());

        final Path dependencyRoot = Files.createTempDirectory("isolated-ecj-loader-only-dependency");
        writeClassBytes(dependencyRoot, dependency.getClassBytes());

        try (URLClassLoader isolatedLoader = isolatedEcjRuntimeLoader();
             URLClassLoader dependencyLoader = new URLClassLoader(new URL[]{dependencyRoot.toUri().toURL()}, null)) {
            assertNotNull(dependencyLoader.getResource("hidden/Dependency.class"));

            final Map<String, Object> result = invokeCompile(
                isolatedLoader,
                Collections.singletonList(new JavaSourceUnit(
                    "example/UsesDependency.java",
                    "package example; public final class UsesDependency { public String call() { return new hidden.Dependency().value(); } }"
                )),
                Collections.<String, byte[]>emptyMap(),
                Collections.<ClassLoader>singletonList(dependencyLoader)
            );

            assertEquals(Boolean.TRUE, result.get(IsolatedEcjCompilerContract.RESULT_SUCCESS), resultDiagnostics(result));
            assertTrue(resultClasses(result).containsKey("example.UsesDependency"));
        }
    }

    @Test
    void nestedRuntimeFacadeRejectsInvalidPayloadFast() throws Exception {
        try (URLClassLoader isolatedLoader = isolatedEcjRuntimeLoader()) {
            final Object facade = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME, true, isolatedLoader)
                .getConstructor()
                .newInstance();
            final Method compile = facade.getClass().getMethod(
                IsolatedEcjCompilerContract.COMPILE_METHOD_NAME,
                List.class,
                Map.class,
                List.class,
                List.class
            );

            assertThrows(IllegalArgumentException.class, () -> {
                try {
                    compile.invoke(facade, Collections.emptyList(), Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
                } catch (final java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        }
    }

    private static URLClassLoader isolatedEcjRuntimeLoader() throws IOException {
        assertTrue(Files.isRegularFile(ECJ_RUNTIME_JAR), ECJ_RUNTIME_JAR + " must exist; test task depends on ecjRuntimeJar");
        return new URLClassLoader(new URL[]{ECJ_RUNTIME_JAR.toUri().toURL()}, null);
    }

    private static Map<String, Object> invokeCompile(
        final ClassLoader isolatedLoader,
        final List<JavaSourceUnit> sources,
        final Map<String, byte[]> generatedBytes,
        final List<ClassLoader> visibilityLoaders
    ) throws Exception {
        final Object facade = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME, true, isolatedLoader)
            .getConstructor()
            .newInstance();
        final Method compile = facade.getClass().getMethod(
            IsolatedEcjCompilerContract.COMPILE_METHOD_NAME,
            List.class,
            Map.class,
            List.class,
            List.class
        );
        return (Map<String, Object>) compile.invoke(
            facade,
            IsolatedEcjCompilerContract.toSourceItems(sources),
            generatedBytes,
            visibilityLoaders,
            Collections.<String>emptyList()
        );
    }

    private static Map<String, byte[]> resultClasses(final Map<String, Object> result) {
        return (Map<String, byte[]>) result.get(IsolatedEcjCompilerContract.RESULT_CLASSES);
    }

    private static String resultDiagnostics(final Map<String, Object> result) {
        return String.valueOf(result.get(IsolatedEcjCompilerContract.RESULT_DIAGNOSTICS));
    }

    private static ClassLoader hostileResourceLoader() {
        return new ClassLoader(null) {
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
    }

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }
}
