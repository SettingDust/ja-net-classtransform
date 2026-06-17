package settingdust.janet.classtransform.metadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class TransformerSourceIndex {
    private final List<TransformerSourceMetadata> sources;
    private final List<SourceMetadataDiagnostic> diagnostics;

    public TransformerSourceIndex(final List<TransformerSourceMetadata> sources) {
        this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        final List<SourceMetadataDiagnostic> collectedDiagnostics = new ArrayList<>();
        for (final TransformerSourceMetadata source : sources) {
            collectedDiagnostics.addAll(source.getDiagnostics());
        }
        this.diagnostics = Collections.unmodifiableList(collectedDiagnostics);
    }

    public List<TransformerSourceMetadata> getSources() {
        return sources;
    }

    public List<SourceMetadataDiagnostic> getDiagnostics() {
        return diagnostics;
    }
}
