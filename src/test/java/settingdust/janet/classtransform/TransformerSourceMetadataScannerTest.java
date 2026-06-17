package settingdust.janet.classtransform;

import org.junit.jupiter.api.Test;
import settingdust.janet.classtransform.metadata.TransformerSourceIndex;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadata;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadataScanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TransformerSourceMetadataScannerTest {
    private final TransformerSourceMetadataScanner scanner = new TransformerSourceMetadataScanner();

    @Test
    void scansJavaSourcesRecursivelyAndExtractsStringCTransformerMetadata() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index");
        write(root.resolve("example/NestedTransformer.java"),
            "package example;\n" +
                "@CTransformer(name = \"example.Target\")\n" +
                "public class NestedTransformer {}\n");
        write(root.resolve("ignored.txt"), "@CTransformer(name = \"ignored.Target\")");

        final TransformerSourceIndex index = scanner.scan(root);

        assertEquals(1, index.getSources().size());
        assertEquals(root.resolve("example/NestedTransformer.java"), index.getSources().get(0).getSourcePath());
        assertEquals("example.NestedTransformer", index.getSources().get(0).getTransformerClassName());
        assertEquals(Collections.singletonList("example.Target"), index.getSources().get(0).getTargetClassNames());
        assertTrue(index.getDiagnostics().isEmpty(), "String target metadata should not produce diagnostics");
    }

    @Test
    void extractsSupportedTranslatedStringMixinMetadata() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index-mixin");
        write(root.resolve("example/MixinTransformer.java"),
            "package example;\n" +
                "@Mixin(targets = {\"example.FirstTarget\", \"example.SecondTarget\"})\n" +
                "class MixinTransformer {}\n");

        final TransformerSourceMetadata metadata = scanner.scan(root).getSources().get(0);

        assertEquals(Arrays.asList("example.FirstTarget", "example.SecondTarget"), metadata.getTargetClassNames());
        assertTrue(metadata.getDiagnostics().isEmpty());
    }

    @Test
    void reportsUnsupportedClassLiteralMetadataWithoutLoadingTargetClass() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index-class-literal");
        write(root.resolve("example/ClassLiteralTransformer.java"),
            "package example;\n" +
                "@Mixin(example.Target.class)\n" +
                "public class ClassLiteralTransformer {}\n");

        final TransformerSourceMetadata metadata = scanner.scan(root).getSources().get(0);

        assertTrue(metadata.getTargetClassNames().isEmpty());
        assertTrue(metadata.getDiagnostics().stream().anyMatch(diagnostic ->
            diagnostic.getMessage().contains("class-literal target metadata")));
        assertTrue(metadata.getDiagnostics().stream().anyMatch(diagnostic ->
            diagnostic.getMessage().contains("No supported string target metadata")));
    }

    @Test
    void reportsMissingMetadataDiagnostics() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index-missing");
        write(root.resolve("example/MissingMetadataTransformer.java"),
            "package example;\n" +
                "public class MissingMetadataTransformer {}\n");

        final TransformerSourceIndex index = scanner.scan(root);

        assertEquals(1, index.getSources().size());
        assertTrue(index.getSources().get(0).getTargetClassNames().isEmpty());
        assertEquals(1, index.getDiagnostics().size());
        assertTrue(index.getDiagnostics().get(0).getMessage().contains("No supported string target metadata"));
    }

    @Test
    void returnsNoSourcesForMissingSourceRoot() {
        final TransformerSourceIndex index = scanner.scan(new PathBuilder().missingPath());

        assertTrue(index.getSources().isEmpty());
        assertTrue(index.getDiagnostics().isEmpty());
    }

    @Test
    void producesDeterministicSourceAndTargetOrdering() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index-order");
        write(root.resolve("zeta/ZetaTransformer.java"),
            "package zeta;\n" +
                "@CTransformer(name = \"example.ZTarget\")\n" +
                "public class ZetaTransformer {}\n");
        write(root.resolve("alpha/AlphaTransformer.java"),
            "package alpha;\n" +
                "@CTransformer(name = \"example.BTarget\")\n" +
                "@Mixin(targets = \"example.ATarget\")\n" +
                "public class AlphaTransformer {}\n");

        final TransformerSourceIndex index = scanner.scan(root);

        assertEquals(root.resolve("alpha/AlphaTransformer.java"), index.getSources().get(0).getSourcePath());
        assertEquals(root.resolve("zeta/ZetaTransformer.java"), index.getSources().get(1).getSourcePath());
        assertEquals(Arrays.asList("example.ATarget", "example.BTarget"), index.getSources().get(0).getTargetClassNames());
    }

    @Test
    void scannerDoesNotLoadTargetClasses() throws IOException {
        final Path root = Files.createTempDirectory("transformer-source-index-no-load");
        write(root.resolve("example/NoLoadTransformer.java"),
            "package example;\n" +
                "@CTransformer(name = \"example.TargetThatMustNotLoad\")\n" +
                "public class NoLoadTransformer {}\n");

        final ClassLoader originalLoader = Thread.currentThread().getContextClassLoader();
        final RecordingClassLoader recordingLoader = new RecordingClassLoader(originalLoader);
        Thread.currentThread().setContextClassLoader(recordingLoader);
        try {
            assertEquals(
                Collections.singletonList("example.TargetThatMustNotLoad"),
                scanner.scan(root).getSources().get(0).getTargetClassNames()
            );
            assertFalse(recordingLoader.wasAskedToLoadTarget());
        } finally {
            Thread.currentThread().setContextClassLoader(originalLoader);
        }
    }

    private static void write(final Path path, final String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static final class RecordingClassLoader extends ClassLoader {
        private boolean askedToLoadTarget;

        private RecordingClassLoader(final ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if ("example.TargetThatMustNotLoad".equals(name)) {
                askedToLoadTarget = true;
            }
            return super.loadClass(name, resolve);
        }

        private boolean wasAskedToLoadTarget() {
            return askedToLoadTarget;
        }
    }

    private static final class PathBuilder {
        private Path missingPath() {
            return new java.io.File("missing-transformer-source-index-root").toPath();
        }
    }
}
