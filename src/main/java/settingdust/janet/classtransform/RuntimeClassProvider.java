package settingdust.janet.classtransform;

import net.lenni0451.classtransform.utils.tree.IClassProvider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

final class RuntimeClassProvider implements IClassProvider {
    private final Path sourceRoot;
    private final Path compiledOutputDir;
    private final ClassLoader pluginClassLoader;
    private final ThreadLocal<ArrayDeque<Frame>> frames = new ThreadLocal<ArrayDeque<Frame>>() {
        @Override
        protected ArrayDeque<Frame> initialValue() {
            return new ArrayDeque<>();
        }
    };

    RuntimeClassProvider(final Path sourceRoot, final Path compiledOutputDir, final ClassLoader pluginClassLoader) {
        this.sourceRoot = sourceRoot;
        this.compiledOutputDir = compiledOutputDir;
        this.pluginClassLoader = pluginClassLoader;
    }

    Scope enter(final String targetClassName, final byte[] targetBytes, final ClassLoader targetLoader, final Map<String, byte[]> compiledClassBytes) {
        frames.get().push(new Frame(normalizeClassName(targetClassName), targetBytes, targetLoader, compiledClassBytes));
        return new Scope();
    }

    @Override
    public byte[] getClass(final String className) throws ClassNotFoundException {
        final String normalized = normalizeClassName(className);
        for (final Frame frame : frames.get()) {
            if (frame.targetClassName != null && frame.targetClassName.equals(normalized) && frame.targetBytes != null) {
                return frame.targetBytes.clone();
            }
            final byte[] compiledBytes = frame.compiledClassBytes.get(normalized);
            if (compiledBytes != null) {
                return compiledBytes.clone();
            }
        }
        final byte[] compiledOutputBytes = readClassFile(compiledOutputDir, normalized);
        if (compiledOutputBytes != null) {
            return compiledOutputBytes;
        }
        final byte[] sourceRootBytes = readClassFile(sourceRoot, normalized);
        if (sourceRootBytes != null) {
            return sourceRootBytes;
        }
        for (final Frame frame : frames.get()) {
            final byte[] targetLoaderBytes = readResource(frame.targetLoader, normalized);
            if (targetLoaderBytes != null) {
                return targetLoaderBytes;
            }
        }
        final byte[] pluginBytes = readResource(pluginClassLoader, normalized);
        if (pluginBytes != null) {
            return pluginBytes;
        }
        final byte[] systemBytes = readResource(null, normalized);
        if (systemBytes != null) {
            return systemBytes;
        }
        throw new ClassNotFoundException(className);
    }

    @Override
    public Map<String, Supplier<byte[]>> getAllClasses() {
        final Map<String, Supplier<byte[]>> classes = new LinkedHashMap<>();
        addClasses(classes, compiledOutputDir);
        final Path normalizedSourceRoot = sourceRoot.toAbsolutePath().normalize();
        final Path normalizedCompiledOutputDir = compiledOutputDir.toAbsolutePath().normalize();
        if (!normalizedSourceRoot.equals(normalizedCompiledOutputDir) && !normalizedSourceRoot.startsWith(normalizedCompiledOutputDir)) {
            addClasses(classes, sourceRoot);
        }
        return new LinkedHashMap<>(classes);
    }

    private static void addClasses(final Map<String, Supplier<byte[]>> classes, final Path root) {
        for (final String className : ClassTransformPlugin.discoverTransformerClassNames(root)) {
            if (classes.containsKey(className)) {
                continue;
            }
            classes.put(className, () -> {
                final byte[] bytes = readClassFile(root, className);
                if (bytes == null) {
                    throw new IllegalStateException("Missing class bytes for " + className + " under " + root);
                }
                return bytes;
            });
        }
    }

    private static byte[] readClassFile(final Path root, final String className) {
        final Path classFile = root.resolve(className.replace('.', '/') + ".class");
        if (!Files.isRegularFile(classFile)) {
            return null;
        }
        try {
            return Files.readAllBytes(classFile);
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to read class file " + classFile, e);
        }
    }

    private static byte[] readResource(final ClassLoader loader, final String className) {
        final String resourceName = normalizeClassName(className).replace('.', '/') + ".class";
        final InputStream stream = loader == null ? ClassLoader.getSystemResourceAsStream(resourceName) : loader.getResourceAsStream(resourceName);
        if (stream == null) {
            return null;
        }
        try {
            return readFully(stream);
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to read class resource " + resourceName, e);
        } finally {
            try {
                stream.close();
            } catch (final IOException ignored) {
            }
        }
    }

    static String normalizeClassName(final String className) {
        return className == null ? null : className.replace('/', '.');
    }

    private static byte[] readFully(final InputStream stream) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    final class Scope implements AutoCloseable {
        private boolean closed;

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            final ArrayDeque<Frame> stack = frames.get();
            if (!stack.isEmpty()) {
                stack.pop();
            }
            if (stack.isEmpty()) {
                frames.remove();
            }
        }
    }

    private static final class Frame {
        private final String targetClassName;
        private final byte[] targetBytes;
        private final ClassLoader targetLoader;
        private final Map<String, byte[]> compiledClassBytes;

        private Frame(final String targetClassName, final byte[] targetBytes, final ClassLoader targetLoader, final Map<String, byte[]> compiledClassBytes) {
            this.targetClassName = targetClassName;
            this.targetBytes = targetBytes == null ? null : targetBytes.clone();
            this.targetLoader = targetLoader;
            this.compiledClassBytes = compiledClassBytes == null ? Collections.<String, byte[]>emptyMap() : compiledClassBytes;
        }
    }
}
