package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OffsetStateTest {

    @TempDir
    Path temp;

    @Test
    void sparkTimestampIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        OffsetState.setLastSparkAutoCaptureAt(statePath, 1_700_000_000L);
        assertEquals(1_700_000_000L, StateManager.getLastSparkAutoCaptureAt(statePath));
    }

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private static com.google.gson.JsonObject offsetJson() {
        com.google.gson.JsonObject offset = new com.google.gson.JsonObject();
        offset.addProperty("pos", 42);
        return offset;
    }

    @Test
    void setLastLagIncidentAtKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> OffsetState.setLastLagIncidentAt(p, 11L));
        assertTrue(doc.has("other_process"));
        assertEquals(11L, doc.get("last_lag_incident_at").getAsLong());
    }

    @Test
    void setLastSparkAutoCaptureAtKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> OffsetState.setLastSparkAutoCaptureAt(p, 12L));
        assertTrue(doc.has("other_process"));
        assertEquals(12L, doc.get("last_spark_auto_capture_at").getAsLong());
    }

    @Test
    void setLagBreachStreakKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> OffsetState.setLagBreachStreak(p, 3));
        assertTrue(doc.has("other_process"));
        assertEquals(3, doc.get("lag_breach_streak").getAsInt());
    }

    @Test
    void setLagHealthyStreakKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> OffsetState.setLagHealthyStreak(p, 4));
        assertTrue(doc.has("other_process"));
        assertEquals(4, doc.get("lag_healthy_streak").getAsInt());
    }

    @Test
    void setLastTickLagEventAtKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> OffsetState.setLastTickLagEventAt(p, 13L));
        assertTrue(doc.has("other_process"));
        assertEquals(13L, doc.get("last_tick_lag_event_at").getAsLong());
    }

    @Test
    void updateOpsLogOffsetKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> OffsetState.updateOpsLogOffset(p, offsetJson()));
        assertTrue(doc.has("other_process"));
        assertEquals(42, doc.getAsJsonObject("ops_log_offset").get("pos").getAsInt());
    }

    @Test
    void updateExternalKillSessionKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> OffsetState.updateExternalKillSession(p, offsetJson()));
        assertTrue(doc.has("other_process"));
        assertEquals(42, doc.getAsJsonObject("external_kill_session").get("pos").getAsInt());
    }

    @Test
    void setActivityBackfillStateKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> OffsetState.setActivityBackfillState(p, offsetJson()));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.has("activity_backfill"));
    }

    @Test
    void clearActivityBackfillStateKeepsAnotherProcessWrite() throws Exception {
        var seed = new com.google.gson.JsonObject();
        seed.add("activity_backfill", offsetJson());
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), seed,
                p -> OffsetState.clearActivityBackfillState(p));
        assertTrue(doc.has("other_process"));
        assertTrue(!doc.has("activity_backfill"));
    }

    @Test
    void updatePlayerStatsIndexKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> OffsetState.updatePlayerStatsIndex(p,
                java.util.Map.of("uuid-1", new StateManager.PlayerStatsCursor(5L, 6L))));
        assertTrue(doc.has("other_process"));
        assertEquals(5L, doc.getAsJsonObject("player_stats_index").getAsJsonObject("uuid-1")
                .get("mtime").getAsLong());
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return OffsetState.getLastSparkAutoCaptureAt(statePath);"));
        assertTrue(src.contains("return OffsetState.getOpsLogOffset(statePath);"));
        assertTrue(src.contains("return getOpsLogOffset(statePath);"));
    }
}
