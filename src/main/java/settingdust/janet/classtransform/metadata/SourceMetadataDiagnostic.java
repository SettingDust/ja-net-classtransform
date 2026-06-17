package settingdust.janet.classtransform.metadata;

import java.nio.file.Path;

public final class SourceMetadataDiagnostic {
    private final Path sourcePath;
    private final String message;

    public SourceMetadataDiagnostic(final Path sourcePath, final String message) {
        this.sourcePath = sourcePath;
        this.message = message;
    }

    public Path getSourcePath() {
        return sourcePath;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return sourcePath + ": " + message;
    }
}
