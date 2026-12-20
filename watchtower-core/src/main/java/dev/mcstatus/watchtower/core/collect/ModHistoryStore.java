package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Stores mod change history (WatchTower mutations and manual on-disk jar changes) in the {@code mod_history}
 * section of {@code StateStore} so it follows whichever storage engine is active (JSON, SQLite, or in-memory).
 */
public final class ModHistoryStore {

    public static final String SECTION = "mod_history";
    public static final String OPS_SNAPSHOT_KEY = "last_mods_ops_snapshot";
    public static final int DEFAULT_RETENTION_DAYS = 90;
    public static final int DEFAULT_MAX_ENTRIES = 500;

    private ModHistoryStore() {
    }

    /** Returns {@code { "v": 1, "entries": [...] }} from {@code state}, or an empty document when absent. */
    public static JsonObject readDocument(JsonObject state) {
        JsonObject doc = new JsonObject();
        doc.addProperty("v", 1);
        doc.add("entries", readEntries(state));
        return doc;
    }

    /** Returns a copy of the stored entries (newest-first). Empty when absent or malformed. */
    public static JsonArray readEntries(JsonObject state) {
        JsonArray out = new JsonArray();
        if (state == null || !state.has(SECTION) || !state.get(SECTION).isJsonObject()) {
            return out;
        }
        JsonObject section = state.getAsJsonObject(SECTION);
        if (!section.has("entries") || !section.get("entries").isJsonArray()) {
            return out;
        }
        for (JsonElement el : section.getAsJsonArray("entries")) {
            if (el.isJsonObject()) {
                out.add(el.getAsJsonObject().deepCopy());
            }
        }
        return out;
    }

