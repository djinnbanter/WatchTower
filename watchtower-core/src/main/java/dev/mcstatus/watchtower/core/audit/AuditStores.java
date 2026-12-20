package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link AuditStore} for an audit log path. With nothing bound that is a {@link JsonAuditStore} on the
 * file. {@link #bind} swaps in another store for one path, so a test (or a later sprint) can replace the file.
 *
 * <p>This class keeps no map. The store lives in the {@link dev.mcstatus.watchtower.core.storage.StorageHandle} that
 * owns the path, or in the one standalone registry in {@link StorageHandles} for a path no handle owns. In a SQLite
 * world an empty slot throws, and the lookup builds no JSON store.
 */
public final class AuditStores {

    private static final Logger LOG = Logger.getLogger(AuditStores.class.getName());

    private AuditStores() {
    }

    /** The store for {@code auditPath}: the bound store if there is one, otherwise a new {@link JsonAuditStore}. */
    public static AuditStore at(Path auditPath) {
        Objects.requireNonNull(auditPath, "auditPath");
        AuditStore bound = StorageHandles.at(Kind.AUDIT, auditPath, AuditStore.class);
        return bound != null ? bound : new JsonAuditStore(auditPath);
    }

    /** Makes {@link #at} return {@code store} for {@code auditPath}. Replaces an earlier binding. */
    public static void bind(Path auditPath, AuditStore store) {
        Objects.requireNonNull(auditPath, "auditPath");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.AUDIT, auditPath, store, LOG, "An audit");
    }

    /** Removes the binding for {@code auditPath}, if any. */
    public static void unbind(Path auditPath) {
        Objects.requireNonNull(auditPath, "auditPath");
        StorageHandles.unbind(Kind.AUDIT, auditPath);
    }
}
