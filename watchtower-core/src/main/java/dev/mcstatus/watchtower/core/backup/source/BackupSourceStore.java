package dev.mcstatus.watchtower.core.backup.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the checks found, in the state section {@code backup_sources}: per source the last result and the last 30
 * checks. Results only. The keys and bucket are conf values and never go here.
 */
public final class BackupSourceStore {

    public static final String SECTION = "backup_sources";
    public static final int KEEP = 30;

    private final Path statePath;

    public BackupSourceStore(Path statePath) {
        this.statePath = statePath;
    }

    /** One source: its newest result and up to 30 earlier ones, newest first. */
    public record Entry(SourceResult last, List<SourceResult> history) {
    }

    public void record(SourceResult result) throws IOException {
        StateManager.batch(statePath, edit -> {
            JsonObject doc = edit.document();
            JsonObject section = doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                    ? doc.getAsJsonObject(SECTION).deepCopy() : new JsonObject();
            JsonObject entry = section.has(result.id()) && section.get(result.id()).isJsonObject()
                    ? section.getAsJsonObject(result.id()) : new JsonObject();
            JsonArray old = entry.has("history") && entry.get("history").isJsonArray()
                    ? entry.getAsJsonArray("history") : new JsonArray();
            JsonArray next = new JsonArray();
            next.add(result.toJson());
            for (JsonElement e : old) {
                if (next.size() >= KEEP) {
                    break;
                }
                next.add(e);
            }
            JsonObject fresh = new JsonObject();
            fresh.add("last", result.toJson());
            fresh.add("history", next);
            section.add(result.id(), fresh);
            doc.add(SECTION, section);
        });
    }

    public Map<String, Entry> read() throws IOException {
        JsonObject doc = StateManager.loadStateObject(statePath);
        Map<String, Entry> out = new LinkedHashMap<>();
        if (!doc.has(SECTION) || !doc.get(SECTION).isJsonObject()) {
            return out;
        }
        for (Map.Entry<String, JsonElement> e : doc.getAsJsonObject(SECTION).entrySet()) {
            if (!e.getValue().isJsonObject()) {
                continue;
            }
            JsonObject o = e.getValue().getAsJsonObject();
            if (!o.has("last") || !o.get("last").isJsonObject()) {
                continue;
            }
            List<SourceResult> hist = new ArrayList<>();
            if (o.has("history") && o.get("history").isJsonArray()) {
                for (JsonElement h : o.getAsJsonArray("history")) {
                    if (h.isJsonObject()) {
                        hist.add(SourceResult.fromJson(h.getAsJsonObject()));
                    }
                }
            }
            out.put(e.getKey(), new Entry(SourceResult.fromJson(o.getAsJsonObject("last")), hist));
        }
        return out;
    }

    public void forget(String id) throws IOException {
        StateManager.batch(statePath, edit -> {
            JsonObject doc = edit.document();
            if (doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                    && doc.getAsJsonObject(SECTION).has(id)) {
                JsonObject section = doc.getAsJsonObject(SECTION).deepCopy();
                section.remove(id);
                doc.add(SECTION, section);
            } else {
                edit.skipWrite();
            }
        });
    }
}
