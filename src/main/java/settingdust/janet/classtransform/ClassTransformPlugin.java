package settingdust.janet.classtransform;

import com.janetfilter.core.Environment;
import com.janetfilter.core.models.FilterRule;
import com.janetfilter.core.plugin.MyTransformer;
import com.janetfilter.core.plugin.PluginConfig;
import com.janetfilter.core.plugin.PluginEntry;

import java.io.File;
import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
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
    private static final String PLUGIN_ENTRY_CLASS = "settingdust.janet.classtransform.ClassTransformPlugin";
    private static final Pattern ENTRY_SEPARATOR = Pattern.compile("[,;\\r\\n]+");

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
        return "Bootstraps ClassTransform for ja-netfilter";
    }

    @Override
    public void init(final Environment environment, final PluginConfig config) {
        final Instrumentation instrumentation = environment.getInstrumentation();
        if (instrumentation == null) {
            throw new IllegalStateException("ja-netfilter Environment did not provide Instrumentation");
        }

        final Path sourceRoot = resolveTransformerSourceRoot(config);
        final Path compiledOutputDir = resolveCompileOutputDir(config);
        final List<Path> transformerSources = readTransformerSources(config);
        ensureCompileOutputDoesNotContainSources(compiledOutputDir, transformerSources);
        final SourceIndexManager sourceIndexManager = new SourceIndexManager(sourceRoot, transformerSources);
        final InstrumentationSourceRuntime runtime = new InstrumentationSourceRuntime(
                sourceRoot,
                compiledOutputDir,
                ClassTransformPlugin.class.getClassLoader(),
                sourceIndexManager,
                ecjRuntimeFallbackCandidates(environment),
                PLUGIN_ENTRY_CLASS
        );
        runtime.install(instrumentation);
    }

    @Override
    public List<MyTransformer> getTransformers() {
        // ClassTransform owns bytecode dispatch in this plugin. Returning ja-netfilter transformers here
        // would mix two ClassFileTransformer paths and make ordering harder to reason about.
        return Collections.emptyList();
    }

    static Path prepareTransformerDirectory(final PluginConfig config) {
        return resolveCompileOutputDir(config);
    }

    static Path resolveTransformerSourceRoot(final PluginConfig config) {
        return resolveConfigDirectory(config).resolve(DEFAULT_TRANSFORMER_DIR_NAME).normalize();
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
        return discoverTransformerClassNames(transformerDir, transformerDir.resolve(".compiled"));
    }

    static List<String> discoverTransformerClassNames(final Path transformerDir, final Path excludedRoot) {
        if (!Files.isDirectory(transformerDir)) {
            return Collections.emptyList();
        }

        final List<String> classNames = new ArrayList<>();
        final Path normalizedExcludedRoot = excludedRoot == null ? null : excludedRoot.toAbsolutePath().normalize();
        try (Stream<Path> paths = Files.walk(transformerDir)) {
            paths
                    .filter(Files::isRegularFile)
                    .filter(path -> !isUnder(path, normalizedExcludedRoot))
                    .filter(path -> path.getFileName().toString().endsWith(".class"))
                    .filter(path -> !path.getFileName().toString().contains("$"))
                    .forEach(path -> classNames.add(toClassName(transformerDir, path)));
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to scan transformer classes in " + transformerDir, e);
        }

        Collections.sort(classNames);
        return classNames;
    }

    private static boolean isUnder(final Path path, final Path possibleParent) {
        return possibleParent != null && path.toAbsolutePath().normalize().startsWith(possibleParent);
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

    private static List<Path> ecjRuntimeFallbackCandidates(final Environment environment) {
        final Set<Path> candidates = new LinkedHashSet<>();
        addPluginCodeSourceCandidate(candidates);
        addEnvironmentPluginDirectoryCandidates(candidates, environment);
        final List<Path> result = new ArrayList<>(candidates);
        Collections.sort(result);
        return result;
    }

    private static void addPluginCodeSourceCandidate(final Set<Path> candidates) {
        final CodeSource codeSource = ClassTransformPlugin.class.getProtectionDomain() == null
            ? null
            : ClassTransformPlugin.class.getProtectionDomain().getCodeSource();
        if (codeSource == null || codeSource.getLocation() == null) {
            return;
        }
        try {
            final URI uri = codeSource.getLocation().toURI();
            final Path path = Paths.get(uri).toAbsolutePath().normalize();
            if (Files.isRegularFile(path) && isJar(path) && isClassTransformJarName(path)) {
                candidates.add(path);
            }
        } catch (final Exception ignored) {
            // Best-effort only; the fallback still stays limited to explicit plugin candidates.
        }
    }

    private static void addEnvironmentPluginDirectoryCandidates(final Set<Path> candidates, final Environment environment) {
        if (environment == null) {
            return;
        }
        for (final Method method : environment.getClass().getMethods()) {
            if (method.getParameterTypes().length != 0 || !looksLikePluginPathName(method.getName())) {
                continue;
            }
            try {
                addPathCandidate(candidates, method.invoke(environment));
            } catch (final Exception ignored) {
                // Optional compatibility path for ja-netfilter versions exposing a plugin path accessor.
            }
        }
        Class<?> type = environment.getClass();
        while (type != null) {
            for (final Field field : type.getDeclaredFields()) {
                if (!looksLikePluginPathName(field.getName())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    addPathCandidate(candidates, field.get(environment));
                } catch (final Exception ignored) {
                    // Optional compatibility path for ja-netfilter versions storing a plugin path field.
                }
            }
            type = type.getSuperclass();
        }
    }

    private static boolean looksLikePluginPathName(final String name) {
        final String normalized = name.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("plugin") && (normalized.contains("dir") || normalized.contains("path") || normalized.contains("file"));
    }

    private static void addPathCandidate(final Set<Path> candidates, final Object value) {
        if (value instanceof Path) {
            addPathCandidate(candidates, (Path) value);
        } else if (value instanceof File) {
            addPathCandidate(candidates, ((File) value).toPath());
        }
    }

    private static void addPathCandidate(final Set<Path> candidates, final Path path) {
        if (path == null) {
            return;
        }
        final Path normalized = path.toAbsolutePath().normalize();
        if (Files.isDirectory(normalized) || (Files.isRegularFile(normalized) && isJar(normalized) && isClassTransformJarName(normalized))) {
            candidates.add(normalized);
        }
    }

    private static boolean isJar(final Path path) {
        return path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar");
    }

    private static boolean isClassTransformJarName(final Path path) {
        return path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).contains("classtransform");
    }

    private static void ensureCompileOutputDoesNotContainSources(final Path compiledOutputDir, final List<Path> transformerSources) {
        final Path normalizedOutputDir = compiledOutputDir.toAbsolutePath().normalize();
        for (final Path source : transformerSources) {
            if (source.toAbsolutePath().normalize().startsWith(normalizedOutputDir)) {
                throw new IllegalArgumentException("Configured transformer compile output directory must not contain transformer Java source: " + source);
            }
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
        return resolveConfigDirectory(config).resolve(DEFAULT_TRANSFORMER_DIR_NAME).resolve(".compiled").normalize();
    }
}
