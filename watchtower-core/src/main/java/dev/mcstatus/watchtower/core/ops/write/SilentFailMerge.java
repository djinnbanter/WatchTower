package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ToldErrors;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.issues.ToldIssues;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** The silent-fail merge of the ops cache: cached rows plus the rows of one scan, 100 at most. */
final class SilentFailMerge {
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private SilentFailMerge() {}

    /**
     * Merges incoming silent-fail rows into the cached ones. A grouped row keeps the biggest count seen and merges
     * its example ids (3 at most). With {@code fullScan}, the rows come from a log that is already written, so a row
     * the cache knows keeps its times, and a new row never pushes an older row out over the 100-row cap.
     */
    static JsonArray merge(JsonObject cache, List<JsonObject> incoming, boolean fullScan) {
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        long cutoff = Instant.now().getEpochSecond()
                - (long) OpsCacheSchema.SILENT_FAIL_RETENTION_DAYS * 86400L;
        String nowIso = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
        long nowEpoch = Instant.now().getEpochSecond();
        Set<String> added = new HashSet<>();

        if (cache.has(OpsCacheSchema.SILENT_FAILS)
                && cache.get(OpsCacheSchema.SILENT_FAILS).isJsonObject()) {
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.SILENT_FAILS);
            if (block.has(OpsCacheSchema.SILENT_FAILS_ENTRIES)
                    && block.get(OpsCacheSchema.SILENT_FAILS_ENTRIES).isJsonArray()) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    if (row.has("last_seen_epoch") && row.get("last_seen_epoch").getAsLong() < cutoff) {
                        continue;
                    }
                    if (ToldErrors.toldBy(row, incoming)) {
                        ToldIssues.resolve(cache, row, Instant.now());
                        continue;
                    }
                    String key = ModWriters.silentFailKey(row);
                    JsonObject copy = row.deepCopy();
                    if (!copy.has("key") || copy.get("key").getAsString().isBlank()) {
                        copy.addProperty("key", key);
                    }
                    merged.put(key, copy);
                }
            }
        }

        if (incoming != null) {
            for (JsonObject in : incoming) {
                if (in == null || ToldErrors.isMarker(in)) {
                    continue;
                }
                JsonObject row = in.deepCopy();
                String key = ModWriters.silentFailKey(row);
                row.addProperty("key", key);
                row.addProperty("last_seen", nowIso);
                row.addProperty("last_seen_epoch", nowEpoch);
                if (merged.containsKey(key)) {
                    JsonObject existing = merged.get(key);
                    mergeGroupFields(existing, row);
                    ToldErrors.merge(row, existing);
                    if (fullScan) {
                        if (existing.has("last_seen")) {
                            row.add("last_seen", existing.get("last_seen"));
                        }
                        if (existing.has("last_seen_epoch")) {
                            row.add("last_seen_epoch", existing.get("last_seen_epoch"));
                        }
                    }
                    if (existing.has("first_seen")) {
                        row.addProperty("first_seen", existing.get("first_seen").getAsString());
                    }
                    if (existing.has("first_seen_epoch")) {
                        row.addProperty("first_seen_epoch", existing.get("first_seen_epoch").getAsLong());
                    }
                } else {
                    row.addProperty("first_seen", nowIso);
                    row.addProperty("first_seen_epoch", nowEpoch);
                    added.add(key);
                }
                merged.put(key, row);
            }
        }

        ToldIssues.dropTold(cache, merged, Instant.now());
        added.retainAll(merged.keySet());

        Comparator<JsonObject> newestFirst = (a, b) -> Long.compare(
                b.has("last_seen_epoch") ? b.get("last_seen_epoch").getAsLong() : 0L,
                a.has("last_seen_epoch") ? a.get("last_seen_epoch").getAsLong() : 0L);
        JsonArray arr = new JsonArray();
        if (fullScan && !added.isEmpty()) {
            // Rows the cache already held win the 100 slots; rows new from a finished log fill what is left.
            List<JsonObject> kept = merged.entrySet().stream().filter(e -> !added.contains(e.getKey()))
                    .map(Map.Entry::getValue).sorted(newestFirst).limit(100).toList();
            List<JsonObject> fresh = merged.entrySet().stream().filter(e -> added.contains(e.getKey()))
                    .map(Map.Entry::getValue).sorted(newestFirst).limit(100 - kept.size()).toList();
            Stream.concat(kept.stream(), fresh.stream()).sorted(newestFirst).forEach(arr::add);
            return arr;
        }
        merged.values().stream().sorted(newestFirst).limit(100).forEach(arr::add);
        return arr;
    }

    private static final int GROUP_EXAMPLES = 3;

    /** A grouped row keeps the biggest count and the union of example ids, the cached ones first, 3 at most. */
    private static void mergeGroupFields(JsonObject existing, JsonObject row) {
        if (existing.has("count") && row.has("count")) {
            row.addProperty("count", Math.max(existing.get("count").getAsInt(), row.get("count").getAsInt()));
        } else if (existing.has("count")) {
            row.add("count", existing.get("count"));
        }
        Set<String> ids = new LinkedHashSet<>();
        boolean listed = collectIds(existing, ids);
        listed |= collectIds(row, ids);
        if (listed) {
            JsonArray ex = new JsonArray();
            ids.stream().limit(GROUP_EXAMPLES).forEach(ex::add);
            row.add("examples", ex);
        }
    }

    /** Adds the example ids of a row to {@code ids}; true when the row has an examples list. */
    private static boolean collectIds(JsonObject row, Set<String> ids) {
        if (!row.has("examples") || !row.get("examples").isJsonArray()) {
            return false;
        }
        row.getAsJsonArray("examples").forEach(e -> ids.add(e.getAsString()));
        return true;
    }
}
