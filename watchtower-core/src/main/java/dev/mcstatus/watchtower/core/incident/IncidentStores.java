package dev.mcstatus.watchtower.core.incident;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link IncidentStore} for an incidents directory. With nothing bound that is a
 * {@link JsonIncidentStore} on the directory. {@link #bind} swaps in another store for one path.
 *
 * <p>This class keeps no map. The store lives in the {@link dev.mcstatus.watchtower.core.storage.StorageHandle} that
 * owns the path, or in the one standalone registry in {@link StorageHandles} for a path no handle owns. In a SQLite
 * world an empty slot throws, and the lookup builds no JSON store.
 */
public final class IncidentStores {

    private static final Logger LOG = Logger.getLogger(IncidentStores.class.getName());

    private IncidentStores() {
    }

    /** The store for {@code incidentsDir}: the bound store if there is one, otherwise a new {@link JsonIncidentStore}. */
    public static IncidentStore at(Path incidentsDir) {
        Objects.requireNonNull(incidentsDir, "incidentsDir");
        IncidentStore bound = StorageHandles.at(Kind.INCIDENTS, incidentsDir, IncidentStore.class);
        return bound != null ? bound : new JsonIncidentStore(incidentsDir);
    }

    /** Makes {@link #at} return {@code store} for {@code incidentsDir}. Replaces an earlier binding. */
    public static void bind(Path incidentsDir, IncidentStore store) {
        Objects.requireNonNull(incidentsDir, "incidentsDir");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.INCIDENTS, incidentsDir, store, LOG, "An incident");
    }

    /** Removes the binding for {@code incidentsDir}, if any. */
    public static void unbind(Path incidentsDir) {
        Objects.requireNonNull(incidentsDir, "incidentsDir");
        StorageHandles.unbind(Kind.INCIDENTS, incidentsDir);
    }
}
