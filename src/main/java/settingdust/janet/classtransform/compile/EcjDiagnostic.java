package settingdust.janet.classtransform.compile;

public final class EcjDiagnostic {
    private final String sourcePath;
    private final int line;
    private final String message;
    private final boolean error;

    EcjDiagnostic(final String sourcePath, final int line, final String message, final boolean error) {
        this.sourcePath = sourcePath;
        this.line = line;
        this.message = message;
        this.error = error;
    }

    public String getSourcePath() {
        return sourcePath;
    }

    public int getLine() {
        return line;
    }

    public String getMessage() {
        return message;
    }

    public boolean isError() {
        return error;
    }

    public String format() {
        final StringBuilder builder = new StringBuilder();
        builder.append(error ? "error" : "warning");
        if (sourcePath != null && !sourcePath.isEmpty()) {
            builder.append(" in ").append(sourcePath);
        }
        if (line > 0) {
            builder.append(':').append(line);
        }
        builder.append(": ").append(message);
        return builder.toString();
    }
}
