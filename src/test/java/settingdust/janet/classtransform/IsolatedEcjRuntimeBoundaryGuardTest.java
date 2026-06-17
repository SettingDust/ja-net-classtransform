package settingdust.janet.classtransform;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;

final class IsolatedEcjRuntimeBoundaryGuardTest {
    @Test
    void instrumentationRuntimeSourceDoesNotDirectlyReferenceEcjTypes() throws IOException {
        final String source = new String(
            Files.readAllBytes(Paths.get("src/main/java/settingdust/janet/classtransform/InstrumentationSourceRuntime.java")),
            StandardCharsets.UTF_8
        );

        assertFalse(source.contains("org.eclipse.jdt"));
    }

    @Test
    void instrumentationRuntimeConstantPoolDoesNotDirectlyReferenceEcjTypes() throws IOException {
        final String resourceName = "/" + InstrumentationSourceRuntime.class.getName().replace('.', '/') + ".class";
        final byte[] bytes;
        try (InputStream input = InstrumentationSourceRuntime.class.getResourceAsStream(resourceName)) {
            bytes = input == null ? new byte[0] : readAllBytes(input);
        }

        assertFalse(new String(bytes, StandardCharsets.ISO_8859_1).contains("org/eclipse/jdt"));
        assertFalse(new String(bytes, StandardCharsets.ISO_8859_1).contains("org.eclipse.jdt"));
    }

    @Test
    void mainRuntimeClassFilesDoNotReferenceEcjConstantPoolNames() throws IOException {
        final Path classesRoot = Paths.get("build", "classes", "java", "main");
        final List<String> forbidden = Arrays.asList("org/eclipse/jdt", "org.eclipse.jdt");

        try (Stream<Path> paths = Files.walk(classesRoot)) {
            paths.filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".class"))
                .filter(path -> !classesRoot.relativize(path).toString().replace('\\', '/').startsWith("settingdust/janet/classtransform/compile/isolated/"))
                .forEach(path -> {
                    final String text;
                    try {
                        text = new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1);
                    } catch (final IOException e) {
                        throw new AssertionError("Failed to read class file " + path, e);
                    }
                    for (final String needle : forbidden) {
                        assertFalse(text.contains(needle), path + " contains forbidden ECJ reference " + needle);
                    }
                });
        }
    }

    private static byte[] readAllBytes(final InputStream input) throws IOException {
        final java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        final byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
