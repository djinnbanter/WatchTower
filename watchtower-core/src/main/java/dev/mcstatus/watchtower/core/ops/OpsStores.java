package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link OpsStore} for an ops-cache path. With nothing bound that is a {@link JsonOpsStore} on the
 * file. {@link #bind} swaps in another store for one path, so a test (or a later sprint) can replace the file.
 */
public final class OpsStores {

    private static final Logger LOG = Logger.getLogger(OpsStores.class.getName());

    private OpsStores() {
    }

    /**
     * The store for {@code opsCachePath}: the bound store if there is one, otherwise a new {@link JsonOpsStore}.
     * A null {@code opsCachePath} gives a {@link JsonOpsStore} that reads empty and writes nothing.
     */
    public static OpsStore at(Path opsCachePath, Path statePath) {
        if (opsCachePath == null) {
            return new JsonOpsStore(null, statePath);
        }
        OpsStore bound = StorageHandles.at(Kind.OPS, opsCachePath, OpsStore.class);
        if (bound == null) {
            return new JsonOpsStore(opsCachePath, statePath);
        }
        return statePath == null ? withoutCounter(bound) : bound;
    }

    /**
     * {@code bound} without the state-file counter: a SQLite store or a memory store that counts through state
     * gives its no-counter twin; any other store is returned as it is (each store answers for itself). A view that
     * already has no counter, or a store that never had one, comes back unchanged.
     */
    public static OpsStore withoutCounter(OpsStore bound) {
        return bound instanceof CounterSwitchable switchable ? switchable.withoutCounter() : bound;
    }

    /** The store for a server's standard ops-cache and state files. */
    public static OpsStore forServer(Path serverDir) {
        return at(WatchtowerFiles.opsCache(serverDir), WatchtowerFiles.state(serverDir));
    }

    /** The store for a server's standard ops-cache file, with the counter kept in {@code statePath}. */
    public static OpsStore forServer(Path serverDir, Path statePath) {
        return at(WatchtowerFiles.opsCache(serverDir), statePath);
    }

    /** A server's standard ops-cache file. The storage handle files its ops slot under this path. */
    public static Path serverFile(Path serverDir) {
        return WatchtowerFiles.opsCache(serverDir);
    }

    /**
     * A JSON ops store on a server's standard ops-cache and state files: what an unbound handle slot forwards to.
     * It ignores any binding.
     */
    public static OpsStore jsonForServer(Path serverDir) {
        return new JsonOpsStore(WatchtowerFiles.opsCache(serverDir), WatchtowerFiles.state(serverDir));
    }

    /** Makes {@link #at} return {@code store} for {@code opsCachePath}. Replaces an earlier binding. */
    public static void bind(Path opsCachePath, OpsStore store) {
        Objects.requireNonNull(opsCachePath, "opsCachePath");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.OPS, opsCachePath, store, LOG, "An ops");
    }

    /** {@link #bind} for a server's standard ops-cache path, the one {@link #forServer} looks up. */
    public static void bindServer(Path serverDir, OpsStore store) {
        bind(WatchtowerFiles.opsCache(serverDir), store);
    }

    public static void unbindServer(Path serverDir) {
        unbind(WatchtowerFiles.opsCache(serverDir));
    }

    /** Removes the binding for {@code opsCachePath}, if any. */
    public static void unbind(Path opsCachePath) {
        Objects.requireNonNull(opsCachePath, "opsCachePath");
        StorageHandles.unbind(Kind.OPS, opsCachePath);
    }
}
