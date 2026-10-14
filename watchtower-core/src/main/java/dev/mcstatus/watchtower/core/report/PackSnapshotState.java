package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;

public final class PackSnapshotState {

    private PackSnapshotState() {
    }

    /** Persist the last ops-poll mods jar snapshot for change detection. */
    public static void saveLastModsOpsSnapshot(Path statePath, JsonArray snapshot) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (snapshot == null) {
                state.remove("last_mods_ops_snapshot");
            } else {
                state.add("last_mods_ops_snapshot", snapshot.deepCopy());
            }
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static JsonObject getPackChangeSnapshot(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        if (state.has("pack_change_snapshot") && state.get("pack_change_snapshot").isJsonObject()) {
            return state.getAsJsonObject("pack_change_snapshot").deepCopy();
        }
        return null;
    }

    public static void setPackChangeSnapshot(Path statePath, JsonObject snapshot) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (snapshot == null) {
                state.remove("pack_change_snapshot");
            } else {
                state.add("pack_change_snapshot", snapshot.deepCopy());
            }
            StateFile.writeUnlocked(statePath, state);
        }
    }
}
