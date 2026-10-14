package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hands out the {@link OpsStore} for an ops-cache path. With nothing bound that is a {@link JsonOpsStore} on the
 * file. {@link #bind} swaps in another store for one path, so a test (or a later sprint) can replace the file.
 */
public final class OpsStores {

    private static final Map<String, OpsStore> BOUND = new ConcurrentHashMap<>();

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
        OpsStore bound = BOUND.get(key(opsCachePath));
        return bound != null ? bound : new JsonOpsStore(opsCachePath, statePath);
    }

    /** The store for a server's standard ops-cache and state files. */
    public static OpsStore forServer(Path serverDir) {
        return at(WatchtowerFiles.opsCache(serverDir), WatchtowerFiles.state(serverDir));
    }

    /** The store for a server's standard ops-cache file, with the counter kept in {@code statePath}. */
    public static OpsStore forServer(Path serverDir, Path statePath) {
        return at(WatchtowerFiles.opsCache(serverDir), statePath);
    }

    /** Makes {@link #at} return {@code store} for {@code opsCachePath}. Replaces an earlier binding. */
    public static void bind(Path opsCachePath, OpsStore store) {
        Objects.requireNonNull(opsCachePath, "opsCachePath");
        Objects.requireNonNull(store, "store");
        BOUND.put(key(opsCachePath), store);
    }

    /** Removes the binding for {@code opsCachePath}, if any. */
    public static void unbind(Path opsCachePath) {
        Objects.requireNonNull(opsCachePath, "opsCachePath");
        BOUND.remove(key(opsCachePath));
    }

    private static String key(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }
}
