package dev.mcstatus.watchtower.core.live;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Hands out the {@link RollupSource} for a rollups path. With nothing bound that is a
 * {@link FileRollupSource} on the file. {@link #bind} swaps in a running server's store for one path,
 * so readers get memory rows while the server runs.
 *
 * <p>This class keeps no map. The store lives in the handle that owns the path, or in the one standalone registry in
 * {@link StorageHandles}. Rollups bind late, so an empty slot keeps the file reader even in a SQLite world.
 */
public final class MetricsStores {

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
        RollupSource bound = StorageHandles.at(Kind.ROLLUPS, rollupsPath, RollupSource.class);
        return bound != null ? bound : new FileRollupSource(rollupsPath);
    }

    /** A file-backed rollup source for {@code rollupsPath}; the JSON default a storage handle falls back to. */
    public static RollupSource fileSource(Path rollupsPath) {
        return new FileRollupSource(rollupsPath);
    }

    /** Makes {@link #rollupsAt} return {@code store} for {@code rollupsPath}. Replaces an earlier binding. */
    public static void bind(Path rollupsPath, RollupSource store) {
        Objects.requireNonNull(rollupsPath, "rollupsPath");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.ROLLUPS, rollupsPath, store, null, "A rollup");
    }

    /** Removes the binding for {@code rollupsPath}, if any. */
    public static void unbind(Path rollupsPath) {
        Objects.requireNonNull(rollupsPath, "rollupsPath");
        StorageHandles.unbind(Kind.ROLLUPS, rollupsPath);
    }
}
