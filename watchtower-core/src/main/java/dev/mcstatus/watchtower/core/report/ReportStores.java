package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Hands out the {@link ReportStore} for a report directory. With nothing bound that is a {@link JsonReportStore} on the
 * directory. {@link #bind} swaps in another store for one path, so a test (or a later sprint) can replace the files.
 *
 * <p>This class keeps no map. The store lives in the {@link dev.mcstatus.watchtower.core.storage.StorageHandle} that
 * owns the path, or in the one standalone registry in {@link StorageHandles} for a path no handle owns. In a SQLite
 * world an empty slot throws, and the lookup builds no JSON store.
 */
public final class ReportStores {

    private static final Logger LOG = Logger.getLogger(ReportStores.class.getName());

    private ReportStores() {
    }

    /** The store for {@code reportDir}: the bound store if there is one, otherwise a new {@link JsonReportStore}. */
    public static ReportStore at(Path reportDir) {
        Objects.requireNonNull(reportDir, "reportDir");
        ReportStore bound = StorageHandles.at(Kind.REPORTS, reportDir, ReportStore.class);
        return bound != null ? bound : new JsonReportStore(reportDir);
    }

    /** Makes {@link #at} return {@code store} for {@code reportDir}. Replaces an earlier binding. */
    public static void bind(Path reportDir, ReportStore store) {
        Objects.requireNonNull(reportDir, "reportDir");
        Objects.requireNonNull(store, "store");
        StorageHandles.bind(Kind.REPORTS, reportDir, store, LOG, "A report");
    }

    /** Removes the binding for {@code reportDir}, if any. */
    public static void unbind(Path reportDir) {
        Objects.requireNonNull(reportDir, "reportDir");
        StorageHandles.unbind(Kind.REPORTS, reportDir);
    }
}
