package settingdust.janet.classtransform.compile.isolated;

import java.util.List;
import java.util.Map;

public final class IsolatedEcjCompilerFacade {
    public IsolatedEcjCompilerFacade() {
    }

    public Map<String, Object> compile(
        final List<Map<String, Object>> sources,
        final Map<String, byte[]> generatedBytes,
        final List<ClassLoader> dependencyLoaders
    ) {
        throw new UnsupportedOperationException("Isolated ECJ facade internals are implemented in a later task");
    }
}
