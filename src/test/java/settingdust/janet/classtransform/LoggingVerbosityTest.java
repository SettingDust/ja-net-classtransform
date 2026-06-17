package settingdust.janet.classtransform;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LoggingVerbosityTest {
    @Test
    void productionLogsExcludeHighVolumeClassProviderLookupDetails() throws IOException {
        final String source = read("src/main/java/settingdust/janet/classtransform/RuntimeClassProvider.java");

        assertFalse(source.contains("class provider hit in-flight"));
        assertFalse(source.contains("class provider cached miss"));
        assertFalse(source.contains("class provider cache hit"));
        assertFalse(source.contains("class provider loaded"));
        assertFalse(source.contains("class provider miss"));
    }

    @Test
    void productionLogsExcludePerClassTransformMissDetailsButKeepAppliedSummary() throws IOException {
        final String source = read("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java");

        assertFalse(source.contains("runtime transform match"));
        assertFalse(source.contains("ClassTransform transform result"));
        assertFalse(source.contains("runtime compile check"));
        assertFalse(source.contains("isNearConfiguredTarget"));
        assertFalse(source.contains("near runtime Java transformer target"));
        assertFalse(source.contains("knownTargets="));
        assertTrue(source.contains("ClassTransform transform applied"));
        assertTrue(source.contains("if (transformed != null)"));
    }

    @Test
    void productionLogsExcludeStartupScanAndLifecycleSummaries() throws IOException {
        final String scanner = read("src/main/java/settingdust/janet/classtransform/metadata/TransformerSourceMetadataScanner.java");
        final String plugin = read("src/main/java/settingdust/janet/classtransform/ClassTransformPlugin.java");
        final String runtime = read("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java");

        assertFalse(scanner.contains("ClassTransform source metadata:"));
        assertFalse(plugin.contains("DebugInfo."));
        assertFalse(plugin.contains("current working directory"));
        assertFalse(plugin.contains("ClassTransform plugin init:"));
        assertFalse(plugin.contains("ClassTransform transformer roots:"));
        assertFalse(plugin.contains("ClassTransform source metadata scan:"));
        assertFalse(plugin.contains("ClassTransform runtime Java transformer installed:"));
        assertFalse(runtime.contains("ClassTransform source runtime ready:"));
        assertFalse(runtime.contains("ClassTransform precompiled transformer scan:"));
        assertFalse(runtime.contains("ClassTransform precompiled transformer registration:"));
        assertFalse(plugin.contains("collectSourceTargets"));
    }

    @Test
    void productionLogsIncludeBoundedRecognizedTransformerDetails() throws IOException {
        final String source = read("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java");

        assertTrue(source.contains("ClassTransform recognized runtime Java transformer: transformer="));
        assertTrue(source.contains("ClassTransform recognized precompiled transformer: transformer="));
        assertTrue(source.contains(", targets="));
        assertTrue(source.contains(", targetCount="));
        assertFalse(source.contains("ClassTransform recognized non-transformer"));
        assertFalse(source.contains("ClassTransform classpath"));
        assertFalse(source.contains("ClassTransform config root"));
    }

    @Test
    void productionLogsIncludeStartupDiagnosticsMarkerWithoutProbeNoise() throws IOException {
        final String source = read("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java");

        assertTrue(source.contains("ClassTransform runtime Java diagnostics marker:"));
        assertTrue(source.contains("markerSet=v2"));
        assertTrue(source.contains("targetCount="));
        assertTrue(source.contains("generation="));
        assertFalse(source.contains("probeScope=lermitage-containing"));
        assertFalse(source.contains("probeCap="));
        assertFalse(source.contains("ClassTransform runtime Java transform probe:"));
        assertFalse(source.contains("rawClassName="));
        assertFalse(source.contains("normalizedClassName="));
        assertFalse(source.contains("codeSource="));
        assertFalse(source.contains("resource="));
        assertFalse(source.contains("classBeingRedefined="));
        assertFalse(source.contains("matchedKnownTarget="));
        assertFalse(source.contains("ClassTransform loaded lermitage classes:"));
        assertFalse(source.contains("configuredTargetsAlreadyLoaded="));
        assertFalse(source.contains("ClassTransform loaded lermitage class detail:"));
        assertFalse(source.contains("modifiable="));
        assertFalse(source.contains("ClassTransform loaded lermitage package prefixes:"));
        assertFalse(source.contains("MAX_TRANSFORM_PROBE_LOGS"));
        assertFalse(source.contains("maxProbeLogs="));
        assertFalse(source.contains("lermitage/"));
        assertFalse(source.contains("/lermitage/"));
        assertFalse(source.contains(".lermitage."));
        assertFalse(source.contains("com/intellij/ui/"));
        assertFalse(source.contains("com.intellij.ui."));
        assertFalse(source.contains("com/intellij/ide/plugins/"));
        assertFalse(source.contains("com.intellij.ide.plugins."));
    }

    @Test
    void productionLogsExcludeAggregateRegistrationSummariesButKeepTargetScopedApplicationLogs() throws IOException {
        final String source = read("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java")
            + read("src/main/java/settingdust/janet/classtransform/CompileFailurePolicy.java");

        assertFalse(source.contains("sourcesByTargetClassName.keySet()"));
        assertFalse(source.contains("ClassTransform registered runtime Java transformer:"));
        assertFalse(source.contains("ClassTransform registered precompiled transformer:"));
        assertFalse(source.contains("runtime Java transformer registration: registered="));
        assertTrue(source.contains("ClassTransform ECJ compile start: source="));
        assertTrue(source.contains("ClassTransform ECJ compile success: source="));
        assertTrue(source.contains("ClassTransform ECJ compile failed; skipping transformer and continuing"));
        assertTrue(source.contains("ClassTransform runtime Java target-hit: target="));
        assertTrue(source.contains("ClassTransform runtime Java compile skipped: target="));
        assertTrue(source.contains("compile-cache-hit"));
        assertTrue(source.contains("previous-compile-failure"));
        assertTrue(source.contains("ClassTransform runtime Java transformer registration skipped: target="));
        assertTrue(source.contains("reason=registration-once"));
        assertTrue(source.contains("ClassTransform runtime Java snapshot reconciled:"));
        assertTrue(source.contains("ClassTransform runtime Java transformer registration: target="));
        assertTrue(source.contains("ClassTransform transform applied: target="));
        assertTrue(source.contains("Failed to apply runtime Java ClassTransform transformers to "));
    }

    private static String read(final String relativePath) throws IOException {
        final Path path = Paths.get(relativePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
