package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;

public final class SuppressionState {

    private SuppressionState() {
    }

    public static JsonArray getSuppressedIssues(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        if (!state.has("suppressed_issues") || !state.get("suppressed_issues").isJsonArray()) {
            return new JsonArray();
        }
        return state.getAsJsonArray("suppressed_issues").deepCopy();
    }

    public static void setSuppressedIssues(Path statePath, JsonArray suppressed) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            state.add("suppressed_issues", suppressed != null ? suppressed.deepCopy() : new JsonArray());
            StateFile.writeUnlocked(statePath, state);
        }
    }
}
