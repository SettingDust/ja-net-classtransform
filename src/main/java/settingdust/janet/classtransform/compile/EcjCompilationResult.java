package settingdust.janet.classtransform.compile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EcjCompilationResult {
    private final Map<String, byte[]> classBytes;
    private final List<EcjDiagnostic> diagnostics;

    EcjCompilationResult(final Map<String, byte[]> classBytes, final List<EcjDiagnostic> diagnostics) {
        final Map<String, byte[]> copiedClasses = new LinkedHashMap<>();
        for (final Map.Entry<String, byte[]> entry : classBytes.entrySet()) {
            copiedClasses.put(entry.getKey(), entry.getValue().clone());
        }
        this.classBytes = Collections.unmodifiableMap(copiedClasses);
        this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    public boolean isSuccess() {
        for (final EcjDiagnostic diagnostic : diagnostics) {
            if (diagnostic.isError()) {
                return false;
            }
        }
        return true;
    }

    public Map<String, byte[]> getClassBytes() {
        final Map<String, byte[]> copy = new LinkedHashMap<>();
        for (final Map.Entry<String, byte[]> entry : classBytes.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return copy;
    }

    public List<EcjDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    public String formatDiagnostics() {
        if (diagnostics.isEmpty()) {
            return "";
        }

        final StringBuilder builder = new StringBuilder();
        for (final EcjDiagnostic diagnostic : diagnostics) {
            if (builder.length() > 0) {
                builder.append(System.lineSeparator());
            }
            builder.append(diagnostic.format());
        }
        return builder.toString();
    }
}
