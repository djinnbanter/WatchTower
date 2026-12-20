package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;

/** The one place that names the live metrics store classes for a handle, so {@link StorageHandle} names neither. */
final class MetricsStoreMaker {

    private MetricsStoreMaker() {
    }

    static MetricsStore forWorld(StorageHandle.Engine kind, SqliteEngine sqlite) {
        if (kind == StorageHandle.Engine.SQLITE && sqlite != null && sqlite.writer() != null) {
            return new SqliteMetricsStore(sqlite.writer());
        }
        if (kind == StorageHandle.Engine.MEMORY) {
            return new InMemoryMetricsStore();
        }
        return null;
    }
}
