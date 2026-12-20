package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link SnapshotStore} for a Watchtower directory. With nothing bound that is a
 * {@link JsonSnapshotStore} on the directory. {@link #bind} swaps in another store for one path, so a test (or a
 * later sprint) can replace the files.
 *
 * <p>This class keeps no map. The store lives in the {@link dev.mcstatus.watchtower.core.storage.StorageHandle} that
 * owns the path, or in the one standalone registry in {@link StorageHandles} for a path no handle owns. In a SQLite
 * world an empty slot throws, and the lookup builds no JSON store.
 */
public final class SnapshotStores {

    private static final Logger LOG = Logger.getLogger(SnapshotStores.class.getName());

    private SnapshotStores() {
    }

    /** The store for {@code watchtowerDir}: the bound store if there is one, otherwise a new {@link JsonSnapshotStore}. */
    public static SnapshotStore at(Path watchtowerDir) {
        Objects.requireNonNull(watchtowerDir, "watchtowerDir");
        SnapshotStore bound = StorageHandles.at(Kind.SNAPSHOTS, watchtowerDir, SnapshotStore.class);
        return bound != null ? bound : new JsonSnapshotStore(watchtowerDir);
    }

    /** Makes {@link #at} return {@code store} for {@code watchtowerDir}. Replaces an earlier binding. */
    public static void bind(Path watchtowerDir, SnapshotStore store) {
        Objects.requireNonNull(watchtowerDir, "watchtowerDir");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.SNAPSHOTS, watchtowerDir, store, LOG, "A snapshot");
    }

    /** Removes the binding for {@code watchtowerDir}, if any. */
    public static void unbind(Path watchtowerDir) {
        Objects.requireNonNull(watchtowerDir, "watchtowerDir");
        StorageHandles.unbind(Kind.SNAPSHOTS, watchtowerDir);
    }
}
