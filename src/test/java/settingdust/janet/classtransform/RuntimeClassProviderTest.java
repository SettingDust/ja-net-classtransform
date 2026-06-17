package settingdust.janet.classtransform;

import net.lenni0451.classtransform.utils.tree.IClassProvider;
import org.junit.jupiter.api.Test;
import settingdust.janet.classtransform.compile.EcjClassLoaderCompiler;
import settingdust.janet.classtransform.compile.EcjCompilationResult;
import settingdust.janet.classtransform.compile.JavaSourceUnit;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RuntimeClassProviderTest {
    @Test
    void nestedInFlightScopesResolveTopFrameThenRestoreOuterFrame() throws Exception {
        final EcjCompilationResult outerTarget = compileClass("example.Target", "outer");
        final EcjCompilationResult innerTarget = compileClass("example.Target", "inner");
        final EcjCompilationResult fallbackTarget = compileClass("example.Target", "fallback");
        final Path compiledOutputDir = Files.createTempDirectory("runtime-provider-nested-compiled");
        final Path sourceRoot = Files.createTempDirectory("runtime-provider-nested-source");
        writeClassBytes(compiledOutputDir, fallbackTarget.getClassBytes());

        final RuntimeClassProvider provider = new RuntimeClassProvider(sourceRoot, compiledOutputDir, RuntimeClassProviderTest.class.getClassLoader());

        try (RuntimeClassProvider.Scope outer = provider.enter("example.Target", outerTarget.getClassBytes().get("example.Target"), null, new HashMap<String, byte[]>())) {
            assertArrayEquals(outerTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
            try (RuntimeClassProvider.Scope inner = provider.enter("example.Target", innerTarget.getClassBytes().get("example.Target"), null, new HashMap<String, byte[]>())) {
                assertArrayEquals(innerTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
            }
            assertArrayEquals(outerTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
        }
        assertArrayEquals(fallbackTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
    }

    @Test
    void scopeExitIsFinallySafeAfterTransformFailure() throws Exception {
        final EcjCompilationResult inFlightTarget = compileClass("example.Target", "in-flight");
        final EcjCompilationResult compiledTarget = compileClass("example.Target", "compiled");
        final Path compiledOutputDir = Files.createTempDirectory("runtime-provider-finally-compiled");
        final Path sourceRoot = Files.createTempDirectory("runtime-provider-finally-source");
        writeClassBytes(compiledOutputDir, compiledTarget.getClassBytes());

        final RuntimeClassProvider provider = new RuntimeClassProvider(sourceRoot, compiledOutputDir, RuntimeClassProviderTest.class.getClassLoader());

        assertThrows(IllegalStateException.class, () -> {
            try (RuntimeClassProvider.Scope ignored = provider.enter("example.Target", inFlightTarget.getClassBytes().get("example.Target"), null, new HashMap<String, byte[]>())) {
                assertArrayEquals(inFlightTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
                throw new IllegalStateException("transform failed");
            }
        });

        assertArrayEquals(compiledTarget.getClassBytes().get("example.Target"), provider.getClass("example.Target"));
    }

    @Test
    void currentTargetLoaderHasPriorityOverPluginLoader() throws Exception {
        final EcjCompilationResult targetLoaderClass = compileClass("dependency.Value", "target-loader");
        final EcjCompilationResult pluginLoaderClass = compileClass("dependency.Value", "plugin-loader");
        final Path targetRoot = Files.createTempDirectory("runtime-provider-target-loader");
        final Path pluginRoot = Files.createTempDirectory("runtime-provider-plugin-loader");
        writeClassBytes(targetRoot, targetLoaderClass.getClassBytes());
        writeClassBytes(pluginRoot, pluginLoaderClass.getClassBytes());

        final URLClassLoader targetLoader = new URLClassLoader(new URL[]{targetRoot.toUri().toURL()}, null);
        final URLClassLoader pluginLoader = new URLClassLoader(new URL[]{pluginRoot.toUri().toURL()}, null);
        final RuntimeClassProvider provider = new RuntimeClassProvider(
            Files.createTempDirectory("runtime-provider-loader-source"),
            Files.createTempDirectory("runtime-provider-loader-compiled"),
            pluginLoader
        );

        try (RuntimeClassProvider.Scope ignored = provider.enter("example.Target", new byte[]{1}, targetLoader, new HashMap<String, byte[]>())) {
            assertArrayEquals(targetLoaderClass.getClassBytes().get("dependency.Value"), provider.getClass("dependency.Value"));
        }
    }

    @Test
    void getAllClassesDeduplicatesAndKeepsCompiledOutputPriorityWithMutableResult() throws Exception {
        final EcjCompilationResult compiledFirst = compileClass("duplicate.Found", "compiled");
        final EcjCompilationResult sourceDuplicate = compileClass("duplicate.Found", "source");
        final EcjCompilationResult sourceOnly = compileClass("source.Only", "source-only");
        final Path compiledOutputDir = Files.createTempDirectory("runtime-provider-all-compiled");
        final Path sourceRoot = Files.createTempDirectory("runtime-provider-all-source");
        writeClassBytes(compiledOutputDir, compiledFirst.getClassBytes());
        writeClassBytes(sourceRoot, sourceDuplicate.getClassBytes());
        writeClassBytes(sourceRoot, sourceOnly.getClassBytes());

        final IClassProvider provider = new RuntimeClassProvider(sourceRoot, compiledOutputDir, RuntimeClassProviderTest.class.getClassLoader());

        final Map<String, Supplier<byte[]>> classes = provider.getAllClasses();
        assertEquals(2, classes.size());
        assertArrayEquals(compiledFirst.getClassBytes().get("duplicate.Found"), classes.get("duplicate.Found").get());
        classes.clear();
        assertEquals(2, provider.getAllClasses().size(), "Callers must receive a mutable defensive map");
    }

    @Test
    void getAllClassesSkipsTargetLoaderEnumerationAndCompiledOutputChildren() throws Exception {
        final EcjCompilationResult observedOnly = compileClass("observed.Only", "observed");
        final EcjCompilationResult compiledOnly = compileClass("compiled.Only", "compiled");
        final Path sourceRoot = Files.createTempDirectory("runtime-provider-observed-source");
        final Path compiledOutputDir = sourceRoot.resolve(".compiled");
        writeClassBytes(compiledOutputDir, compiledOnly.getClassBytes());

        final RuntimeClassProvider provider = new RuntimeClassProvider(sourceRoot, compiledOutputDir, RuntimeClassProviderTest.class.getClassLoader());

        final Map<String, Supplier<byte[]>> classes = provider.getAllClasses();
        assertEquals(Collections.singleton("compiled.Only"), classes.keySet());
        assertFalse(classes.containsKey("observed.Only"));
    }

    private static EcjCompilationResult compileClass(final String className, final String value) {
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

    private static void writeClassBytes(final Path root, final Map<String, byte[]> classes) throws IOException {
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            final Path classFile = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(classFile.getParent());
            Files.write(classFile, entry.getValue());
        }
    }
}
