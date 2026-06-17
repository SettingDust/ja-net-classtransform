package settingdust.janet.classtransform.compile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class IsolatedEcjRuntimeCompiler {
    public static final String NESTED_RUNTIME_RESOURCE = "META-INF/janet/ecj/ecj-runtime.jar";
    public static final String CACHE_DIRECTORY_NAME = ".janet-ecj-runtime-cache";
    private static final String UNKNOWN_PLUGIN_VERSION = "dev";
    private static final String ECJ_CLASS_PREFIX = prefix("org.eclipse.", "jdt.");
    private static final String ISOLATED_CLASS_PREFIX = "settingdust.janet.classtransform.compile.isolated.";
    private static final String ECJ_RESOURCE_PREFIX = prefix("org/eclipse/", "jdt/");
    private static final String ISOLATED_RESOURCE_PREFIX = "settingdust/janet/classtransform/compile/isolated/";
    private static final String PLUGIN_ENTRY_MANIFEST_ATTRIBUTE = "JANF-Plugin-Entry";

    private final Path compiledOutputDir;
    private final ClassLoader pluginClassLoader;
    private final List<Path> fallbackCandidatePaths;
    private final String expectedPluginEntry;
    private final RuntimeResourceLookup resourceLookup;
    private final Holder holder = new Holder();

    public IsolatedEcjRuntimeCompiler(final Path compiledOutputDir, final ClassLoader pluginClassLoader) {
        this(compiledOutputDir, pluginClassLoader, Collections.<Path>emptyList(), null);
    }

    public IsolatedEcjRuntimeCompiler(final Path compiledOutputDir, final ClassLoader pluginClassLoader, final List<Path> fallbackCandidatePaths, final String expectedPluginEntry) {
        this(compiledOutputDir, pluginClassLoader, fallbackCandidatePaths, expectedPluginEntry, new DefaultRuntimeResourceLookup());
    }

    IsolatedEcjRuntimeCompiler(final Path compiledOutputDir, final ClassLoader pluginClassLoader, final List<Path> fallbackCandidatePaths, final String expectedPluginEntry, final RuntimeResourceLookup resourceLookup) {
        this.compiledOutputDir = compiledOutputDir;
        this.pluginClassLoader = pluginClassLoader;
        this.fallbackCandidatePaths = immutablePaths(fallbackCandidatePaths);
        this.expectedPluginEntry = expectedPluginEntry;
        this.resourceLookup = resourceLookup;
    }

    public EcjCompilationResult compile(final List<JavaSourceUnit> sources, final Map<String, byte[]> generatedBytes, final List<ClassLoader> dependencyLoaders) {
        try {
            return holder.get().compile(sources, generatedBytes, dependencyLoaders, pluginClasspathJars());
        } catch (final IOException e) {
            return failure("Failed to extract isolated ECJ runtime from " + NESTED_RUNTIME_RESOURCE + " into " + cacheRoot() + ": " + e.getMessage());
        } catch (final ReflectiveOperationException e) {
            return failure("Failed to initialize isolated ECJ runtime facade " + IsolatedEcjCompilerContract.FACADE_CLASS_NAME + ": " + e.getMessage());
        }
    }

    private static EcjCompilationResult failure(final String message) {
        return new EcjCompilationResult(
            Collections.<String, byte[]>emptyMap(),
            Collections.singletonList(new EcjDiagnostic(null, 0, message, true))
        );
    }

    private Path cacheRoot() {
        return compiledOutputDir.resolveSibling(CACHE_DIRECTORY_NAME);
    }

    private RuntimeImage initialize() throws IOException, ReflectiveOperationException {
        final byte[] runtimeJar = readNestedRuntimeJar();
        final String sha256 = sha256(runtimeJar);
        final Path jarPath = ensureCachedRuntimeJar(runtimeJar, sha256);
        final IsolatedRuntimeClassLoader loader = new IsolatedRuntimeClassLoader(jarPath.toUri().toURL());
        final Class<?> facadeClass = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME, true, loader);
        final Object facade = facadeClass.getConstructor().newInstance();
        final Method compile = facadeClass.getMethod(
            IsolatedEcjCompilerContract.COMPILE_METHOD_NAME,
            List.class,
            Map.class,
            List.class,
            List.class
        );
        return new RuntimeImage(loader, facade, compile);
    }

    private byte[] readNestedRuntimeJar() throws IOException {
        final URL resource = resourceUrl(NESTED_RUNTIME_RESOURCE);
        if (resource != null) {
            try (InputStream input = resource.openStream()) {
                return readFully(input);
            }
        }

        final FallbackRuntimeJar fallback = readNestedRuntimeJarFromCandidates();
        if (fallback.bytes != null) {
            return fallback.bytes;
        }
        throw new IOException("Missing isolated ECJ runtime resource: " + NESTED_RUNTIME_RESOURCE
            + "; searched fallback candidate jars: " + fallback.searchedCandidates);
    }

    private URL resourceUrl(final String path) {
        return resourceLookup.resourceUrl(pluginClassLoader, path);
    }

    private FallbackRuntimeJar readNestedRuntimeJarFromCandidates() throws IOException {
        final List<Path> candidates = fallbackCandidateJars();
        final List<String> searchedCandidates = new ArrayList<String>();
        byte[] deterministicFallback = null;
        for (final Path candidate : candidates) {
            searchedCandidates.add(candidate.toString());
            final CandidateRuntimeJar candidateRuntimeJar = readCandidateRuntimeJar(candidate);
            if (candidateRuntimeJar.bytes == null) {
                continue;
            }
            if (expectedPluginEntry != null && expectedPluginEntry.equals(candidateRuntimeJar.pluginEntry)) {
                return new FallbackRuntimeJar(candidateRuntimeJar.bytes, searchedCandidates);
            }
            if (deterministicFallback == null) {
                deterministicFallback = candidateRuntimeJar.bytes;
            }
        }
        return new FallbackRuntimeJar(deterministicFallback, searchedCandidates);
    }

    private CandidateRuntimeJar readCandidateRuntimeJar(final Path candidate) throws IOException {
        try (ZipFile zipFile = new ZipFile(candidate.toFile())) {
            final ZipEntry runtimeEntry = zipFile.getEntry(NESTED_RUNTIME_RESOURCE);
            if (runtimeEntry == null) {
                return new CandidateRuntimeJar(null, manifestPluginEntry(zipFile));
            }
            try (InputStream input = zipFile.getInputStream(runtimeEntry)) {
                return new CandidateRuntimeJar(readFully(input), manifestPluginEntry(zipFile));
            }
        }
    }

    private static String manifestPluginEntry(final ZipFile zipFile) throws IOException {
        final ZipEntry manifestEntry = zipFile.getEntry("META-INF/MANIFEST.MF");
        if (manifestEntry == null) {
            return null;
        }
        try (InputStream input = zipFile.getInputStream(manifestEntry)) {
            final Manifest manifest = new Manifest(input);
            final Attributes attributes = manifest.getMainAttributes();
            return attributes.getValue(PLUGIN_ENTRY_MANIFEST_ATTRIBUTE);
        }
    }

    private List<Path> fallbackCandidateJars() throws IOException {
        final Set<Path> jars = new LinkedHashSet<Path>();
        for (final Path path : fallbackCandidatePaths) {
            if (path == null) {
                continue;
            }
            final Path normalized = path.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized) && isJar(normalized)) {
                jars.add(normalized);
                continue;
            }
            if (!Files.isDirectory(normalized)) {
                continue;
            }
            final List<Path> directoryJars = new ArrayList<Path>();
            try (java.util.stream.Stream<Path> paths = Files.list(normalized)) {
                paths
                    .filter(Files::isRegularFile)
                    .filter(IsolatedEcjRuntimeCompiler::isJar)
                    .filter(IsolatedEcjRuntimeCompiler::isClassTransformJarName)
                    .forEach(directoryJars::add);
            }
            Collections.sort(directoryJars);
            jars.addAll(directoryJars);
        }
        final List<Path> sorted = new ArrayList<Path>(jars);
        Collections.sort(sorted);
        return sorted;
    }

    private List<String> pluginClasspathJars() throws IOException {
        final List<String> jars = new ArrayList<String>();
        for (final Path jar : fallbackCandidateJars()) {
            jars.add(jar.toString());
        }
        return Collections.unmodifiableList(jars);
    }

    private static boolean isJar(final Path path) {
        return path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar");
    }

    private static boolean isClassTransformJarName(final Path path) {
        return path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).contains("classtransform");
    }

    private static List<Path> immutablePaths(final List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<Path>(paths));
    }

    private Path ensureCachedRuntimeJar(final byte[] runtimeJar, final String sha256) throws IOException {
        final Path jarPath = cacheRoot()
            .resolve(pluginVersion())
            .resolve(sha256)
            .resolve("ecj-runtime.jar");
        if (isValidCachedJar(jarPath, runtimeJar.length, sha256)) {
            return jarPath;
        }
        Files.createDirectories(jarPath.getParent());
        if (Files.exists(jarPath)) {
            Files.delete(jarPath);
        }
        final Path temp = Files.createTempFile(jarPath.getParent(), "ecj-runtime-", ".tmp");
        boolean moved = false;
        try {
            Files.write(temp, runtimeJar);
            try {
                Files.move(temp, jarPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, jarPath);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(temp);
            }
        }
        if (!isValidCachedJar(jarPath, runtimeJar.length, sha256)) {
            throw new IOException("Extracted isolated ECJ runtime cache entry failed SHA-256 verification: " + jarPath);
        }
        return jarPath;
    }

    private boolean isValidCachedJar(final Path jarPath, final long size, final String sha256) throws IOException {
        if (!Files.isRegularFile(jarPath) || Files.size(jarPath) != size) {
            return false;
        }
        return sha256.equals(sha256(Files.readAllBytes(jarPath)));
    }

    private String pluginVersion() {
        final Package runtimePackage = IsolatedEcjRuntimeCompiler.class.getPackage();
        final String implementationVersion = runtimePackage == null ? null : runtimePackage.getImplementationVersion();
        return implementationVersion == null || implementationVersion.trim().isEmpty() ? UNKNOWN_PLUGIN_VERSION : implementationVersion;
    }

    private static byte[] readFully(final InputStream input) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static String sha256(final byte[] bytes) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(bytes);
            final StringBuilder builder = new StringBuilder(hash.length * 2);
            for (final byte value : hash) {
                final int unsigned = value & 0xff;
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

    private static String prefix(final String first, final String second) {
        return first + second;
    }

    interface RuntimeResourceLookup {
        URL resourceUrl(ClassLoader pluginClassLoader, String path);
    }

    private static final class DefaultRuntimeResourceLookup implements RuntimeResourceLookup {
        @Override
        public URL resourceUrl(final ClassLoader pluginClassLoader, final String path) {
            if (pluginClassLoader == null) {
                return ClassLoader.getSystemResource(path);
            }
            return pluginClassLoader.getResource(path);
        }
    }

    private static final class CandidateRuntimeJar {
        private final byte[] bytes;
        private final String pluginEntry;

        private CandidateRuntimeJar(final byte[] bytes, final String pluginEntry) {
            this.bytes = bytes;
            this.pluginEntry = pluginEntry;
        }
    }

    private static final class FallbackRuntimeJar {
        private final byte[] bytes;
        private final List<String> searchedCandidates;

        private FallbackRuntimeJar(final byte[] bytes, final List<String> searchedCandidates) {
            this.bytes = bytes;
            this.searchedCandidates = searchedCandidates;
        }
    }

    private final class Holder {
        private RuntimeImage runtime;

        private RuntimeImage get() throws IOException, ReflectiveOperationException {
            RuntimeImage current = runtime;
            if (current != null) {
                return current;
            }
            synchronized (this) {
                current = runtime;
                if (current == null) {
                    current = initialize();
                    runtime = current;
                }
                return current;
            }
        }
    }

    private static final class RuntimeImage {
        private final ClassLoader loader;
        private final Object facade;
        private final Method compile;

        private RuntimeImage(final ClassLoader loader, final Object facade, final Method compile) {
            this.loader = loader;
            this.facade = facade;
            this.compile = compile;
        }

        private EcjCompilationResult compile(
            final List<JavaSourceUnit> sources,
            final Map<String, byte[]> generatedBytes,
            final List<ClassLoader> dependencyLoaders,
            final List<String> pluginClasspathJars
        ) throws ReflectiveOperationException {
            try {
                final Object result = compile.invoke(
                    facade,
                    IsolatedEcjCompilerContract.toSourceItems(sources),
                    IsolatedEcjCompilerContract.copyBytes(generatedBytes),
                    dependencyLoaders,
                    pluginClasspathJars
                );
                if (!(result instanceof Map<?, ?>)) {
                    throw new IllegalStateException("Isolated ECJ facade returned non-map result: " + result);
                }
                return IsolatedEcjCompilerContract.toCompilationResult((Map<String, Object>) result);
            } catch (final InvocationTargetException e) {
                final Throwable cause = e.getCause();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw e;
            }
        }
    }

    static final class IsolatedRuntimeClassLoader extends URLClassLoader {
        IsolatedRuntimeClassLoader(final URL runtimeJar) {
            super(new URL[]{runtimeJar}, null);
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && isIsolatedClass(name)) {
                    try {
                        loaded = findClass(name);
                    } catch (final ClassNotFoundException ignored) {
                        loaded = null;
                    }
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
        public URL getResource(final String name) {
            if (isIsolatedResource(name)) {
                final URL resource = findResource(name);
                if (resource != null) {
                    return resource;
                }
            }
            return super.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(final String name) throws IOException {
            if (!isIsolatedResource(name)) {
                return super.getResources(name);
            }
            final List<URL> resources = new ArrayList<URL>();
            final Enumeration<URL> local = findResources(name);
            while (local.hasMoreElements()) {
                resources.add(local.nextElement());
            }
            final Enumeration<URL> delegated = super.getResources(name);
            while (delegated.hasMoreElements()) {
                final URL resource = delegated.nextElement();
                if (!resources.contains(resource)) {
                    resources.add(resource);
                }
            }
            return Collections.enumeration(resources);
        }

        private static boolean isIsolatedClass(final String name) {
            return name.startsWith(ECJ_CLASS_PREFIX) || name.startsWith(ISOLATED_CLASS_PREFIX);
        }

        private static boolean isIsolatedResource(final String name) {
            return name.startsWith(ECJ_RESOURCE_PREFIX) || name.startsWith(ISOLATED_RESOURCE_PREFIX);
        }
    }
}
