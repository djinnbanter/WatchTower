package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryFiles;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Where a Support pack reads its record text from. The pack never opens the record files itself, so it works
 * the same on a server that keeps its records in files, in the database, or only in memory.
 *
 * @param live returns the chart history, or null when there is none or it cannot be read
 * @param recordsSource {@code "database"}, {@code "files"} or {@code "memory"}; written to the manifest
 */
public record SupportSources(
        OpsStore ops,
        RollupSource rollups,
        StateStore state,
        SnapshotStore snapshots,
        Supplier<LiveHistoryStore.FlushSnapshot> live,
        ReportStore reports,
        String recordsSource
) {

    /** How many days of rollup rows a pack asks the source for. */
    public static final int ROLLUP_RETENTION_DAYS = 90;

    /** True when there is an ops document with content, or any rollup row, to build a pack from. */
    public boolean hasData() throws IOException {
        return hasData(ops, rollups);
    }

    /** The one presence rule: an ops document with content, or any rollup row. Both engines use it. */
    public static boolean hasData(OpsStore ops, RollupSource rollups) throws IOException {
        return opsHasContent(ops.readDocument()) || !rollups.rollupsForHours(ROLLUP_RETENTION_DAYS * 24).isEmpty();
    }

    /** An ops document with only its schema version has nothing to compose from. */
    public static boolean opsHasContent(JsonObject doc) {
        if (doc == null) {
            return false;
        }
        for (String key : doc.keySet()) {
            if (!OpsCacheSchema.SCHEMA_VERSION_KEY.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The chart history. Null means there is none yet. A history that exists but cannot be read throws, so the
     * pack can say so.
     */
    public LiveHistoryStore.FlushSnapshot liveSnapshot() {
        return live == null ? null : live.get();
    }

    /**
     * The stores a server hands out today: a bound database store when there is one, otherwise the JSON files
     * under {@code watchtower/}.
     */
    static SupportSources forServer(Path serverDir, String recordsSource) {
        Path live = WatchtowerFiles.liveHistory(serverDir);
        return new SupportSources(
                StorageHandles.opsStoreForServer(serverDir),
                StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(serverDir)),
                StorageHandles.stateView(WatchtowerFiles.state(serverDir)),
                StorageHandles.snapshotStore(WatchtowerFiles.root(serverDir)),
                () -> fileHistory(live),
                StorageHandles.reportStore(WatchtowerFiles.reportDir(serverDir)),
                recordsSource);
    }

    /**
     * The chart history files: the main file plus the tail. Null when there is no history yet. When the main file
     * cannot be read, the tail's points alone are returned, since they are real data. When nothing can be read,
     * the original failure is thrown.
     */
    private static LiveHistoryStore.FlushSnapshot fileHistory(Path live) {
        try {
            return LiveHistoryFiles.readMergedSnapshot(live);
        } catch (IOException | RuntimeException e) {
            try {
                LiveHistoryStore.FlushSnapshot tail = LiveHistoryFiles.readTailSnapshot(live);
                if (tail != null) {
                    return tail;
                }
            } catch (IOException | RuntimeException ignored) {
                // The original failure is the one worth reporting.
            }
            throw new IllegalStateException("live history could not be read", e);
        }
    }
}
