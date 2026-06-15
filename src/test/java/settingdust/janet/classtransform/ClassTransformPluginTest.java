package settingdust.janet.classtransform;

import com.janetfilter.core.plugin.PluginConfig;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ClassTransformPluginTest {
    @Test
    void discoversTopLevelClassFilesFromTransformerDirectory() throws IOException {
        final Path transformerDir = Files.createTempDirectory("class-transform-plugin-test");
        Files.createDirectories(transformerDir.resolve("example/nested"));
        Files.write(transformerDir.resolve("example/First.class"), new byte[]{0});
        Files.write(transformerDir.resolve("example/First$Inner.class"), new byte[]{0});
        Files.write(transformerDir.resolve("example/nested/Second.class"), new byte[]{0});
        Files.write(transformerDir.resolve("ignored.txt"), new byte[]{0});

        assertEquals(
                Arrays.asList("example.First", "example.nested.Second"),
                ClassTransformPlugin.discoverTransformerClassNames(transformerDir)
        );
    }

    @Test
    void missingTransformerDirectoryDiscoversNoClasses() {
        assertEquals(
                Collections.emptyList(),
                ClassTransformPlugin.discoverTransformerClassNames(new File("missing-transformers-dir").toPath())
        );
    }

    @Test
    void defaultTransformerDirectoryIsRelativeToPluginConfigFile() throws IOException {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-config");
        final PluginConfig config = new PluginConfig(
                configDir.resolve("class-transform.conf").toFile(),
                new HashMap<>());

        assertEquals(
                configDir.resolve("transformers").normalize(),
                ClassTransformPlugin.prepareTransformerDirectory(config)
        );
    }

    @Test
    void scansClassesFromConfigTransformerDirectoryOnly() throws IOException {
        final Path configDir = Files.createTempDirectory("class-transform-plugin-config-scan");
        final Path transformerDir = configDir.resolve("transformers");
        Files.createDirectories(transformerDir.resolve("deployed/pkg"));
        copyCompiledFixtureClass(transformerDir.resolve("deployed/pkg/RuntimeTransformer.class"));

        final PluginConfig config = new PluginConfig(configDir.resolve("plugin.conf").toFile(), new HashMap<>());

        assertEquals(
                Collections.singletonList("deployed.pkg.RuntimeTransformer"),
                ClassTransformPlugin.discoverTransformerClassNames(ClassTransformPlugin.prepareTransformerDirectory(
                        config))
        );
    }

    private static void copyCompiledFixtureClass(final Path target) throws IOException {
        try (InputStream classBytes = ClassTransformPluginTest.class.getResourceAsStream(
                "ClassTransformPluginTest.class")) {
            if (classBytes == null) {
                throw new AssertionError("Compiled test fixture class is not available on the test classpath");
            }
            Files.copy(classBytes, target);
        }
    }
}
