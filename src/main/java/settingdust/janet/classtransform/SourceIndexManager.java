package settingdust.janet.classtransform;

import settingdust.janet.classtransform.metadata.SourceMetadataDiagnostic;
import settingdust.janet.classtransform.metadata.TransformerSourceIndex;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadata;
import settingdust.janet.classtransform.metadata.TransformerSourceMetadataScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SourceIndexManager {
    private final Path sourceRoot;
    private final List<Path> explicitSources;
    private final TransformerSourceMetadataScanner scanner;
    private final Object refreshLock = new Object();
    private SourceIndexSnapshot snapshot = SourceIndexSnapshot.empty();

    SourceIndexManager(final Path sourceRoot) {
        this(sourceRoot, Collections.<Path>emptyList(), new TransformerSourceMetadataScanner());
    }

    SourceIndexManager(final Path sourceRoot, final List<Path> explicitSources) {
        this(sourceRoot, explicitSources, new TransformerSourceMetadataScanner());
    }

    SourceIndexManager(final Path sourceRoot, final TransformerSourceMetadataScanner scanner) {
        this(sourceRoot, Collections.<Path>emptyList(), scanner);
    }

    SourceIndexManager(final Path sourceRoot, final List<Path> explicitSources, final TransformerSourceMetadataScanner scanner) {
        this.sourceRoot = sourceRoot;
        this.explicitSources = Collections.unmodifiableList(new ArrayList<>(explicitSources));
        this.scanner = scanner;
    }

    SourceIndexSnapshot currentSnapshot() {
        synchronized (refreshLock) {
            return snapshot;
        }
    }

    SourceIndexRefreshResult replaceSnapshot() {
        synchronized (refreshLock) {
            final SourceIndexSnapshot previous = snapshot;
            final SourceIndexSnapshot next = scan(previous.getVersion() + 1L);
            if (previous.sameContent(next)) {
                return SourceIndexRefreshResult.unchanged(previous);
            }
            snapshot = next;
            return SourceIndexRefreshResult.changed(previous, next);
        }
    }

    SourceIndexRefreshResult refreshIfChanged() {
        return replaceSnapshot();
    }

    private SourceIndexSnapshot scan(final long version) {
        final TransformerSourceIndex index = explicitSources.isEmpty() ? scanner.scan(sourceRoot) : scanner.scanSources(explicitSources);
        final Map<Path, TransformerSourceMetadata> sourcesByPath = new LinkedHashMap<>();
        final Map<Path, String> sourceHashes = new LinkedHashMap<>();
        final Map<Path, String> metadataFingerprints = new LinkedHashMap<>();
        final Map<String, List<TransformerSourceMetadata>> sourcesByTarget = new LinkedHashMap<>();
        for (final TransformerSourceMetadata metadata : index.getSources()) {
            final Path sourcePath = normalize(metadata.getSourcePath());
            sourcesByPath.put(sourcePath, metadata);
            if (!Files.isRegularFile(sourcePath)) {
                continue;
            }
            final String sourceHash = hashSource(sourcePath);
            if (sourceHash == null) {
                continue;
            }
            sourceHashes.put(sourcePath, sourceHash);
            metadataFingerprints.put(sourcePath, fingerprint(metadata, sourceHash));
            for (final String targetClassName : metadata.getTargetClassNames()) {
                sourcesByTarget.computeIfAbsent(targetClassName, key -> new ArrayList<TransformerSourceMetadata>()).add(metadata);
            }
        }
        return new SourceIndexSnapshot(version, sourcesByPath, sourceHashes, metadataFingerprints, sourcesByTarget, index.getDiagnostics());
    }

    private static Path normalize(final Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static String fingerprint(final TransformerSourceMetadata metadata, final String sourceHash) {
        final List<String> targets = new ArrayList<>(metadata.getTargetClassNames());
        Collections.sort(targets);
        return String.valueOf(metadata.getTransformerClassName()) + '|' + targets + '|' + sourceHash + '|' + metadata.getDiagnostics().toString();
    }

    static String hashSource(final Path sourcePath) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    final byte[] hash = digest.digest(Files.readAllBytes(sourcePath));
                    final StringBuilder builder = new StringBuilder(hash.length * 2);
                    for (final byte value : hash) {
                        final int unsigned = value & 0xff;
                        if (unsigned < 16) {
                            builder.append('0');
                        }
                        builder.append(Integer.toHexString(unsigned));
                    }
                    return builder.toString();
                } catch (final IOException e) {
                    if (!Files.isRegularFile(sourcePath)) {
                        return null;
                    }
                    if (attempt == 2) {
                        throw new IllegalStateException("Failed to hash transformer source " + sourcePath, e);
                    }
                    try {
                        Thread.sleep(10L);
                    } catch (final InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while hashing transformer source " + sourcePath, interrupted);
                    }
                }
            }
            return null;
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("Missing SHA-256 digest implementation", e);
        }
    }
}

