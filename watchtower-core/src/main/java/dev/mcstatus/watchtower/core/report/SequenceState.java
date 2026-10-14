package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;

public final class SequenceState {

    private SequenceState() {
    }

    public static int incrementOpsCacheSeq(Path statePath) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            int seq = state.has("ops_cache_seq") ? state.get("ops_cache_seq").getAsInt() : 0;
            seq++;
            state.addProperty("ops_cache_seq", seq);
            StateFile.writeUnlocked(statePath, state);
            return seq;
        }
    }

    public static String getLastScheduledSlot(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        return state.has("last_scheduled_slot") ? state.get("last_scheduled_slot").getAsString() : null;
    }

    public static String getLastScheduledReportAt(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        return state.has("last_scheduled_report_at") ? state.get("last_scheduled_report_at").getAsString() : null;
    }

    public static void updateScheduleState(Path statePath, String slotKey, String reportAtIso) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (slotKey != null && !slotKey.isBlank()) {
                state.addProperty("last_scheduled_slot", slotKey);
            }
            if (reportAtIso != null && !reportAtIso.isBlank()) {
                state.addProperty("last_scheduled_report_at", reportAtIso);
            }
            StateFile.writeUnlocked(statePath, state);
        }
    }
}
