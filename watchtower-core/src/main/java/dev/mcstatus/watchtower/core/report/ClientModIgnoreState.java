package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.report.state.StateManager;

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
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject ignores = state.has("ignored_client_mods")
                    ? state.getAsJsonObject("ignored_client_mods")
                    : new JsonObject();
            ignores.add(modId, buildIgnoreRecord(when, by, note));
            state.add("ignored_client_mods", ignores);
        });
    }

    public static void unignoreClientMod(Path statePath, String modId) throws IOException {
        if (modId == null || modId.isBlank()) {
            return;
        }
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (!state.has("ignored_client_mods")) {
                e.skipWrite();
                return;
            }
            JsonObject ignores = state.getAsJsonObject("ignored_client_mods");
            if (!ignores.has(modId)) {
                e.skipWrite();
                return;
            }
            ignores.remove(modId);
            state.add("ignored_client_mods", ignores);
        });
    }

    public static JsonObject getIgnoredClientMods(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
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
