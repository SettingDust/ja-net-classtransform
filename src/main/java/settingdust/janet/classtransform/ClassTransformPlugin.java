package settingdust.janet.classtransform;

import com.janetfilter.core.Environment;
import com.janetfilter.core.models.FilterRule;
import com.janetfilter.core.plugin.MyTransformer;
import com.janetfilter.core.plugin.PluginConfig;
import com.janetfilter.core.plugin.PluginEntry;
import net.lenni0451.classtransform.additionalclassprovider.DelegatingClassProvider;
import net.lenni0451.classtransform.TransformerManager;
import net.lenni0451.classtransform.additionalclassprovider.InstrumentationClassProvider;
import net.lenni0451.classtransform.additionalclassprovider.PathClassProvider;
import net.lenni0451.classtransform.mixinstranslator.MixinsTranslator;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ClassTransformPlugin implements PluginEntry {
    private static final String TRANSFORMER_SOURCES_KEY = "transformerJavaSources";
    private static final String COMPILE_OUTPUT_DIR_KEY = "transformerCompileOutputDir";
    private static final String DEFAULT_TRANSFORMER_DIR_NAME = "transformers";
    private static final Pattern ENTRY_SEPARATOR = Pattern.compile("[,;\\r\\n]+");

    private TransformerManager transformerManager;

    @Override
    public String getName() {
        return "ja-netfilter-classtransform-plugin";
    }

    @Override
    public String getAuthor() {
        return "settingdust";
    }

    @Override
    public String getVersion() {
        return "0.1.0";
    }

    @Override
    public String getDescription() {
        return "Bootstraps ClassTransform from a ja-netfilter plugin.";
    }

    @Override
    public void init(final Environment environment, final PluginConfig config) {
        final Instrumentation instrumentation = environment.getInstrumentation();
        if (instrumentation == null) {
            throw new IllegalStateException("ja-netfilter Environment did not provide Instrumentation");
        }

        final Path transformerDir = prepareTransformerDirectory(config);
        if (!Files.isDirectory(transformerDir)) {
            this.transformerManager = new TransformerManager(new InstrumentationClassProvider(instrumentation));
        } else {
            this.transformerManager = new TransformerManager(new DelegatingClassProvider(
                new PathClassProvider(transformerDir),
                new InstrumentationClassProvider(instrumentation)
            ));
        }

        this.transformerManager.addTransformerPreprocessor(new MixinsTranslator());

        for (final String transformerClassName : discoverTransformerClassNames(transformerDir)) {
            this.transformerManager.addTransformer(transformerClassName);
        }

        this.transformerManager.hookInstrumentation(instrumentation);
    }

    @Override
    public List<MyTransformer> getTransformers() {
        // ClassTransform owns bytecode dispatch in this plugin. Returning ja-netfilter transformers here
        // would mix two ClassFileTransformer paths and make ordering harder to reason about.
        return Collections.emptyList();
    }

    static Path prepareTransformerDirectory(final PluginConfig config) {
        final List<Path> transformerSources = readTransformerSources(config);
        if (transformerSources.isEmpty()) {
            return resolveConfigDirectory(config).resolve(DEFAULT_TRANSFORMER_DIR_NAME).normalize();
        }
        return compileTransformerSources(config, transformerSources);
    }

    private static Path resolveConfigDirectory(final PluginConfig config) {
        if (config == null) {
            return Paths.get("");
        }

        final File configFile = config.getFile();
        if (configFile == null || configFile.getParentFile() == null) {
            return Paths.get("");
        }
        return configFile.getParentFile().toPath();
    }

    static List<String> discoverTransformerClassNames(final Path transformerDir) {
        if (!Files.isDirectory(transformerDir)) {
            return Collections.emptyList();
        }

        final List<String> classNames = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(transformerDir)) {
            paths
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".class"))
                .filter(path -> !path.getFileName().toString().contains("$"))
                .forEach(path -> classNames.add(toClassName(transformerDir, path)));
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to scan transformer classes in " + transformerDir, e);
        }

        Collections.sort(classNames);
        return classNames;
    }

    private static String toClassName(final Path root, final Path classFile) {
        String relative = root.relativize(classFile).toString();
        relative = relative.substring(0, relative.length() - ".class".length());
        return relative.replace(File.separatorChar, '.').replace('/', '.').replace('\\', '.');
    }

    private static List<Path> readTransformerSources(final PluginConfig config) {
        final List<Path> sources = new ArrayList<>();
        if (config == null) {
            return sources;
        }

        final Path baseDir = resolveConfigDirectory(config);

        for (final String entry : readConfigEntries(config, TRANSFORMER_SOURCES_KEY)) {
            for (final String sourcePath : ENTRY_SEPARATOR.split(entry)) {
                final String trimmed = sourcePath.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                final Path source = baseDir.resolve(trimmed).normalize();
                if (!trimmed.endsWith(".java")) {
                    throw new IllegalArgumentException("Configured transformer source must end with .java: " + source);
                }
                if (!Files.isRegularFile(source)) {
                    throw new IllegalArgumentException("Configured transformer Java source does not exist: " + source);
                }
                sources.add(source);
            }
        }

        return sources;
    }

    private static List<String> readConfigEntries(final PluginConfig config, final String key) {
        final List<String> values = new ArrayList<>();

        addRules(values, config.getBySection(key));

        final Map<String, List<FilterRule>> data = config.getData();
        if (data != null) {
            addRules(values, data.get(key));

            for (final List<FilterRule> rules : data.values()) {
                if (rules == null) {
                    continue;
                }
                for (final FilterRule rule : rules) {
                    if (rule == null || rule.getRule() == null) {
                        continue;
                    }
                    final String rawRule = rule.getRule().trim();
                    if (rawRule.startsWith(key + "=") || rawRule.startsWith(key + ":")) {
                        values.add(rawRule.substring(key.length() + 1).trim());
                    }
                }
            }
        }

        return values;
    }

    private static void addRules(final List<String> values, final List<FilterRule> rules) {
        if (rules == null) {
            return;
        }
        for (final FilterRule rule : rules) {
            if (rule != null && rule.getRule() != null) {
                values.add(rule.getRule());
            }
        }
    }

    private static Path compileTransformerSources(final PluginConfig config, final List<Path> sources) {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("Compiling configured transformerJavaSources requires a JDK; current runtime does not provide javax.tools.JavaCompiler");
        }

        final Path outputDir = resolveCompileOutputDir(config);
        try {
            recreateDirectory(outputDir);
            final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
                fileManager.setLocation(StandardLocation.CLASS_OUTPUT, Collections.singleton(outputDir.toFile()));
                final List<String> options = new ArrayList<>();
                final String classPath = buildCompilerClassPath(outputDir);
                if (!classPath.isEmpty()) {
                    options.add("-classpath");
                    options.add(classPath);
                }

                final Boolean success = compiler.getTask(
                    null,
                    fileManager,
                    diagnostics,
                    options,
                    null,
                    fileManager.getJavaFileObjectsFromFiles(toFiles(sources))
                ).call();
                if (!Boolean.TRUE.equals(success)) {
                    throw new IllegalStateException(
                        "Failed to compile configured transformer Java sources: " + sources + formatDiagnostics(diagnostics)
                    );
                }
            }
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to compile configured transformer Java sources into " + outputDir, e);
        }

        return outputDir;
    }

    private static String formatDiagnostics(final DiagnosticCollector<JavaFileObject> diagnostics) {
        final List<Diagnostic<? extends JavaFileObject>> collected = diagnostics.getDiagnostics();
        if (collected.isEmpty()) {
            return "";
        }

        final StringBuilder message = new StringBuilder(". Compiler diagnostics:");
        for (final Diagnostic<? extends JavaFileObject> diagnostic : collected) {
            message.append(System.lineSeparator()).append("- ");
            final JavaFileObject source = diagnostic.getSource();
            if (source != null) {
                message.append(source.getName());
                appendPosition(message, diagnostic);
                message.append(": ");
            }
            message.append(diagnostic.getKind()).append(": ");
            message.append(diagnostic.getMessage(null));
        }
        return message.toString();
    }

    private static void appendPosition(final StringBuilder message, final Diagnostic<? extends JavaFileObject> diagnostic) {
        if (diagnostic.getLineNumber() == Diagnostic.NOPOS) {
            return;
        }
        message.append(':').append(diagnostic.getLineNumber());
        if (diagnostic.getColumnNumber() != Diagnostic.NOPOS) {
            message.append(':').append(diagnostic.getColumnNumber());
        }
    }

    private static Path resolveCompileOutputDir(final PluginConfig config) {
        if (config != null) {
            final List<String> configured = readConfigEntries(config, COMPILE_OUTPUT_DIR_KEY);
            for (final String entry : configured) {
                final String trimmed = entry.trim();
                if (!trimmed.isEmpty()) {
                    final Path baseDir = resolveConfigDirectory(config);
                    return baseDir.resolve(trimmed).normalize();
                }
            }
        }
        return resolveConfigDirectory(config).resolve(DEFAULT_TRANSFORMER_DIR_NAME).normalize();
    }

    private static void recreateDirectory(final Path directory) throws IOException {
        if (Files.exists(directory)) {
            final List<Path> paths = new ArrayList<>();
            try (Stream<Path> directoryPaths = Files.walk(directory)) {
                directoryPaths.forEach(paths::add);
            }
            Collections.reverse(paths);
            for (final Path path : paths) {
                Files.delete(path);
            }
        }
        Files.createDirectories(directory);
    }

    private static List<File> toFiles(final List<Path> paths) {
        final List<File> files = new ArrayList<>(paths.size());
        for (final Path path : paths) {
            files.add(path.toFile());
        }
        return files;
    }

    private static String buildCompilerClassPath(final Path outputDir) {
        final Set<String> entries = new LinkedHashSet<>();
        entries.add(outputDir.toString());

        final String javaClassPath = System.getProperty("java.class.path");
        if (javaClassPath != null && !javaClassPath.trim().isEmpty()) {
            for (final String entry : javaClassPath.split(Pattern.quote(File.pathSeparator))) {
                if (!entry.trim().isEmpty()) {
                    entries.add(entry);
                }
            }
        }

        ClassLoader loader = ClassTransformPlugin.class.getClassLoader();
        while (loader != null) {
            if (loader instanceof URLClassLoader) {
                for (final URL url : ((URLClassLoader) loader).getURLs()) {
                    if ("file".equals(url.getProtocol())) {
                        entries.add(new File(url.getPath()).getAbsolutePath());
                    }
                }
            }
            loader = loader.getParent();
        }

        final StringBuilder classPath = new StringBuilder();
        for (final String entry : entries) {
            if (classPath.length() > 0) {
                classPath.append(File.pathSeparator);
            }
            classPath.append(entry);
        }
        return classPath.toString();
    }
}
