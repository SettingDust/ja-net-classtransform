package settingdust.janet.classtransform.metadata;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class TransformerSourceMetadataScanner {
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_$][A-Za-z0-9_$.]*)\\s*;");
    private static final Pattern TYPE_PATTERN = Pattern.compile(
        "(?m)^\\s*(?:@[\\s\\S]*?\\s+)*(?:public\\s+)?(?:(?:abstract|final|strictfp)\\s+)*(?:class|interface|enum)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\b"
    );
    private static final Pattern STRING_LITERAL_PATTERN = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern CTRANSFORMER_PATTERN = Pattern.compile(
        "@(?:[A-Za-z_$][A-Za-z0-9_$.]*\\.)?CTransformer\\s*(?:\\(([^)]*)\\))?",
        Pattern.DOTALL
    );
    private static final Pattern MIXIN_PATTERN = Pattern.compile(
        "@(?:[A-Za-z_$][A-Za-z0-9_$.]*\\.)?Mixin\\s*(?:\\(([^)]*)\\))?",
        Pattern.DOTALL
    );

    public TransformerSourceIndex scan(final Path sourceRoot) {
        if (!Files.isDirectory(sourceRoot)) {
            return new TransformerSourceIndex(Collections.<TransformerSourceMetadata>emptyList());
        }

        final List<Path> sources = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            paths
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".java"))
                .forEach(sources::add);
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to scan transformer Java sources in " + sourceRoot, e);
        }
        return scanSources(sources);
    }

    public TransformerSourceIndex scanSources(final List<Path> sourcePaths) {
        final List<Path> sortedSources = new ArrayList<>(sourcePaths);
        Collections.sort(sortedSources);

        final List<TransformerSourceMetadata> metadata = new ArrayList<>();
        for (final Path sourcePath : sortedSources) {
            final TransformerSourceMetadata sourceMetadata = scanSource(sourcePath);
            if (sourceMetadata != null) {
                metadata.add(sourceMetadata);
            }
        }
        return new TransformerSourceIndex(metadata);
    }

    private TransformerSourceMetadata scanSource(final Path sourcePath) {
        final String source = readSource(sourcePath);
        if (source == null) {
            return null;
        }

        final List<SourceMetadataDiagnostic> diagnostics = new ArrayList<>();
        final List<String> targetClassNames = extractTargetClassNames(sourcePath, source, diagnostics);
        if (targetClassNames.isEmpty()) {
            diagnostics.add(new SourceMetadataDiagnostic(
                sourcePath,
                "No supported string target metadata found; add @CTransformer(name = \"example.Target\") or supported string @Mixin metadata"
            ));
        }

        return new TransformerSourceMetadata(
            sourcePath,
            inferTransformerClassName(source),
            targetClassNames,
            diagnostics
        );
    }

    private static String readSource(final Path sourcePath) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return new String(Files.readAllBytes(sourcePath), StandardCharsets.UTF_8);
            } catch (final IOException e) {
                if (!Files.isRegularFile(sourcePath)) {
                    return null;
                }
                if (attempt == 2) {
                    throw new IllegalStateException("Failed to read transformer Java source " + sourcePath, e);
                }
                try {
                    Thread.sleep(10L);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while reading transformer Java source " + sourcePath, interrupted);
                }
            }
        }
        return null;
    }

    private static List<String> extractTargetClassNames(
        final Path sourcePath,
        final String source,
        final List<SourceMetadataDiagnostic> diagnostics
    ) {
        final Set<String> targets = new LinkedHashSet<>();
        extractStringTargets(sourcePath, source, CTRANSFORMER_PATTERN, "@CTransformer", diagnostics, targets);
        extractStringTargets(sourcePath, source, MIXIN_PATTERN, "@Mixin", diagnostics, targets);
        final List<String> sortedTargets = new ArrayList<>(targets);
        Collections.sort(sortedTargets);
        return sortedTargets;
    }

    private static void extractStringTargets(
        final Path sourcePath,
        final String source,
        final Pattern annotationPattern,
        final String annotationName,
        final List<SourceMetadataDiagnostic> diagnostics,
        final Set<String> targets
    ) {
        final Matcher annotationMatcher = annotationPattern.matcher(source);
        while (annotationMatcher.find()) {
            final String body = annotationMatcher.group(1);
            if (body == null || body.trim().isEmpty()) {
                diagnostics.add(new SourceMetadataDiagnostic(sourcePath, annotationName + " does not declare string target metadata"));
                continue;
            }

            final Matcher stringMatcher = STRING_LITERAL_PATTERN.matcher(body);
            boolean foundStringTarget = false;
            while (stringMatcher.find()) {
                final String target = unescapeJavaString(stringMatcher.group(1)).trim();
                if (!target.isEmpty()) {
                    targets.add(target);
                    foundStringTarget = true;
                }
            }

            if (!foundStringTarget && body.contains(".class")) {
                diagnostics.add(new SourceMetadataDiagnostic(
                    sourcePath,
                    annotationName + " uses class-literal target metadata, which is unsupported before target ClassLoader resolution"
                ));
            } else if (!foundStringTarget) {
                diagnostics.add(new SourceMetadataDiagnostic(sourcePath, annotationName + " target metadata is unsupported"));
            }
        }
    }

    private static String inferTransformerClassName(final String source) {
        final Matcher typeMatcher = TYPE_PATTERN.matcher(source);
        if (!typeMatcher.find()) {
            return null;
        }

        final String simpleName = typeMatcher.group(1);
        final Matcher packageMatcher = PACKAGE_PATTERN.matcher(source);
        if (packageMatcher.find()) {
            return packageMatcher.group(1) + "." + simpleName;
        }
        return simpleName;
    }

    private static String unescapeJavaString(final String value) {
        final StringBuilder result = new StringBuilder(value.length());
        boolean escaping = false;
        for (int i = 0; i < value.length(); i++) {
            final char character = value.charAt(i);
            if (!escaping) {
                if (character == '\\') {
                    escaping = true;
                } else {
                    result.append(character);
                }
                continue;
            }

            switch (character) {
                case 'n':
                    result.append('\n');
                    break;
                case 'r':
                    result.append('\r');
                    break;
                case 't':
                    result.append('\t');
                    break;
                case 'b':
                    result.append('\b');
                    break;
                case 'f':
                    result.append('\f');
                    break;
                default:
                    result.append(character);
                    break;
            }
            escaping = false;
        }
        if (escaping) {
            result.append('\\');
        }
        return result.toString();
    }
}
