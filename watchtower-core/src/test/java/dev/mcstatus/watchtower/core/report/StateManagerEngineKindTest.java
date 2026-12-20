package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5-0 (D30): {@link StateManager#batch} keeps the cross-process lock for a JSON state file. The decision comes
 * from the handle's engine kind, not from {@code instanceof}, so it holds when the caller has a handle view (a
 * Proxy) and not the raw store.
 */
class StateManagerEngineKindTest {

    @TempDir
    Path dir;

    private StorageHandle handle;

    @AfterEach
    void close() {
        if (handle != null) {
            handle.close();
        }
    }

    @Test
    void rawJsonStoreUsesTheFileLock() {
        Path state = dir.resolve(".watchtower-state.json");
        assertTrue(StateManager.usesFileLock(new JsonStateStore(state), state));
    }

    @Test
    void anInMemoryStoreDoesNot() {
        Path state = dir.resolve(".watchtower-state.json");
        assertFalse(StateManager.usesFileLock(new InMemoryStateStore(), state));
    }

    @Test
    void aViewOverTheJsonEngineUsesTheFileLock() {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        assertEquals(StorageHandle.Engine.JSON, handle.engine());
        // handle.state() is a Proxy: `instanceof JsonStateStore` is false for it, the engine kind is JSON.
        assertTrue(StateManager.usesFileLock(handle.state(), state),
                "a view over a JSON world still needs the cross-process lock");
    }

    @Test
    void aViewOverAnInstalledMemoryStoreDoesNot() {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        handle.install(Kind.STATE, new InMemoryStateStore());
        assertFalse(StateManager.usesFileLock(handle.state(), state),
                "a memory store installed in a JSON-marked handle is not a file");
    }

    @Test
    void aViewAfterRebindToMemoryDoesNot() {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        handle.install(Kind.STATE, new InMemoryStateStore());
        handle.rebindToMemory(new StorageHandle.RebindListener() {
        });
        assertEquals(StorageHandle.Engine.MEMORY, handle.engine());
        assertFalse(StateManager.usesFileLock(handle.state(), state));
    }

    @Test
    void aViewOverSqliteDoesNot() {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        handle.install(Kind.STATE, new InMemoryStateStore());
        handle.engine(StorageHandle.Engine.SQLITE);
        assertFalse(StateManager.usesFileLock(handle.state(), state));
    }

    /** Pins today's behaviour for a world that has a handle but nothing installed: the batch waits for the lock. */
    @Test
    void batchOnAJsonHandleWaitsForTheCrossProcessLock() throws Exception {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        CompletableFuture<Void> run;
        try (SafeFiles.Lock held = SafeFiles.lock(state, Duration.ofSeconds(1))) {
            run = CompletableFuture.runAsync(() -> {
                try {
                    StateManager.batch(state, e -> e.setLagBreachStreak(7));
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThrows(TimeoutException.class, () -> run.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(state), "nothing is written while another holder has the lock");
        }
        run.get(5, TimeUnit.SECONDS);
        assertEquals(7, StateManager.getLagBreachStreak(state));
    }

    /** R62: every converted writer runs through batch on a SQLite-style store, where there is no file lock. */
    @Test
    void everyConvertedWriterRunsOnSqlite() throws Exception {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        handle.install(Kind.STATE, new InMemoryStateStore());
        handle.engine(StorageHandle.Engine.SQLITE);

        OffsetState.setLastLagIncidentAt(state, 1L);
        OffsetState.setLastSparkAutoCaptureAt(state, 2L);
        OffsetState.setLagBreachStreak(state, 3);
        OffsetState.setLagHealthyStreak(state, 4);
        OffsetState.setLastTickLagEventAt(state, 5L);
        com.google.gson.JsonObject offset = new com.google.gson.JsonObject();
        offset.addProperty("pos", 1);
        OffsetState.updateOpsLogOffset(state, offset);
        OffsetState.updateExternalKillSession(state, offset);
        OffsetState.setActivityBackfillState(state, offset);
        OffsetState.updatePlayerStatsIndex(state, java.util.Map.of("u", new StateManager.PlayerStatsCursor(1L, 2L)));
        SequenceState.incrementOpsCacheSeq(state);
        SequenceState.updateScheduleState(state, "slot", "2026-10-11T12:00:00Z");
        SequenceState.setScheduledRetry(state, "slot", 1);
        PackSnapshotState.saveLastModsOpsSnapshot(state, new com.google.gson.JsonArray());
        PackSnapshotState.setPackChangeSnapshot(state, offset);
        ClientModIgnoreState.ignoreClientMod(state, "m", java.time.Instant.EPOCH, "dashboard", null);
        SuppressionState.setSuppressedIssues(state, new com.google.gson.JsonArray());
        dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.onBoot(
                state, dev.mcstatus.watchtower.core.config.WatchtowerConf.parse(""), true);
        com.google.gson.JsonObject job = new com.google.gson.JsonObject();
        job.addProperty("phase", "x");
        StateManager.setBackupTestRestore(state, job);
        dev.mcstatus.watchtower.core.analyze.PerformanceBaselineTracker.saveBaseline(state, offset);
        CrashReviewState.acknowledgeCrash(state, "c.txt", java.time.Instant.EPOCH, "dashboard", null, null);

        com.google.gson.JsonObject doc = handle.state().read();
        for (String key : new String[] {"last_lag_incident_at", "last_spark_auto_capture_at", "lag_breach_streak",
                "lag_healthy_streak", "last_tick_lag_event_at", "ops_log_offset", "external_kill_session",
                "activity_backfill", "player_stats_index", "ops_cache_seq", "last_scheduled_slot",
                "scheduled_retry_count", "last_mods_ops_snapshot", "pack_change_snapshot", "ignored_client_mods",
                "suppressed_issues", "outbound_defaults_notice", "backup_test_restore", "perf_baseline",
                "acknowledged_crashes"}) {
            assertTrue(doc.has(key), "missing " + key + " in " + doc.keySet());
        }
    }

    /** R62: a skipped batch writes nothing on the store without a file lock (the SQLite branch of runOnce). */
    @Test
    void skipWriteOnSqliteLeavesTheStoredValueAlone() throws Exception {
        handle = StorageHandles.of(dir);
        Path state = WatchtowerFiles.state(dir);
        handle.install(Kind.STATE, new InMemoryStateStore());
        handle.engine(StorageHandle.Engine.SQLITE);
        OffsetState.setLagBreachStreak(state, 3);
        StateManager.batch(state, e -> {
            e.setLagBreachStreak(9);
            e.skipWrite();
        });
        assertEquals(3, StateManager.getLagBreachStreak(state), "a skipped batch does not write");
        StateManager.batch(state, e -> e.setLagBreachStreak(9));
        assertEquals(9, StateManager.getLagBreachStreak(state), "the same edit without a skip does write");
    }
}
