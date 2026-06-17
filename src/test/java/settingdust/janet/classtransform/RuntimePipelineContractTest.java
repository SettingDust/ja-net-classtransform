package settingdust.janet.classtransform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import settingdust.janet.classtransform.metadata.TransformerSourceIndex;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadata;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadataScanner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PRD-level runtime contracts for the lightweight global TransformerManager pipeline.
 *
 * <p>These tests deliberately use small local fakes instead of the current production
 * runtime shape. T1 owns the behavior matrix only; T4 owns replacing the runtime with
 * this contract. Safe temporary fixture roots are used throughout.</p>
 */
final class RuntimePipelineContractTest {
    @Test
    void startupScansMetadataButDoesNotCompileAndNonTargetsDoNotCompile() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-startup");
        writeTransformer(sourceRoot.resolve("example/TargetTransformer.java"),
            "example.Target",
            "// value: transformed");
        final RecordingCompiler compiler = new RecordingCompiler();

        final ContractRuntime runtime = ContractRuntime.start(sourceRoot, compiler, new RecordingGlobalManager());

        assertEquals(Collections.singletonList("example.Target"), runtime.indexedTargets());
        assertEquals(0, compiler.totalCompiles(), "Startup metadata scan must not eagerly compile transformer sources");

        assertEquals("original", runtime.transform(LoaderDomain.named("loader-a"), "example.NotTarget", "original"));
        assertEquals(0, compiler.totalCompiles(), "Non-target transform events must not trigger lazy compilation");
    }

    @Test
    void targetHitLazilyCompilesAndRegistersWithGeneratedUniqueBinaryName() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-lazy-hit");
        final Path source = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformer(source, "example.Target", "// value: transformed");
        final RecordingCompiler compiler = new RecordingCompiler();
        final RecordingGlobalManager manager = new RecordingGlobalManager();
        final ContractRuntime runtime = ContractRuntime.start(sourceRoot, compiler, manager);

        final String transformed = runtime.transform(LoaderDomain.named("loader-a"), "example.Target", "original");

        assertEquals("transformed", transformed);
        assertEquals(1, compiler.compileCount(source, "loader-a"));
        assertEquals(1, manager.registrationCount("example.Target", "loader-a"));
        assertTrue(manager.onlyRegistration().generatedBinaryName.contains("$generated$loader_a$"));
    }

    @Test
    void defaultCompileFailureSkipsFailedTransformerAndContinuesOthers() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-failure");
        writeTransformer(sourceRoot.resolve("example/BrokenTransformer.java"),
            "example.Target",
            "// compile-fail\n// value: broken");
        writeTransformer(sourceRoot.resolve("example/WorkingTransformer.java"),
            "example.Target",
            "// value: working");
        final RecordingCompiler compiler = new RecordingCompiler();
        final RecordingGlobalManager manager = new RecordingGlobalManager();

        final String transformed = ContractRuntime.start(sourceRoot, compiler, manager)
            .transform(LoaderDomain.named("loader-a"), "example.Target", "original");

        assertEquals("working", transformed);
        assertEquals(2, compiler.totalCompiles());
        assertEquals(1, manager.totalRegistrations(), "Only the successfully compiled transformer is registered");
        assertEquals(1, compiler.failures().size(), "Default mode records the failed transformer and continues");
        assertTrue(compiler.failures().get(0).contains("BrokenTransformer.java"));
    }

    @Test
    void targetLoaderOnlyDependencyIsVerifiedThroughRuntimeExecutionContract() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-loader-dependency");
        writeTransformer(sourceRoot.resolve("example/TargetTransformer.java"),
            "example.Target",
            "// requires: hidden.Dependency\n// value-from-dependency: hidden.Dependency");
        final LoaderDomain targetLoader = LoaderDomain.named("loader-a").withDependency("hidden.Dependency", "dependency-visible-at-runtime");

        final String transformed = ContractRuntime.start(sourceRoot, new RecordingCompiler(), new RecordingGlobalManager())
            .transform(targetLoader, "example.Target", "original");

        assertEquals("dependency-visible-at-runtime", transformed);
    }

    @Test
    void sameSourceAndDuplicateTransformerNamesAreIsolatedByLoaderNamespace() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-loader-isolation");
        final Path first = sourceRoot.resolve("first/DuplicateTransformer.java");
        final Path second = sourceRoot.resolve("second/DuplicateTransformer.java");
        writeTransformer(first, "example.Target", "// value: first");
        writeTransformer(second, "example.Other", "// value: second");
        final RecordingGlobalManager manager = new RecordingGlobalManager();
        final ContractRuntime runtime = ContractRuntime.start(sourceRoot, new RecordingCompiler(), manager);
        final LoaderDomain loaderA = LoaderDomain.named("loader-a");
        final LoaderDomain loaderB = LoaderDomain.named("loader-b");

        assertEquals("first", runtime.transform(loaderA, "example.Target", "original"));
        assertEquals("first", runtime.transform(loaderB, "example.Target", "original"));
        assertEquals("second", runtime.transform(loaderA, "example.Other", "original"));

        final Registration firstA = manager.registrationFor(first, "example.Target", "loader-a");
        final Registration firstB = manager.registrationFor(first, "example.Target", "loader-b");
        final Registration secondA = manager.registrationFor(second, "example.Other", "loader-a");
        assertNotEquals(firstA.generatedBinaryName, firstB.generatedBinaryName);
        assertNotEquals(firstA.generatedBinaryName, secondA.generatedBinaryName);
    }

    @Test
    void multiTargetTransformerCompilesOncePerLoaderDomainAndRegistersEachTarget() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-multi-target");
        final Path source = sourceRoot.resolve("example/MultiTransformer.java");
        writeTransformer(source,
            Arrays.asList("example.FirstTarget", "example.SecondTarget"),
            "// value: multi");
        final RecordingCompiler compiler = new RecordingCompiler();
        final RecordingGlobalManager manager = new RecordingGlobalManager();
        final ContractRuntime runtime = ContractRuntime.start(sourceRoot, compiler, manager);
        final LoaderDomain loader = LoaderDomain.named("loader-a");

        assertEquals("multi", runtime.transform(loader, "example.FirstTarget", "original-first"));
        assertEquals("multi", runtime.transform(loader, "example.SecondTarget", "original-second"));

        assertEquals(1, compiler.compileCount(source, "loader-a"), "One compatible loader-domain compile can serve all targets from the same source");
        assertEquals(1, manager.registrationCount("example.FirstTarget", "loader-a"));
        assertEquals(1, manager.registrationCount("example.SecondTarget", "loader-a"));
    }

    @Test
    void concurrentRepeatedTargetHitsAreIdempotentForCompileAndRegistration() throws Exception {
        final Path sourceRoot = Files.createTempDirectory("runtime-contract-concurrency");
        final Path source = sourceRoot.resolve("example/TargetTransformer.java");
        writeTransformer(source, "example.Target", "// value: transformed");
        final RecordingCompiler compiler = new RecordingCompiler();
        final RecordingGlobalManager manager = new RecordingGlobalManager();
        final ContractRuntime runtime = ContractRuntime.start(sourceRoot, compiler, manager);
        final LoaderDomain loader = LoaderDomain.named("loader-a");
        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService executor = Executors.newFixedThreadPool(8);
        final List<Future<String>> results = new ArrayList<Future<String>>();
        for (int i = 0; i < 16; i++) {
            results.add(executor.submit(() -> {
                start.await(5L, TimeUnit.SECONDS);
                return runtime.transform(loader, "example.Target", "original");
            }));
        }

        start.countDown();
        for (final Future<String> result : results) {
            assertEquals("transformed", result.get(10L, TimeUnit.SECONDS));
        }
        executor.shutdownNow();

        assertEquals(1, compiler.compileCount(source, "loader-a"));
        assertEquals(1, manager.registrationCount("example.Target", "loader-a"));
    }

    private static void writeTransformer(final Path source, final String target, final String bodyComment) throws IOException {
        writeTransformer(source, Collections.singletonList(target), bodyComment);
    }

    private static void writeTransformer(final Path source, final List<String> targets, final String bodyComment) throws IOException {
        Files.createDirectories(source.getParent());
        final String simpleName = source.getFileName().toString().replace(".java", "");
        final String packageName = source.getParent().getFileName().toString();
        final StringBuilder targetList = new StringBuilder();
        for (int i = 0; i < targets.size(); i++) {
            if (i > 0) targetList.append(", ");
            targetList.append('"').append(targets.get(i)).append('"');
        }
        Files.write(source, Arrays.asList(
            "package " + packageName + ";",
            "@Mixin(targets = {" + targetList + "})",
            "public class " + simpleName + " {",
            "  " + bodyComment.replace("\n", "\n  "),
            "}"
        ), StandardCharsets.UTF_8);
    }

    private static final class ContractRuntime {
        private final Map<String, List<TransformerSourceMetadata>> sourcesByTarget;
        private final RecordingCompiler compiler;
        private final RecordingGlobalManager manager;
        private final ConcurrentHashMap<CompileKey, CompiledTransformer> compiled = new ConcurrentHashMap<CompileKey, CompiledTransformer>();
        private final ConcurrentHashMap<RegistrationKey, Registration> registered = new ConcurrentHashMap<RegistrationKey, Registration>();

        private ContractRuntime(
            final Map<String, List<TransformerSourceMetadata>> sourcesByTarget,
            final RecordingCompiler compiler,
            final RecordingGlobalManager manager
        ) {
            this.sourcesByTarget = sourcesByTarget;
            this.compiler = compiler;
            this.manager = manager;
        }

        private static ContractRuntime start(final Path sourceRoot, final RecordingCompiler compiler, final RecordingGlobalManager manager) {
            final TransformerSourceIndex index = new TransformerSourceMetadataScanner().scan(sourceRoot);
            final Map<String, List<TransformerSourceMetadata>> byTarget = new LinkedHashMap<String, List<TransformerSourceMetadata>>();
            for (final TransformerSourceMetadata source : index.getSources()) {
                for (final String target : source.getTargetClassNames()) {
                    List<TransformerSourceMetadata> sources = byTarget.get(target);
                    if (sources == null) {
                        sources = new ArrayList<TransformerSourceMetadata>();
                        byTarget.put(target, sources);
                    }
                    sources.add(source);
                }
            }
            return new ContractRuntime(byTarget, compiler, manager);
        }

        private List<String> indexedTargets() {
            return new ArrayList<String>(sourcesByTarget.keySet());
        }

        private String transform(final LoaderDomain loader, final String target, final String original) {
            final List<TransformerSourceMetadata> sources = sourcesByTarget.get(target);
            if (sources == null || sources.isEmpty()) {
                return original;
            }
            String result = original;
            for (final TransformerSourceMetadata source : sources) {
                final CompileKey compileKey = new CompileKey(source.getSourcePath(), sourceHash(source.getSourcePath()), loader.id);
                final CompiledTransformer compiledTransformer;
                try {
                    compiledTransformer = compiled.computeIfAbsent(compileKey, key -> compiler.compile(source, key, loader));
                } catch (final RuntimeException failure) {
                    compiler.recordFailure(source.getSourcePath(), loader, failure);
                    continue;
                }
                final RegistrationKey registrationKey = new RegistrationKey(source.getSourcePath(), target, loader.id, compiledTransformer.generatedBinaryName);
                final Registration registration = registered.computeIfAbsent(registrationKey, key -> manager.register(key, compiledTransformer));
                result = manager.execute(registration, loader, target, result);
            }
            return result;
        }
    }

    private static final class RecordingCompiler {
        private final ConcurrentHashMap<CompileKey, AtomicInteger> counts = new ConcurrentHashMap<CompileKey, AtomicInteger>();
        private final List<String> failures = Collections.synchronizedList(new ArrayList<String>());

        private CompiledTransformer compile(final TransformerSourceMetadata source, final CompileKey key, final LoaderDomain loader) {
            counts.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
            final String text = read(source.getSourcePath());
            if (text.contains("compile-fail")) {
                throw new IllegalStateException("compile failed by contract fixture");
            }
            final String requiredDependency = marker(text, "requires");
            if (requiredDependency != null && !loader.dependencies.containsKey(requiredDependency)) {
                throw new IllegalStateException("missing loader-only dependency " + requiredDependency);
            }
            final String generatedBinaryName = source.getTransformerClassName()
                + "$generated$" + loader.id.replace('-', '_')
                + "$" + shortHash(key.sourceHash);
            final String dependencyMarker = marker(text, "value-from-dependency");
            final String value = dependencyMarker == null ? marker(text, "value") : loader.dependencies.get(dependencyMarker);
            return new CompiledTransformer(source.getSourcePath(), generatedBinaryName, value == null ? "transformed" : value);
        }

        private int totalCompiles() {
            int total = 0;
            for (final AtomicInteger count : counts.values()) {
                total += count.get();
            }
            return total;
        }

        private int compileCount(final Path source, final String loaderId) {
            int total = 0;
            final Path normalized = source.toAbsolutePath().normalize();
            for (final Map.Entry<CompileKey, AtomicInteger> entry : counts.entrySet()) {
                if (entry.getKey().source.equals(normalized) && entry.getKey().loaderId.equals(loaderId)) {
                    total += entry.getValue().get();
                }
            }
            return total;
        }

        private void recordFailure(final Path source, final LoaderDomain loader, final RuntimeException failure) {
            failures.add(source.getFileName() + " loader=" + loader.id + " error=" + failure.getMessage());
        }

        private List<String> failures() {
            return failures;
        }
    }

    private static final class RecordingGlobalManager {
        private final List<Registration> registrations = Collections.synchronizedList(new ArrayList<Registration>());

        private Registration register(final RegistrationKey key, final CompiledTransformer transformer) {
            final Registration registration = new Registration(key.source, key.target, key.loaderId, key.generatedBinaryName, transformer.value);
            registrations.add(registration);
            return registration;
        }

        private String execute(final Registration registration, final LoaderDomain loader, final String target, final String currentValue) {
            assertEquals(loader.id, registration.loaderId, "Execution must use the same target loader domain that compiled/registered the transformer");
            assertEquals(target, registration.target, "Registration dispatch key must include the normalized target class");
            return registration.value;
        }

        private int totalRegistrations() {
            return registrations.size();
        }

        private int registrationCount(final String target, final String loaderId) {
            int total = 0;
            synchronized (registrations) {
                for (final Registration registration : registrations) {
                    if (registration.target.equals(target) && registration.loaderId.equals(loaderId)) {
                        total++;
                    }
                }
            }
            return total;
        }

        private Registration onlyRegistration() {
            assertEquals(1, registrations.size());
            return registrations.get(0);
        }

        private Registration registrationFor(final Path source, final String target, final String loaderId) {
            final Path normalized = source.toAbsolutePath().normalize();
            synchronized (registrations) {
                for (final Registration registration : registrations) {
                    if (registration.source.equals(normalized) && registration.target.equals(target) && registration.loaderId.equals(loaderId)) {
                        return registration;
                    }
                }
            }
            throw new AssertionError("Missing registration for " + normalized + " target=" + target + " loader=" + loaderId);
        }
    }

    private static final class LoaderDomain {
        private final String id;
        private final Map<String, String> dependencies;

        private LoaderDomain(final String id, final Map<String, String> dependencies) {
            this.id = id;
            this.dependencies = dependencies;
        }

        private static LoaderDomain named(final String id) {
            return new LoaderDomain(id, new LinkedHashMap<String, String>());
        }

        private LoaderDomain withDependency(final String className, final String runtimeValue) {
            final Map<String, String> copy = new LinkedHashMap<String, String>(dependencies);
            copy.put(className, runtimeValue);
            return new LoaderDomain(id, copy);
        }
    }

    private static final class CompiledTransformer {
        private final Path source;
        private final String generatedBinaryName;
        private final String value;

        private CompiledTransformer(final Path source, final String generatedBinaryName, final String value) {
            this.source = source.toAbsolutePath().normalize();
            this.generatedBinaryName = generatedBinaryName;
            this.value = value;
        }
    }

    private static final class Registration {
        private final Path source;
        private final String target;
        private final String loaderId;
        private final String generatedBinaryName;
        private final String value;

        private Registration(final Path source, final String target, final String loaderId, final String generatedBinaryName, final String value) {
            this.source = source.toAbsolutePath().normalize();
            this.target = target;
            this.loaderId = loaderId;
            this.generatedBinaryName = generatedBinaryName;
            this.value = value;
        }
    }

    private static final class CompileKey {
        private final Path source;
        private final String sourceHash;
        private final String loaderId;

        private CompileKey(final Path source, final String sourceHash, final String loaderId) {
            this.source = source.toAbsolutePath().normalize();
            this.sourceHash = sourceHash;
            this.loaderId = loaderId;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) return true;
            if (!(other instanceof CompileKey)) return false;
            final CompileKey that = (CompileKey) other;
            return source.equals(that.source) && sourceHash.equals(that.sourceHash) && loaderId.equals(that.loaderId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(source, sourceHash, loaderId);
        }
    }

    private static final class RegistrationKey {
        private final Path source;
        private final String target;
        private final String loaderId;
        private final String generatedBinaryName;

        private RegistrationKey(final Path source, final String target, final String loaderId, final String generatedBinaryName) {
            this.source = source.toAbsolutePath().normalize();
            this.target = target;
            this.loaderId = loaderId;
            this.generatedBinaryName = generatedBinaryName;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) return true;
            if (!(other instanceof RegistrationKey)) return false;
            final RegistrationKey that = (RegistrationKey) other;
            return source.equals(that.source)
                && target.equals(that.target)
                && loaderId.equals(that.loaderId)
                && generatedBinaryName.equals(that.generatedBinaryName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(source, target, loaderId, generatedBinaryName);
        }
    }

    private static String marker(final String text, final String name) {
        final String prefix = "// " + name + ":";
        for (final String line : text.split("\\R")) {
            final String trimmed = line.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static String read(final Path source) {
        try {
            return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to read contract fixture " + source, e);
        }
    }

    private static String sourceHash(final Path source) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(Files.readAllBytes(source));
            final StringBuilder builder = new StringBuilder(hash.length * 2);
            for (final byte value : hash) {
                builder.append(String.format("%02x", value & 0xff));
            }
            return builder.toString();
        } catch (final IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to hash contract fixture " + source, e);
        }
    }

    private static String shortHash(final String hash) {
        return hash.substring(0, 12);
    }
}
