package settingdust.janet.classtransform.metadata;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class TransformerSourceMetadata {
    private final Path sourcePath;
    private final String transformerClassName;
    private final List<String> targetClassNames;
    private final List<SourceMetadataDiagnostic> diagnostics;

    public TransformerSourceMetadata(
        final Path sourcePath,
        final String transformerClassName,
        final List<String> targetClassNames,
        final List<SourceMetadataDiagnostic> diagnostics
    ) {
        this.sourcePath = sourcePath;
        this.transformerClassName = transformerClassName;
        this.targetClassNames = Collections.unmodifiableList(new ArrayList<>(targetClassNames));
        this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    public Path getSourcePath() {
        return sourcePath;
    }

    public String getTransformerClassName() {
        return transformerClassName;
    }

    public List<String> getTargetClassNames() {
        return targetClassNames;
    }

    public List<SourceMetadataDiagnostic> getDiagnostics() {
        return diagnostics;
    }
}