    /**
     * Prepends {@code entry} (if non-null) to {@code state.mod_history.entries} and applies retention/cap rules.
     * When {@code retentionDays <= 0}, age-based pruning is skipped and entries are kept until {@code maxEntries}.
     */
    public static JsonObject appendAndPrune(
            JsonObject state,
            JsonObject entry,
            Instant now,
            int retentionDays,
            int maxEntries) {
        if (state == null) {
            return readDocument(null);
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        JsonArray existing = readEntries(state);
        JsonArray combined = new JsonArray();
        if (entry != null) {
            JsonObject copy = entry.deepCopy();
            if (Json.str(copy, "id", "").isBlank()) {
                copy.addProperty("id", newEntryId());
            }
            if (Json.str(copy, "at", "").isBlank()) {
                copy.addProperty("at", effectiveNow.toString());
            }
            combined.add(copy);
        }
        for (JsonElement el : existing) {
            combined.add(el);
        }
        JsonArray kept = filterEntries(combined, effectiveNow, retentionDays, maxEntries);
        JsonObject doc = new JsonObject();
        doc.addProperty("v", 1);
        doc.add("entries", kept);
        state.add(SECTION, doc);
        return doc;
    }

    /**
     * Atomically appends {@code entry} (with pruning) and optionally updates {@code last_mods_ops_snapshot}
     * in a single {@link StateManager#batch} transaction.
     */
    public static void recordBatch(
            Path statePath,
            JsonObject entry,
            JsonArray refreshedOpsSnapshot,
            Instant now,
            int retentionDays,
            int maxEntries) throws IOException {
        Instant effectiveNow = now != null ? now : Instant.now();
        StateManager.batch(statePath, edit -> {
            JsonObject state = edit.document();
            if (entry != null) {
                appendAndPrune(state, entry, effectiveNow, retentionDays, maxEntries);
            }
            if (refreshedOpsSnapshot != null) {
                state.add(OPS_SNAPSHOT_KEY, refreshedOpsSnapshot.deepCopy());
            }
        });
    }

    /**
     * Overload accepting a wrapped snapshot object ({@code { "snapshot": [...] }} or {@code { "mods": [...] }})
     * or null (leaves {@code last_mods_ops_snapshot} unchanged).
     */
    public static void recordBatch(
            Path statePath,
            JsonObject entry,
            JsonObject refreshedOpsSnapshot,
            Instant now,
            int retentionDays,
            int maxEntries) throws IOException {
        JsonArray snap = null;
        if (refreshedOpsSnapshot != null) {
            if (refreshedOpsSnapshot.has("snapshot") && refreshedOpsSnapshot.get("snapshot").isJsonArray()) {
                snap = refreshedOpsSnapshot.getAsJsonArray("snapshot");
            } else if (refreshedOpsSnapshot.has("mods") && refreshedOpsSnapshot.get("mods").isJsonArray()) {
                snap = refreshedOpsSnapshot.getAsJsonArray("mods");
            }
        }
        recordBatch(statePath, entry, snap, now, retentionDays, maxEntries);
    }

    /** Returns how many entries in {@code state} would be removed by pruning at {@code now}. */
    public static int countWouldRemove(JsonObject state, Instant now, int retentionDays, int maxEntries) {
        JsonArray existing = readEntries(state);
        if (existing.isEmpty()) {
            return 0;
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        JsonArray kept = filterEntries(existing, effectiveNow, retentionDays, maxEntries);
        return Math.max(0, existing.size() - kept.size());
    }

    /** Prunes {@code mod_history} in {@code statePath} and returns the number of removed entries. */
    public static int prune(Path statePath, Instant now, int retentionDays, int maxEntries) throws IOException {
        Instant effectiveNow = now != null ? now : Instant.now();
        int[] removed = {0};
        StateManager.batch(statePath, edit -> {
            JsonObject state = edit.document();
            JsonArray existing = readEntries(state);
            if (existing.isEmpty()) {
                edit.skipWrite();
                return;
            }
            JsonArray kept = filterEntries(existing, effectiveNow, retentionDays, maxEntries);
            int delta = Math.max(0, existing.size() - kept.size());
            if (delta == 0) {
                edit.skipWrite();
                return;
            }
            removed[0] = delta;
            JsonObject doc = new JsonObject();
            doc.addProperty("v", 1);
            doc.add("entries", kept);
            state.add(SECTION, doc);
        });
        return removed[0];
    }

    /** UTF-8 serialized byte size of the {@code mod_history} section document. */
    public static long serializedBytes(JsonObject state) {
        return readDocument(state).toString().getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Converts a {@link ModsInventoryDiff#diff} payload into a {@code manual} / {@code disk_change} history entry,
     * detecting {@code .jar} ↔ {@code .jar.disabled} renames as {@code disabled} / {@code enabled}.
     * Returns {@code null} when there are no changes.
     */
    public static JsonObject fromInventoryDiff(JsonObject vsOps, Instant now) {
        if (vsOps == null || !Json.bool(vsOps, "has_changes", false)) {
            return null;
        }
        List<JsonObject> items = new ArrayList<>();
        Set<String> coveredJars = new HashSet<>();

        // 1. Changed rows (version bumps, in-place edits, and coalesced mod_id renames including .jar <-> .jar.disabled)
        if (vsOps.has("changed") && vsOps.get("changed").isJsonArray()) {
            for (JsonElement el : vsOps.getAsJsonArray("changed")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String jar = Json.str(row, "jar", "");
                String prevJar = Json.str(row, "prev_jar", null);
                String kind;
                if (prevJar != null && !prevJar.isBlank()) {
                    boolean prevDis = ModJarDisable.isDisabledName(prevJar);
                    boolean curDis = ModJarDisable.isDisabledName(jar);
                    if (!prevDis && curDis) {
                        kind = "disabled";
                    } else if (prevDis && !curDis) {
                        kind = "enabled";
                    } else {
                        kind = "updated";
                    }
                } else {
                    kind = "changed_in_place";
                }
                items.add(buildItem(kind, row, prevJar));
                if (!jar.isBlank()) {
                    coveredJars.add(jar.toLowerCase(Locale.ROOT));
                }
            }
        }

        // 2. Added & removed (coalesce any un-coalesced .jar <-> .jar.disabled pairs first)
        Map<String, JsonObject> addedByJar = indexRowsByJar(vsOps, "added");
        Map<String, JsonObject> removedByJar = indexRowsByJar(vsOps, "removed");
        Set<String> pairedAdded = new HashSet<>();
        Set<String> pairedRemoved = new HashSet<>();

        for (Map.Entry<String, JsonObject> e : removedByJar.entrySet()) {
            JsonObject rem = e.getValue();
            String remJar = Json.str(rem, "jar", "");
            if (remJar.isBlank()) {
                continue;
            }
            boolean remDis = ModJarDisable.isDisabledName(remJar);
            String counterpart = remDis ? ModJarDisable.enabledNameFor(remJar) : ModJarDisable.disabledNameFor(remJar);
            JsonObject add = addedByJar.get(counterpart.toLowerCase(Locale.ROOT));
            if (add != null) {
                String addJar = Json.str(add, "jar", "");
                String kind = remDis ? "enabled" : "disabled";
                items.add(buildItem(kind, add, remJar));
                pairedRemoved.add(e.getKey());
                pairedAdded.add(counterpart.toLowerCase(Locale.ROOT));
                if (!addJar.isBlank()) {
                    coveredJars.add(addJar.toLowerCase(Locale.ROOT));
                }
            }
        }

        for (Map.Entry<String, JsonObject> e : addedByJar.entrySet()) {
            if (pairedAdded.contains(e.getKey())) {
                continue;
            }
            JsonObject row = e.getValue();
            String jar = Json.str(row, "jar", "");
            items.add(buildItem("added", row, null));
            if (!jar.isBlank()) {
                coveredJars.add(jar.toLowerCase(Locale.ROOT));
            }
        }

        for (Map.Entry<String, JsonObject> e : removedByJar.entrySet()) {
            if (pairedRemoved.contains(e.getKey())) {
                continue;
            }
            items.add(buildItem("removed", e.getValue(), null));
        }

        // 3. Checksum drift (same filename + version, different hash without size/mtime change)
        if (vsOps.has("drift") && vsOps.get("drift").isJsonArray()) {
            for (JsonElement el : vsOps.getAsJsonArray("drift")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String jar = Json.str(row, "jar", "");
                if (!jar.isBlank() && coveredJars.contains(jar.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                items.add(buildItem("changed_in_place", row, null));
            }
        }

        if (items.isEmpty()) {
            return null;
        }

        Instant at = now != null ? now : Instant.now();
        JsonObject entry = new JsonObject();
        entry.addProperty("id", newEntryId());
        entry.addProperty("at", at.toString());
        entry.addProperty("source", "manual");
        entry.addProperty("action", "disk_change");
        entry.addProperty("summary", buildManualSummary(items));
        JsonArray arr = new JsonArray();
        items.forEach(arr::add);
        entry.add("items", arr);
        return entry;
    }

    /** Parses an optional integer config value, clamping below {@code minVal} or falling back to {@code defaultVal}. */
    public static int parseConfInt(Optional<String> raw, int defaultVal, int minVal) {
        if (raw == null || raw.isEmpty() || raw.get().isBlank()) {
            return defaultVal;
        }
        try {
            int v = Integer.parseInt(raw.get().strip());
            return v < minVal ? defaultVal : v;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    private static JsonArray filterEntries(JsonArray entries, Instant now, int retentionDays, int maxEntries) {
        JsonArray out = new JsonArray();
        int cap = Math.max(0, maxEntries);
        if (cap == 0) {
            return out;
        }
        Instant cutoff = retentionDays > 0 ? now.minus(retentionDays, ChronoUnit.DAYS) : null;
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            if (cutoff != null) {
                String atStr = Json.str(e, "at", null);
                Instant at = atStr != null ? TimeParse.parseTime(atStr) : null;
                if (at != null && at.isBefore(cutoff)) {
                    continue;
                }
            }
            out.add(e.deepCopy());
            if (out.size() >= cap) {
                break;
            }
        }
        return out;
    }

    private static Map<String, JsonObject> indexRowsByJar(JsonObject vsOps, String key) {
        Map<String, JsonObject> map = new LinkedHashMap<>();
        if (!vsOps.has(key) || !vsOps.get(key).isJsonArray()) {
            return map;
        }
        for (JsonElement el : vsOps.getAsJsonArray(key)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String jar = Json.str(row, "jar", "");
            if (!jar.isBlank()) {
                map.putIfAbsent(jar.toLowerCase(Locale.ROOT), row);
            }
        }
        return map;
    }

    private static JsonObject buildItem(String kind, JsonObject row, String prevJarOverride) {
        JsonObject item = new JsonObject();
        item.addProperty("kind", kind);
        copyStr(row, item, "mod_id");
        copyStr(row, item, "display_name");
        copyStr(row, item, "jar");
        if (prevJarOverride != null && !prevJarOverride.isBlank()) {
            item.addProperty("prev_jar", prevJarOverride);
        } else {
            copyStr(row, item, "prev_jar");
        }
        copyStr(row, item, "version");
        copyStr(row, item, "prev_version");
        copyLong(row, item, "size");
        copyLong(row, item, "prev_size");
        copyLong(row, item, "mtime");
        return item;
    }

    private static void copyStr(JsonObject src, JsonObject dst, String key) {
        String v = Json.str(src, key, null);
        if (v != null && !v.isBlank()) {
            dst.addProperty(key, v);
        }
    }

    private static void copyLong(JsonObject src, JsonObject dst, String key) {
        if (src.has(key) && src.get(key).isJsonPrimitive() && src.get(key).getAsJsonPrimitive().isNumber()) {
            dst.addProperty(key, src.get(key).getAsLong());
        }
    }

    private static String buildManualSummary(List<JsonObject> items) {
        if (items.size() == 1) {
            JsonObject one = items.get(0);
            String name = Json.str(one, "display_name", Json.str(one, "mod_id", Json.str(one, "jar", "mod")));
            String kind = Json.str(one, "kind", "changed_in_place");
            String ver = Json.str(one, "version", null);
            return switch (kind) {
                case "added" -> "Added " + name;
                case "removed" -> "Removed " + name;
                case "disabled" -> "Disabled " + name;
                case "enabled" -> "Enabled " + name;
                case "updated" -> ver != null && !ver.isBlank() ? "Updated " + name + " to " + ver : "Updated " + name;
                default -> "Changed " + name + " on disk";
            };
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (JsonObject item : items) {
            String kind = Json.str(item, "kind", "changed_in_place");
            counts.merge(kind, 1, Integer::sum);
        }
        List<String> parts = new ArrayList<>();
        addSummaryPart(parts, counts, "added", "added");
        addSummaryPart(parts, counts, "updated", "updated");
        addSummaryPart(parts, counts, "disabled", "disabled");
        addSummaryPart(parts, counts, "enabled", "enabled");
        addSummaryPart(parts, counts, "changed_in_place", "changed in place");
        addSummaryPart(parts, counts, "removed", "removed");
        return parts.isEmpty() ? "Detected mod folder changes" : String.join(", ", parts);
    }

    private static void addSummaryPart(List<String> parts, Map<String, Integer> counts, String key, String label) {
        int n = counts.getOrDefault(key, 0);
        if (n > 0) {
            parts.add(n + " " + label);
        }
    }

    private static String newEntryId() {
        return "mh_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
