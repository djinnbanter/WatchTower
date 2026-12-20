package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ConnectorHygieneScanner;
import dev.mcstatus.watchtower.core.collect.RunningModsCollector;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for the running mods, the mod snapshots, mod log errors and silent failures. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class ModWriters {

    private ModWriters() {
    }


    public static JsonObject applyRunningMods(OpsStore store, JsonArray mods) throws IOException {
        RulebookService rb = RulebookHolder.installed();
        return applyRunningMods(store, mods, rb != null ? rb.limitResolver() : LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    public static JsonObject applyRunningMods(OpsStore store, JsonArray mods, LimitResolver limits) throws IOException {
        LimitResolver effective = limits != null ? limits : LimitResolver.bookOnly(RulebookService.builtinBook());
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            String nowIso = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            JsonObject block = new JsonObject();
            block.addProperty(OpsCacheSchema.RUNNING_MODS_SCANNED_AT, nowIso);
            block.addProperty(OpsCacheSchema.RUNNING_MODS_COUNT, RunningModsCollector.topLevelCount(mods));
            block.add(OpsCacheSchema.RUNNING_MODS_MODS, mods.deepCopy());
            cache.add(OpsCacheSchema.RUNNING_MODS, block);
            JsonObject connectorBlock = ConnectorHygieneScanner.buildBlock(mods, effective, nowIso);
            if (connectorBlock != null) { cache.add(OpsCacheSchema.CONNECTOR_WARNINGS, connectorBlock); } else { cache.remove(OpsCacheSchema.CONNECTOR_WARNINGS); }
            touchCacheMeta(save, true);
        });
    }

    static JsonArray runningModsArray(JsonObject cache) {
        if (cache == null || !cache.has(OpsCacheSchema.RUNNING_MODS)
                || !cache.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            return null;
        }
        JsonObject rm = cache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
        return rm.has(OpsCacheSchema.RUNNING_MODS_MODS) && rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()
                ? rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS)
                : null;
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyRunningMods(Path opsCachePath, Path statePath, JsonArray mods) throws IOException {
        return applyRunningMods(new JsonOpsStore(opsCachePath, statePath), mods);
    }

    public static JsonObject applyModsInventory(OpsStore store, JsonObject block) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.MODS_INVENTORY, block);
            touchCacheMeta(save, true);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsInventory(Path opsCachePath, Path statePath, JsonObject block) throws IOException {
        return applyModsInventory(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /** Merge {@code mods_deep} as one save on the store (async delta jobs). */
    public static JsonObject applyModsDeep(OpsStore store, JsonObject deep) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.MODS_DEEP, deep.deepCopy());
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsDeep(Path opsCachePath, JsonObject deep) throws IOException {
        return applyModsDeep(new JsonOpsStore(opsCachePath, null), deep);
    }

    /** Merge {@code mods_light} as one save on the store (jar-change snapshot). */
    public static JsonObject applyModsLight(OpsStore store, JsonObject light) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.add("mods_light", light.deepCopy());
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsLight(Path opsCachePath, JsonObject light) throws IOException {
        return applyModsLight(new JsonOpsStore(opsCachePath, null), light);
    }

    /** Persist Modrinth scan output for BAU when no legacy facts file exists. */
    public static JsonObject applyModrinthScan(OpsStore store, JsonObject optionalSnapshot) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            JsonObject block = new JsonObject();
            block.addProperty("updated_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (optionalSnapshot != null) {
                if (optionalSnapshot.has("modrinth_updates")) {
                    block.add("updates", optionalSnapshot.get("modrinth_updates").deepCopy());
                }
                if (optionalSnapshot.has("update_briefing")) {
                    block.add("update_briefing", optionalSnapshot.get("update_briefing").deepCopy());
                }
                if (optionalSnapshot.has("update_plan")) {
                    block.add("update_plan", optionalSnapshot.get("update_plan").deepCopy());
                }
                if (optionalSnapshot.has("mods")) {
                    block.add("mods", optionalSnapshot.get("mods").deepCopy());
                }
                if (optionalSnapshot.has("client_only_mods_summary")) {
                    block.add("client_only_mods_summary",
                            optionalSnapshot.get("client_only_mods_summary").deepCopy());
                }
            }
            cache.add(OpsCacheSchema.MODRINTH_SCAN, block);
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModrinthScan(Path opsCachePath, JsonObject optionalSnapshot) throws IOException {
        return applyModrinthScan(new JsonOpsStore(opsCachePath, null), optionalSnapshot);
    }

    /** Record Support compose timestamp for Sources tab freshness. */
    public static JsonObject applySupportComposeAt(OpsStore store) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.addProperty(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT,
                    ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySupportComposeAt(Path opsCachePath) throws IOException {
        return applySupportComposeAt(new JsonOpsStore(opsCachePath, null));
    }

    static void touchCacheMeta(OpsSave save, boolean bump) throws IOException {
        JsonObject cache = save.document();
        cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
        cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
        if (bump && save.sequenced()) {
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
        }
    }

    static int countNewModErrors(JsonArray incoming) {
        if (incoming == null) {
            return 0;
        }
        int n = 0;
        for (JsonElement el : incoming) {
            if (el.isJsonObject() && el.getAsJsonObject().has("total")) {
                n += el.getAsJsonObject().get("total").getAsInt();
            } else if (el.isJsonObject()) {
                n++;
            }
        }
        return n;
    }

    /**
     * Merges mod error rows into the cache. Each row keeps the time of its own newest log line (now only when it has
     * none), and an existing row never moves back, so a rotated log's old error does not look new.
     */
    public static JsonArray mergeModLogErrors(JsonObject cache, JsonArray incoming) {
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        long cutoff = Instant.now().getEpochSecond()
                - (long) OpsCacheSchema.MOD_ERROR_RETENTION_DAYS * 86400L;

        if (cache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
            if (block.has(OpsCacheSchema.MOD_LOG_ENTRIES)) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    String key = modErrorKey(row);
                    if (row.has("last_seen_epoch") && row.get("last_seen_epoch").getAsLong() < cutoff) {
                        continue;
                    }
                    merged.put(key, row.deepCopy());
                }
            }
        }
        // Rows from before beta.3 get their counts per reason first, so what is scanned now adds to them.
        ExplainerContext explainer = ExplainerContext.of(cache);
        merged.values().forEach(explainer::stamp);

        long nowEpoch = Instant.now().getEpochSecond();
        if (incoming != null) {
            for (JsonElement el : incoming) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject().deepCopy();
                // A row keeps the time of its own newest log line; only a row with no time gets now.
                long rowEpoch = row.has("last_seen_epoch")
                        ? Math.min(row.get("last_seen_epoch").getAsLong(), nowEpoch) : nowEpoch;
                if (rowEpoch < cutoff) {
                    continue;
                }
                row.addProperty("last_seen_epoch", rowEpoch);
                String key = modErrorKey(row);
                if (merged.containsKey(key)) {
                    JsonObject existing = merged.get(key);
                    long existingEpoch = existing.has("last_seen_epoch") ? existing.get("last_seen_epoch").getAsLong() : 0L;
                    // Before the total: lines an older version counted in the total only are read from it.
                    dev.mcstatus.watchtower.core.analyze.ModLogCause.merge(existing, row, rowEpoch >= existingEpoch);
                    int total = (existing.has("total") ? existing.get("total").getAsInt() : 0)
                            + (row.has("total") ? row.get("total").getAsInt() : 1);
                    existing.addProperty("total", total);
                    if (rowEpoch > existingEpoch) {
                        existing.addProperty("last_seen_epoch", rowEpoch);
                    }
                    if (row.has("sample_line")) {
                        existing.addProperty("sample_line", row.get("sample_line").getAsString());
                    }
                } else {
                    if (!row.has("total")) {
                        row.addProperty("total", 1);
                    }
                    merged.put(key, row);
                }
            }
        }

        merged.values().forEach(explainer::stamp);
        JsonArray arr = new JsonArray();
        merged.values().stream()
                .sorted((a, b) -> Integer.compare(
                        b.has("total") ? b.get("total").getAsInt() : 0,
                        a.has("total") ? a.get("total").getAsInt() : 0))
                .forEach(arr::add);
        return arr;
    }

    /** The mods of the server as the cache knows them, for the names and the "is it installed" checks of the explainer. */
    private record ExplainerContext(dev.mcstatus.watchtower.core.collect.mods.KnownModIds known,
                                    Map<String, String> names) {

        static ExplainerContext of(JsonObject cache) {
            Map<String, String> names = new java.util.HashMap<>();
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (String block : List.of("running_mods", "mods_light")) {
                if (!cache.has(block) || !cache.get(block).isJsonObject()
                        || !cache.getAsJsonObject(block).has("mods") || !cache.getAsJsonObject(block).get("mods").isJsonArray()) {
                    continue;
                }
                for (JsonElement el : cache.getAsJsonObject(block).getAsJsonArray("mods")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject mod = el.getAsJsonObject();
                    String id = mod.has("id") && mod.get("id").isJsonPrimitive() ? mod.get("id").getAsString() : null;
                    // A nested id that kept an end-of-line comment is not an id (A1); it never names a mod here.
                    if (id == null || id.isBlank() || id.indexOf('"') >= 0 || id.indexOf('#') >= 0) {
                        continue;
                    }
                    String key = id.toLowerCase(java.util.Locale.ROOT);
                    ids.add(key);
                    String name = mod.has("display_name") && mod.get("display_name").isJsonPrimitive()
                            ? mod.get("display_name").getAsString() : null;
                    if (name != null && !name.isBlank()) {
                        names.putIfAbsent(key, name);
                    }
                }
            }
            return new ExplainerContext(dev.mcstatus.watchtower.core.collect.mods.KnownModIds.of(ids), names);
        }

        void stamp(JsonObject row) {
            dev.mcstatus.watchtower.core.analyze.ModLogExplainer.stamp(row, known,
                    id -> id == null ? null : names.get(id.toLowerCase(java.util.Locale.ROOT)));
        }
    }

    static String modErrorKey(JsonObject row) {
        String modId = row.has("mod_id") ? row.get("mod_id").getAsString() : "unknown";
        String cat = row.has("top_category") ? row.get("top_category").getAsString()
                : (row.has("by_category") ? firstCategory(row) : "logger_error");
        return modId + "|" + cat;
    }

    static JsonArray mergeSilentFails(JsonObject cache, List<JsonObject> incoming) {
        return mergeSilentFails(cache, incoming, false);
    }

    /** Merges incoming silent-fail rows into the cached ones; see {@link SilentFailMerge}. */
    static JsonArray mergeSilentFails(JsonObject cache, List<JsonObject> incoming, boolean fullScan) {
        return SilentFailMerge.merge(cache, incoming, fullScan);
    }

    static String silentFailKey(JsonObject row) {
        if (row.has("key") && !row.get("key").isJsonNull()) {
            String existing = row.get("key").getAsString();
            if (existing != null && !existing.isBlank()) {
                return existing;
            }
        }
        String kind = row.has("kind") && !row.get("kind").isJsonNull()
                ? row.get("kind").getAsString() : "unknown";
        String path = row.has("path") && !row.get("path").isJsonNull()
                ? row.get("path").getAsString() : "";
        if (path != null && !path.isBlank()) {
            String line = "";
            if (row.has("line") && !row.get("line").isJsonNull()) {
                try {
                    line = String.valueOf(row.get("line").getAsInt());
                } catch (Exception ignored) {
                    line = "";
                }
            }
            return kind + "|" + path + (line.isBlank() ? "" : ":" + line);
        }
        String sample = row.has("sample_line") && !row.get("sample_line").isJsonNull()
                ? row.get("sample_line").getAsString() : "";
        // The same token the tail scan dedupes on, so a repeated line keeps one row across scans (LL5 Patch 7).
        return kind + "|" + Integer.toHexString(
                dev.mcstatus.watchtower.core.collect.SilentFailSignatures.dedupeToken(sample).hashCode());
    }

    /**
     * Adds mod errors read from rotated logs by {@link RotatedModLogCatchUp}. The rows merge into the live rows by the
     * same key as {@code latest.log} rows, so one error is never counted twice. Each row keeps the time of its newest
     * log line as {@code last_seen_epoch} (a row without one is stamped now). With {@code dropReportRows}, rows left
     * by an older version that fed mod errors from the report ({@code source: report}) are removed first, so the same
     * rotated files are not counted twice. Nothing is written when there is nothing to add or drop.
     */
    public static void applyRotatedModErrors(OpsStore store, JsonArray rows, LimitResolver limits,
            boolean dropReportRows) throws IOException {
        applyRotatedModErrors(store, rows, limits, dropReportRows, null);
    }

    /** Same, with the server's installed mod ids, so optional compat data of a mod that is not there stays info. */
    public static void applyRotatedModErrors(OpsStore store, JsonArray rows, LimitResolver limits,
            boolean dropReportRows, java.util.Set<String> installed) throws IOException {
        OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            boolean dropped = dropReportRows && dropReportModRows(cache);
            if (!dropped && (rows == null || rows.size() == 0)) {
                save.skipWrite();
                return;
            }
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonArray merged = mergeModLogErrors(cache, rows);
            JsonArray modPeek = ModIssuePeekBuilder.buildPeekEntries(
                    merged, 0, limits, installed, runningModsArray(cache));
            JsonObject prior = cache.has(OpsCacheSchema.MOD_LOG_ERRORS)
                    && cache.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS) : new JsonObject();
            JsonObject modBlock = new JsonObject();
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_SCANNED_AT, now.format(ISO));
            if (prior.has(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT)) {
                modBlock.add(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, prior.get(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT));
            }
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_NEW_COUNT, 0);
            modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, merged);
            modBlock.add("summary", dev.mcstatus.watchtower.core.analyze.ModLogExplainer.summarize(merged));
            cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);
            JsonObject modIssues = new JsonObject();
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_UPDATED_AT, now.format(ISO));
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT, modPeek.size());
            modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, modPeek);
            cache.add(OpsCacheSchema.MOD_ISSUES, modIssues);
        });
    }

    /** Removes the rows a report left in mod_log_errors. True when any row was removed. */
    static boolean dropReportModRows(JsonObject cache) {
        if (!cache.has(OpsCacheSchema.MOD_LOG_ERRORS) || !cache.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
            return false;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
        if (!block.has(OpsCacheSchema.MOD_LOG_ENTRIES) || !block.get(OpsCacheSchema.MOD_LOG_ENTRIES).isJsonArray()) {
            return false;
        }
        JsonArray kept = new JsonArray();
        boolean any = false;
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES)) {
            if (el.isJsonObject() && el.getAsJsonObject().has("source")
                    && "report".equals(el.getAsJsonObject().get("source").getAsString())) {
                any = true;
            } else {
                kept.add(el);
            }
        }
        if (any) {
            block.add(OpsCacheSchema.MOD_LOG_ENTRIES, kept);
        }
        return any;
    }
}