final class SourceIndexSnapshot {
    private final long version;
    final Map<Path, TransformerSourceMetadata> sourcesByPath;
    final Map<Path, String> metadataFingerprints;
    private final Map<Path, String> sourceHashes;
    private final Map<String, List<TransformerSourceMetadata>> sourcesByTargetClassName;
    final List<SourceMetadataDiagnostic> diagnostics;

    SourceIndexSnapshot(final long version, final Map<Path, TransformerSourceMetadata> sourcesByPath, final Map<Path, String> sourceHashes, final Map<Path, String> metadataFingerprints, final Map<String, List<TransformerSourceMetadata>> sourcesByTargetClassName, final List<SourceMetadataDiagnostic> diagnostics) {
        this.version = version;
        this.sourcesByPath = Collections.unmodifiableMap(new LinkedHashMap<>(sourcesByPath));
        this.sourceHashes = Collections.unmodifiableMap(new LinkedHashMap<>(sourceHashes));
        this.metadataFingerprints = Collections.unmodifiableMap(new LinkedHashMap<>(metadataFingerprints));
        final Map<String, List<TransformerSourceMetadata>> targets = new LinkedHashMap<>();
        for (final Map.Entry<String, List<TransformerSourceMetadata>> entry : sourcesByTargetClassName.entrySet()) {
            targets.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<>(entry.getValue())));
        }
        this.sourcesByTargetClassName = Collections.unmodifiableMap(targets);
        this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    static SourceIndexSnapshot empty() {
        return new SourceIndexSnapshot(0L, Collections.<Path, TransformerSourceMetadata>emptyMap(), Collections.<Path, String>emptyMap(), Collections.<Path, String>emptyMap(), Collections.<String, List<TransformerSourceMetadata>>emptyMap(), Collections.<SourceMetadataDiagnostic>emptyList());
    }

    long getVersion() { return version; }

    List<TransformerSourceMetadata> findByTarget(final String targetClassName) {
        final List<TransformerSourceMetadata> sources = sourcesByTargetClassName.get(targetClassName);
        return sources == null ? Collections.<TransformerSourceMetadata>emptyList() : sources;
    }

    List<TransformerSourceMetadata> getSources() {
        return Collections.unmodifiableList(new ArrayList<>(sourcesByPath.values()));
    }

    String getMetadataFingerprint(final Path sourcePath) {
        return metadataFingerprints.get(sourcePath.toAbsolutePath().normalize());
    }

    String getSourceHash(final Path sourcePath) {
        return sourceHashes.get(sourcePath.toAbsolutePath().normalize());
    }

    Set<String> getTargetsForSources(final Set<Path> sourcePaths) {
        final Set<String> targets = new LinkedHashSet<>();
        for (final Path sourcePath : sourcePaths) {
            final TransformerSourceMetadata metadata = sourcesByPath.get(sourcePath.toAbsolutePath().normalize());
            if (metadata != null) {
                targets.addAll(metadata.getTargetClassNames());
            }
        }
        return targets;
    }

    Set<String> allTargets() { return new LinkedHashSet<>(sourcesByTargetClassName.keySet()); }

    boolean sameContent(final SourceIndexSnapshot other) {
        return sourceHashes.equals(other.sourceHashes) && metadataFingerprints.equals(other.metadataFingerprints) && diagnostics.toString().equals(other.diagnostics.toString());
    }
}

