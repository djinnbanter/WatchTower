package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class ClientModIgnoreState {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private ClientModIgnoreState() {
    }

    public static void ignoreClientMod(
            Path statePath,
            String modId,
            Instant when,
            String by,
            String note) throws IOException {
        if (modId == null || modId.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject ignores = state.has("ignored_client_mods")
                    ? state.getAsJsonObject("ignored_client_mods")
                    : new JsonObject();
            ignores.add(modId, buildIgnoreRecord(when, by, note));
            state.add("ignored_client_mods", ignores);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static void unignoreClientMod(Path statePath, String modId) throws IOException {
        if (modId == null || modId.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (!state.has("ignored_client_mods")) {
                return;
            }
            JsonObject ignores = state.getAsJsonObject("ignored_client_mods");
            ignores.remove(modId);
            state.add("ignored_client_mods", ignores);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static JsonObject getIgnoredClientMods(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        if (!state.has("ignored_client_mods")) {
            return new JsonObject();
        }
        return state.getAsJsonObject("ignored_client_mods").deepCopy();
    }

    private static JsonObject buildIgnoreRecord(Instant when, String by, String note) {
        JsonObject record = new JsonObject();
        record.addProperty("ignoredAt", when.atZone(ZoneId.systemDefault()).format(ISO));
        record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
        if (note != null && !note.isBlank()) {
            record.addProperty("note", note);
        }
        return record;
    }
}
