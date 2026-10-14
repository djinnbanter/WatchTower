package dev.mcstatus.watchtower.core.live;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hands out the {@link RollupSource} for a rollups path. With nothing bound that is a
 * {@link FileRollupSource} on the file. {@link #bind} swaps in a running server's store for one path,
 * so readers get memory rows while the server runs.
 */
public final class MetricsStores {

    private static final Map<String, MetricsStore> BOUND = new ConcurrentHashMap<>();

    private MetricsStores() {
    }

    /**
     * The bound store for {@code rollupsPath} if there is one, otherwise a {@link FileRollupSource}.
     * A null path gives a file reader that reads empty.
     */
    public static RollupSource rollupsAt(Path rollupsPath) {
        if (rollupsPath == null) {
            return new FileRollupSource(null);
        }
        MetricsStore bound = BOUND.get(key(rollupsPath));
        return bound != null ? bound : new FileRollupSource(rollupsPath);
    }

    /** Makes {@link #rollupsAt} return {@code store} for {@code rollupsPath}. Replaces an earlier binding. */
    public static void bind(Path rollupsPath, MetricsStore store) {
        Objects.requireNonNull(rollupsPath, "rollupsPath");
        Objects.requireNonNull(store, "store");
        BOUND.put(key(rollupsPath), store);
    }

    /** Removes the binding for {@code rollupsPath}, if any. */
    public static void unbind(Path rollupsPath) {
        Objects.requireNonNull(rollupsPath, "rollupsPath");
        BOUND.remove(key(rollupsPath));
    }

    private static String key(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }
}