final class SourceIndexRefreshResult {
    private final SourceIndexSnapshot snapshot;
    private final boolean changed;
    private final long previousVersion;
    private final long newVersion;
    private final Set<Path> affectedSources;
    private final Set<Path> addedSources;
    private final Set<Path> removedSources;
    private final Set<Path> changedSources;
    private final Set<String> affectedOldTargets;
    private final Set<String> affectedNewTargets;
    private final Set<String> affectedTargets;
    private final boolean diagnosticsChanged;

    private SourceIndexRefreshResult(final SourceIndexSnapshot snapshot, final boolean changed, final long previousVersion, final long newVersion, final Set<Path> affectedSources, final Set<Path> addedSources, final Set<Path> removedSources, final Set<Path> changedSources, final Set<String> affectedOldTargets, final Set<String> affectedNewTargets, final Set<String> affectedTargets, final boolean diagnosticsChanged) {
        this.snapshot = snapshot;
        this.changed = changed;
        this.previousVersion = previousVersion;
        this.newVersion = newVersion;
        this.affectedSources = immutableSet(affectedSources);
        this.addedSources = immutableSet(addedSources);
        this.removedSources = immutableSet(removedSources);
        this.changedSources = immutableSet(changedSources);
        this.affectedOldTargets = immutableSet(affectedOldTargets);
        this.affectedNewTargets = immutableSet(affectedNewTargets);
        this.affectedTargets = Collections.unmodifiableSet(new LinkedHashSet<>(affectedTargets));
        this.diagnosticsChanged = diagnosticsChanged;
    }

    static SourceIndexRefreshResult unchanged(final SourceIndexSnapshot snapshot) {
        return new SourceIndexRefreshResult(snapshot, false, snapshot.getVersion(), snapshot.getVersion(), Collections.<Path>emptySet(), Collections.<Path>emptySet(), Collections.<Path>emptySet(), Collections.<Path>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(), false);
    }

    static SourceIndexRefreshResult changed(final SourceIndexSnapshot previous, final SourceIndexSnapshot next) {
        final Set<Path> previousSources = previous.sourcesByPath.keySet();
        final Set<Path> nextSources = next.sourcesByPath.keySet();
        final Set<Path> addedSources = difference(nextSources, previousSources);
        final Set<Path> removedSources = difference(previousSources, nextSources);
        final Set<Path> changedSources = new LinkedHashSet<>();
        final Set<Path> affected = new LinkedHashSet<>();
        affected.addAll(addedSources);
        affected.addAll(removedSources);
        for (final Path sourcePath : nextSources) {
            if (previousSources.contains(sourcePath) && !String.valueOf(previous.metadataFingerprints.get(sourcePath)).equals(String.valueOf(next.metadataFingerprints.get(sourcePath)))) {
                changedSources.add(sourcePath);
            }
        }
        affected.addAll(changedSources);
        final Set<String> oldTargets = previous.getTargetsForSources(affected);
        final Set<String> newTargets = next.getTargetsForSources(affected);
        final Set<String> targets = new LinkedHashSet<>();
        targets.addAll(oldTargets);
        targets.addAll(newTargets);
        if (previous.getVersion() == 0L && targets.isEmpty()) {
            targets.addAll(next.allTargets());
        }
        return new SourceIndexRefreshResult(next, true, previous.getVersion(), next.getVersion(), affected, addedSources, removedSources, changedSources, oldTargets, newTargets, targets, !previous.diagnostics.toString().equals(next.diagnostics.toString()));
    }

    SourceIndexSnapshot getSnapshot() { return snapshot; }
    boolean isChanged() { return changed; }
    long getPreviousVersion() { return previousVersion; }
    long getNewVersion() { return newVersion; }
    Set<Path> getAffectedSources() { return affectedSources; }
    Set<Path> getAddedSources() { return addedSources; }
    Set<Path> getRemovedSources() { return removedSources; }
    Set<Path> getChangedSources() { return changedSources; }
    Set<String> getAffectedOldTargets() { return affectedOldTargets; }
    Set<String> getAffectedNewTargets() { return affectedNewTargets; }
    Set<String> getAffectedTargets() { return affectedTargets; }
    boolean isDiagnosticsChanged() { return diagnosticsChanged; }

    private static <T> Set<T> difference(final Set<T> left, final Set<T> right) {
        final Set<T> result = new LinkedHashSet<>(left);
        result.removeAll(right);
        return result;
    }

    private static <T> Set<T> immutableSet(final Set<T> values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }
}
