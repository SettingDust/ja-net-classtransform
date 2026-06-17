package settingdust.janet.classtransform;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.Callable;

final class KeyedOnce<K> {
    private final Set<K> completedKeys = Collections.synchronizedSet(new LinkedHashSet<K>());

    boolean run(final K key, final Callable<Void> action) {
        synchronized (completedKeys) {
            if (completedKeys.contains(key)) {
                return false;
            }
            try {
                action.call();
                completedKeys.add(key);
                return true;
            } catch (final RuntimeException e) {
                throw e;
            } catch (final Exception e) {
                throw new IllegalStateException("Keyed action failed for " + key, e);
            }
        }
    }

    void clear() {
        synchronized (completedKeys) {
            completedKeys.clear();
        }
    }
}
