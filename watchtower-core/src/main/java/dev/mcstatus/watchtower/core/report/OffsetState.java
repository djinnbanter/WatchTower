package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class OffsetState {

    private OffsetState() {
    }

    public static long getLastLagIncidentAt(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("last_lag_incident_at") ? state.get("last_lag_incident_at").getAsLong() : 0L;
    }

    public static void setLastLagIncidentAt(Path statePath, long epochSec) throws IOException {
        StateManager.batch(statePath, e -> e.setLastLagIncidentAt(epochSec));
    }

    public static long getLastSparkAutoCaptureAt(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("last_spark_auto_capture_at") ? state.get("last_spark_auto_capture_at").getAsLong() : 0L;
    }

    public static void setLastSparkAutoCaptureAt(Path statePath, long epochSec) throws IOException {
        StateManager.batch(statePath, e -> e.setLastSparkAutoCaptureAt(epochSec));
    }

    public static int getLagBreachStreak(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("lag_breach_streak") ? state.get("lag_breach_streak").getAsInt() : 0;
    }

    public static void setLagBreachStreak(Path statePath, int streak) throws IOException {
        StateManager.batch(statePath, e -> e.setLagBreachStreak(streak));
    }

    public static int getLagHealthyStreak(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("lag_healthy_streak") ? state.get("lag_healthy_streak").getAsInt() : 0;
    }

    public static void setLagHealthyStreak(Path statePath, int streak) throws IOException {
        StateManager.batch(statePath, e -> e.setLagHealthyStreak(streak));
    }

    public static JsonObject getOpsLogOffset(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (state.has("ops_log_offset")) {
            return state.getAsJsonObject("ops_log_offset").deepCopy();
        }
        if (state.has("activity_log_offset")) {
            return state.getAsJsonObject("activity_log_offset").deepCopy();
        }
        return new JsonObject();
    }

    public static void updateOpsLogOffset(Path statePath, JsonObject offset) throws IOException {
        StateManager.batch(statePath, e -> e.updateOpsLogOffset(offset));
    }

    public static JsonObject getExternalKillSession(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (state.has("external_kill_session") && state.get("external_kill_session").isJsonObject()) {
            return state.getAsJsonObject("external_kill_session").deepCopy();
        }
        return new JsonObject();
    }

    /**
     * Merge {@code patch} into the existing {@code external_kill_session} block and write.
     * Null values in the patch remove the key; other values overwrite.
     */
    public static void updateExternalKillSession(Path statePath, JsonObject patch) throws IOException {
        if (patch == null) {
            return;
        }
        StateManager.batch(statePath, e -> e.updateExternalKillSession(patch));
    }

    public static JsonObject getActivityBackfillState(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (state.has("activity_backfill") && state.get("activity_backfill").isJsonObject()) {
            return state.getAsJsonObject("activity_backfill").deepCopy();
        }
        return null;
    }

    public static void setActivityBackfillState(Path statePath, JsonObject backfill) throws IOException {
        StateManager.batch(statePath, e -> e.document().add("activity_backfill", backfill.deepCopy()));
    }

    public static void clearActivityBackfillState(Path statePath) throws IOException {
        StateManager.batch(statePath, e -> e.document().remove("activity_backfill"));
    }

    /** Bumped when the playtime math changes; an index written under an older number is read as empty. */
    private static final int PLAYER_STATS_INDEX_VERSION = 2;

    public static Map<String, StateManager.PlayerStatsCursor> getPlayerStatsIndex(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        Map<String, StateManager.PlayerStatsCursor> out = new HashMap<>();
        if (!state.has("player_stats_index") || !state.get("player_stats_index").isJsonObject()) {
            return out;
        }
        if (!state.has("player_stats_index_version")
                || state.get("player_stats_index_version").getAsInt() != PLAYER_STATS_INDEX_VERSION) {
            return out;
        }
        JsonObject index = state.getAsJsonObject("player_stats_index");
        for (var entry : index.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject row = entry.getValue().getAsJsonObject();
            long mtime = row.has("mtime") ? row.get("mtime").getAsLong() : 0;
            long ticks = row.has("ticks") ? row.get("ticks").getAsLong() : 0;
            out.put(entry.getKey(), new StateManager.PlayerStatsCursor(mtime, ticks));
        }
        return out;
    }

    public static void updatePlayerStatsIndex(Path statePath, Map<String, StateManager.PlayerStatsCursor> index) throws IOException {
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject json = new JsonObject();
            for (var entry : index.entrySet()) {
                JsonObject row = new JsonObject();
                row.addProperty("mtime", entry.getValue().mtime());
                row.addProperty("ticks", entry.getValue().ticks());
                json.add(entry.getKey(), row);
            }
            state.add("player_stats_index", json);
            state.addProperty("player_stats_index_version", PLAYER_STATS_INDEX_VERSION);
        });
    }

    public static long getLastTickLagEventAt(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("last_tick_lag_event_at") ? state.get("last_tick_lag_event_at").getAsLong() : 0L;
    }

    public static void setLastTickLagEventAt(Path statePath, long epochSec) throws IOException {
        StateManager.batch(statePath, e -> e.setLastTickLagEventAt(epochSec));
    }
}
