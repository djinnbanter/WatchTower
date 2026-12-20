package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Holds incidents in memory with modified-time ordering. For tests and for degraded mode. */
public final class InMemoryIncidentStore implements IncidentStore, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    private static final List<String> SUMMARY_KEYS = List.of(
            "id",
            "pinned_at",
            "source",
            "trigger",
            "severity",
            "note",
            "tps",
            "mspt",
            "players_online",
            "narrative");

    private final Map<String, Entry> byId = new LinkedHashMap<>();
    private long lastModifiedMs;

    private record Entry(JsonObject document, long modifiedAtMs) {
    }

    public InMemoryIncidentStore() {
    }

    /** Keeps each incident's own modified time, so the order and the trim match the store it came from. */
    public static InMemoryIncidentStore seeded(Map<String, JsonObject> docs, Map<String, Long> modifiedAtMs) {
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        for (Map.Entry<String, JsonObject> e : docs.entrySet()) {
            long modified = modifiedAtMs.getOrDefault(e.getKey(), 0L);
            store.byId.put(e.getKey(), new Entry(e.getValue().deepCopy(), modified));
            store.lastModifiedMs = Math.max(store.lastModifiedMs, modified);
        }
        return store;
    }

    @Override
    public synchronized String write(JsonObject incident, int maxFiles) throws IOException {
        String id = incident.get("id").getAsString();
        long modified = nextModifiedMs();
        byId.put(id, new Entry(incident.deepCopy(), modified));
        trimUnlocked(maxFiles);
        return id;
    }

    @Override
    public synchronized List<JsonObject> listSummaries(int limit) throws IOException {
        if (limit <= 0) {
            return new ArrayList<>();
        }
        List<Entry> sorted = byId.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Entry>>comparingLong(e -> e.getValue().modifiedAtMs())
                        .thenComparing(Map.Entry::getKey).reversed())
                .limit(limit)
                .map(Map.Entry::getValue)
                .toList();
        List<JsonObject> out = new ArrayList<>(sorted.size());
        for (Entry entry : sorted) {
            out.add(toSummary(entry.document()));
        }
        return out;
    }

    @Override
    public synchronized JsonObject load(String id) throws IOException {
        if (id == null || id.isBlank()) {
            return null;
        }
        String safe = id.replaceAll("[^a-zA-Z0-9._-]", "");
        Entry entry = byId.get(safe);
        return entry != null ? entry.document().deepCopy() : null;
    }

    @Override
    public synchronized void trim(int maxFiles) throws IOException {
        trimUnlocked(maxFiles);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }

    private long nextModifiedMs() {
        long now = System.currentTimeMillis();
        if (now <= lastModifiedMs) {
            now = lastModifiedMs + 1;
        }
        lastModifiedMs = now;
        return now;
    }

    private void trimUnlocked(int maxFiles) {
        if (maxFiles <= 0) {
            return;
        }
        List<Map.Entry<String, Entry>> sorted = byId.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Entry>>comparingLong(e -> e.getValue().modifiedAtMs())
                        .thenComparing(Map.Entry::getKey).reversed())
                .toList();
        for (int i = maxFiles; i < sorted.size(); i++) {
            byId.remove(sorted.get(i).getKey());
        }
    }

    private static JsonObject toSummary(JsonObject full) {
        JsonObject summary = new JsonObject();
        for (String key : SUMMARY_KEYS) {
            copyIfPresent(full, summary, key);
        }
        return summary;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }
}
