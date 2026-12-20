package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link StateStore} for a state file path. With nothing bound that is a {@link JsonStateStore} on the
 * file. {@link #bind} swaps in another store for one path, so a test (or a later sprint) can replace the file.
 *
 * <p>This class keeps no map. The store lives in the {@link dev.mcstatus.watchtower.core.storage.StorageHandle} that
 * owns the path, or in the one standalone registry in {@link StorageHandles} for a path no handle owns. In a SQLite
 * world an empty slot throws, and the lookup builds no JSON store.
 */
public final class StateStores {

    private static final Logger LOG = Logger.getLogger(StateStores.class.getName());

    private StateStores() {
    }

    /** The store for {@code statePath}: the bound store if there is one, otherwise a new {@link JsonStateStore}. */
    public static StateStore at(Path statePath) {
        Objects.requireNonNull(statePath, "statePath");
        StateStore bound = StorageHandles.at(Kind.STATE, statePath, StateStore.class);
        return bound != null ? bound : new JsonStateStore(statePath);
    }

    /** Makes {@link #at} return {@code store} for {@code statePath}. Replaces an earlier binding. */
    public static void bind(Path statePath, StateStore store) {
        Objects.requireNonNull(statePath, "statePath");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.STATE, statePath, store, LOG, "A state");
    }

    /** Removes the binding for {@code statePath}, if any. */
    public static void unbind(Path statePath) {
        Objects.requireNonNull(statePath, "statePath");
        StorageHandles.unbind(Kind.STATE, statePath);
    }
}
