package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;

public final class SequenceState {

    private SequenceState() {
    }

    public static int incrementOpsCacheSeq(Path statePath) throws IOException {
        int[] taken = new int[1];
        boolean[] ran = new boolean[1];
        StateManager.batch(statePath, e -> {
            ran[0] = true;
            JsonObject state = e.document();
            int seq = state.has("ops_cache_seq") ? state.get("ops_cache_seq").getAsInt() : 0;
            seq++;
            state.addProperty("ops_cache_seq", seq);
            taken[0] = seq;
        });
        if (!ran[0]) {
            // The batch returned without running: the store was stopped. Zero would read as a real counter value.
            throw new StorageStoppedException("The state store has stopped, so the cache counter was not raised.", null);
        }
        return taken[0];
    }

    public static String getLastScheduledSlot(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("last_scheduled_slot") ? state.get("last_scheduled_slot").getAsString() : null;
    }

    public static String getLastScheduledReportAt(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        return state.has("last_scheduled_report_at") ? state.get("last_scheduled_report_at").getAsString() : null;
    }

    public static void updateScheduleState(Path statePath, String slotKey, String reportAtIso) throws IOException {
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (slotKey != null && !slotKey.isBlank()) {
                state.addProperty("last_scheduled_slot", slotKey);
            }
            if (reportAtIso != null && !reportAtIso.isBlank()) {
                state.addProperty("last_scheduled_report_at", reportAtIso);
            }
        });
    }

    /** Slot the retry counter belongs to, or null. Missing or corrupt values read as no slot. */
    public static String getScheduledRetrySlot(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        try {
            com.google.gson.JsonElement e = state.get("scheduled_retry_slot");
            if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
                String v = e.getAsString();
                return v.isBlank() ? null : v;
            }
        } catch (RuntimeException ignored) {
            // a corrupt value reads as no slot
        }
        return null;
    }

    /** Retries already made for that slot. Zero when missing, corrupt or negative. */
    public static int getScheduledRetryCount(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        try {
            com.google.gson.JsonElement e = state.get("scheduled_retry_count");
            if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
                return Math.max(0, e.getAsInt());
            }
        } catch (RuntimeException ignored) {
            // a corrupt value reads as zero
        }
        return 0;
    }

    public static void setScheduledRetry(Path statePath, String slotKey, int count) throws IOException {
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (slotKey == null || slotKey.isBlank()) {
                state.remove("scheduled_retry_slot");
            } else {
                state.addProperty("scheduled_retry_slot", slotKey);
            }
            state.addProperty("scheduled_retry_count", Math.max(0, count));
        });
    }
}
