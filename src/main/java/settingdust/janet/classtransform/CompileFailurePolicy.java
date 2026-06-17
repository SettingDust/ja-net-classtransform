package settingdust.janet.classtransform;

import settingdust.janet.classtransform.compile.EcjCompilationResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

final class CompileFailurePolicy {
    private CompileFailurePolicy() {
    }

    static CompileFailureDecision skipAndContinue(
        final RuntimePolicyKeys.CompileCacheKey compileCacheKey,
        final Path sourcePath,
        final ClassLoader targetLoader,
        final EcjCompilationResult compilationResult
    ) {
        final String diagnostics = compilationResult == null ? "" : compilationResult.formatDiagnostics();
        final List<String> messages = new ArrayList<>();
        messages.add("ClassTransform ECJ compile failed; skipping transformer and continuing");
        messages.add("source=" + sourcePath);
        messages.add("loader=" + RuntimePolicyKeys.loaderIdentity(targetLoader));
        messages.add("compileKey=" + compileCacheKey);
        if (!diagnostics.isEmpty()) {
            messages.add("diagnostics=" + diagnostics);
        }
        return new CompileFailureDecision(CompileFailureAction.SKIP_AND_CONTINUE, messages);
    }

    enum CompileFailureAction {
        SKIP_AND_CONTINUE
    }

    static final class CompileFailureDecision {
        private final CompileFailureAction action;
        private final List<String> diagnosticMessages;

        private CompileFailureDecision(final CompileFailureAction action, final List<String> diagnosticMessages) {
            this.action = Objects.requireNonNull(action, "action");
            this.diagnosticMessages = Collections.unmodifiableList(new ArrayList<>(diagnosticMessages));
        }

        CompileFailureAction getAction() {
            return action;
        }

        List<String> getDiagnosticMessages() {
            return diagnosticMessages;
        }

        boolean shouldContinue() {
            return action == CompileFailureAction.SKIP_AND_CONTINUE;
        }
    }
}
