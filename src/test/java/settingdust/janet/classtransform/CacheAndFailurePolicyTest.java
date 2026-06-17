package settingdust.janet.classtransform;

import settingdust.janet.classtransform.compile.EcjClassLoaderCompiler;
import settingdust.janet.classtransform.compile.EcjCompilationResult;
import settingdust.janet.classtransform.compile.JavaSourceUnit;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CacheAndFailurePolicyTest {
    @Test
    void compileCacheKeySeparatesSameSourceAcrossTargetLoadersAndVisibilityDomains() throws Exception {
        final URLClassLoader firstLoader = isolatedLoader("first");
        final URLClassLoader secondLoader = isolatedLoader("second");

        final RuntimePolicyKeys.CompileCacheKey first = RuntimePolicyKeys.compileCacheKey(
            "source-sha",
            firstLoader,
            RuntimePolicyKeys.CompilerVisibilityDomain.of(Arrays.<ClassLoader>asList(firstLoader, CacheAndFailurePolicyTest.class.getClassLoader())),
            "metadata-fingerprint"
        );
        final RuntimePolicyKeys.CompileCacheKey second = RuntimePolicyKeys.compileCacheKey(
            "source-sha",
            secondLoader,
            RuntimePolicyKeys.CompilerVisibilityDomain.of(Arrays.<ClassLoader>asList(secondLoader, CacheAndFailurePolicyTest.class.getClassLoader())),
            "metadata-fingerprint"
        );

        assertNotEquals(first, second);
        assertEquals(RuntimePolicyKeys.loaderIdentity(firstLoader), first.getTargetLoaderIdentity());
        assertEquals(
            Arrays.asList(RuntimePolicyKeys.loaderIdentity(firstLoader), RuntimePolicyKeys.loaderIdentity(CacheAndFailurePolicyTest.class.getClassLoader())),
            first.getCompilerVisibilityDomain().getLoaderIdentities()
        );
    }

    @Test
    void registrationKeyIsDistinctFromCompileKeyAndIncludesTargetAndGeneratedNamespace() throws Exception {
        final URLClassLoader firstLoader = isolatedLoader("first-registration");
        final URLClassLoader secondLoader = isolatedLoader("second-registration");

        final RuntimePolicyKeys.RegistrationKey first = RuntimePolicyKeys.registrationKey(
            "source-sha",
            "example/Target",
            firstLoader,
            "generated.example.TargetTransformer$loader1"
        );
        final RuntimePolicyKeys.RegistrationKey second = RuntimePolicyKeys.registrationKey(
            "source-sha",
            "example.Target",
            secondLoader,
            "generated.example.TargetTransformer$loader2"
        );

        assertEquals("example.Target", first.getTargetClassName());
        assertNotEquals(first, second);
        assertNotEquals(first.getTransformerBinaryNamespace(), second.getTransformerBinaryNamespace());
    }

    @Test
    void transformDispatchKeyUsesOnlyNormalizedTargetAndLoaderSnapshotLookupDimensions() throws Exception {
        final URLClassLoader loader = isolatedLoader("dispatch");

        final RuntimePolicyKeys.TransformDispatchKey slash = RuntimePolicyKeys.transformDispatchKey("example/Target", loader);
        final RuntimePolicyKeys.TransformDispatchKey dotted = RuntimePolicyKeys.transformDispatchKey("example.Target", loader);

        assertEquals(slash, dotted);
        assertEquals("example.Target", slash.getNormalizedTargetClassName());
        assertEquals(RuntimePolicyKeys.loaderIdentity(loader), slash.getTargetLoaderIdentity());
    }

    @Test
    void sameRegistrationKeyRunsAtMostOnceAcrossConcurrentRequests() throws Exception {
        final KeyedOnce<RuntimePolicyKeys.RegistrationKey> once = new KeyedOnce<>();
        final RuntimePolicyKeys.RegistrationKey key = RuntimePolicyKeys.registrationKey(
            "source-sha",
            "example.Target",
            isolatedLoader("once"),
            "generated.example.TargetTransformer$once"
        );
        final AtomicInteger registrations = new AtomicInteger();
        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                executor.submit(() -> {
                    start.await(5L, TimeUnit.SECONDS);
                    once.run(key, () -> {
                        registrations.incrementAndGet();
                        return null;
                    });
                    return null;
                });
            }
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(5L, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertEquals(1, registrations.get());
        assertFalse(once.run(key, () -> {
            registrations.incrementAndGet();
            return null;
        }));
        assertEquals(1, registrations.get());
    }

    @Test
    void defaultCompileFailurePolicySkipsFailedTransformerAndKeepsDiagnosticsForLogging() {
        final EcjCompilationResult result = new EcjClassLoaderCompiler(Collections.<ClassLoader>emptyList()).compile(
            Collections.singletonList(new JavaSourceUnit(
                "example/BrokenTransformer.java",
                "package example; public final class BrokenTransformer { MissingDependency value; }"
            ))
        );
        assertFalse(result.isSuccess());
        final ClassLoader loader = CacheAndFailurePolicyTest.class.getClassLoader();
        final RuntimePolicyKeys.CompileCacheKey key = RuntimePolicyKeys.compileCacheKey(
            "source-sha",
            loader,
            RuntimePolicyKeys.CompilerVisibilityDomain.of(Collections.singletonList(loader)),
            "metadata-fingerprint"
        );

        final CompileFailurePolicy.CompileFailureDecision decision = CompileFailurePolicy.skipAndContinue(
            key,
            Paths.get("safe-fixtures/example/BrokenTransformer.java"),
            loader,
            result
        );

        assertEquals(CompileFailurePolicy.CompileFailureAction.SKIP_AND_CONTINUE, decision.getAction());
        assertTrue(decision.shouldContinue());
        final String diagnostics = decision.getDiagnosticMessages().toString();
        assertTrue(diagnostics.contains("BrokenTransformer.java"), diagnostics);
        assertTrue(diagnostics.contains("MissingDependency"), diagnostics);
        assertTrue(diagnostics.contains(RuntimePolicyKeys.loaderIdentity(loader)), diagnostics);
    }

    private static URLClassLoader isolatedLoader(final String name) throws Exception {
        return new URLClassLoader(new URL[]{Paths.get("build", "tmp", name).toUri().toURL()}, null);
    }
}
