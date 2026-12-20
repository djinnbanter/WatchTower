package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

/**
 * A metrics store that can answer a window before a time from memory alone. The dying process uses it: it
 * touches no database, no pool and no writer lock.
 */
public interface MemoryWindowSource {

    /** Same shape as {@link MetricsStore#liveWindowBefore}, from this run's in-memory points only. */
    JsonObject memoryWindowBefore(long endEpochSec, int minutes);
}
