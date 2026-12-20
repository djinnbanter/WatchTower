package dev.mcstatus.watchtower.core.ops.write;

import java.util.Locale;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.LegacyKindMap;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Builders for the right-now, crashes and scorecard blocks. Moved from OpsCacheWriter without changes (R65 task 18); the atomic file write stayed in OpsCacheWriter. */
public final class CacheBlocks {

    private CacheBlocks() {
    }


    static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    static String firstCategory(JsonObject row) {
        if (!row.has("by_category") || !row.get("by_category").isJsonObject()) {
            return "logger_error";
        }
        JsonObject cats = row.getAsJsonObject("by_category");
        String best = "logger_error";
        int bestN = 0;
        for (String k : cats.keySet()) {
            int n = cats.get(k).getAsInt();
            if (n > bestN) {
                bestN = n;
                best = k;
            }
        }
        return best;
    }

    static JsonObject buildRightNowBlock(
            JsonObject cache,
            OpsLogTailScanner.ScanResult scan,
            JsonObject pregenHint,
            JsonObject lagHint,
            ZonedDateTime now
    ) {
        JsonObject block = new JsonObject();
        block.addProperty(OpsCacheSchema.RIGHT_NOW_UPDATED_AT, now.format(ISO));
        JsonArray signals = new JsonArray();

        if (pregenHint != null) {
            if (pregenHint.has("chunky_active") && pregenHint.get("chunky_active").getAsBoolean()) {
                signals.add(signal("chunky_pregen", "Chunky pregen active",
                        "info", pregenHint.has("chunky_detail") ? pregenHint.get("chunky_detail").getAsString() : null, "overview"));
            }
            if (pregenHint.has("dh_active") && pregenHint.get("dh_active").getAsBoolean()) {
                signals.add(signal("dh_pregen", "DH pregen active",
                        "info", pregenHint.has("dh_detail") ? pregenHint.get("dh_detail").getAsString() : null, "overview"));
            }
        }

        for (JsonObject kube : scan.kubejsFailures()) {
            signals.add(signal("kubejs", "KubeJS script error",
                    "warning", kube.has("sample_line") ? kube.get("sample_line").getAsString() : null, "mods"));
        }

        int modCount = 0;
        if (cache.has(OpsCacheSchema.MOD_ISSUES)) {
            JsonObject mi = cache.getAsJsonObject(OpsCacheSchema.MOD_ISSUES);
            if (mi.has(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT)) {
                modCount = mi.get(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT).getAsInt();
            }
        }
        if (modCount == 0 && scan.modLogErrors() != null) {
            for (JsonElement el : scan.modLogErrors()) {
                if (el.isJsonObject() && !dev.mcstatus.watchtower.core.analyze.ModErrorCategory.isClientOnlyRow(el.getAsJsonObject())) {
                    modCount++;
                }
            }
        }
        if (modCount > 0) {
            signals.add(signal("mod_errors", modCount + " mod log error" + (modCount == 1 ? "" : "s"),
                    "warning", null, "mods"));
        }

        int lagActive = 0;
        if (cache.has(OpsCacheSchema.LAG_ISSUES)) {
            JsonObject li = cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES);
            if (li.has(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT)) {
                lagActive = li.get(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT).getAsInt();
            }
        }
        if (lagActive > 0) {
            signals.add(signal("lag", lagActive + " active lag incident" + (lagActive == 1 ? "" : "s"),
                    "warning", null, "issues"));
        }

        for (JsonObject job : scan.backgroundJobs()) {
            String type = job.has("type") ? job.get("type").getAsString() : "job";
            String detail = job.has("detail") ? job.get("detail").getAsString() : "";
            switch (type) {
                case "backup_job" -> signals.add(signal("backup_job", "Backup in progress",
                        "warning", detail.isEmpty() ? null : detail, "backups"));
                case "restart_scheduled" -> signals.add(signal("restart_scheduled", "Restart scheduled",
                        "warning", detail.isEmpty() ? null : detail, "activity"));
                case "chunky_pregen", "dh_pregen" -> { /* covered by pregen hint when live */ }
                default -> signals.add(signal(type, type.replace('_', ' '), "info",
                        detail.isEmpty() ? null : detail, "overview"));
            }
        }

        if (cache.has(OpsCacheSchema.LOG_STALE)) {
            JsonObject ls = cache.getAsJsonObject(OpsCacheSchema.LOG_STALE);
            if (ls.has("active") && ls.get("active").getAsBoolean()
                    && !dev.mcstatus.watchtower.core.ops.LogStaleEvaluator.emptyServer(ls)) {
                String detail = ls.has("gap_minutes")
                        ? String.format(Locale.ROOT, "%.0f min since last log write", ls.get("gap_minutes").getAsDouble())
                        : null;
                signals.add(signal("log_stale", "Log output stale", "warning", detail, "issues"));
            }
        }

        block.add(OpsCacheSchema.RIGHT_NOW_SIGNALS, signals);
        return block;
    }

    static JsonObject signal(String type, String label, String severity, String detail, String tab) {
        JsonObject s = new JsonObject();
        s.addProperty("type", type);
        s.addProperty("label", label);
        s.addProperty("severity", severity);
        if (detail != null) {
            s.addProperty("detail", detail);
        }
        if (tab != null) {
            s.addProperty("tab", tab);
        }
        return s;
    }

    public static JsonObject buildCrashesBlock(CrashMtimeScanner.ScanResult scan, String source) {
        return buildCrashesBlock(scan, source, null);
    }

    /** Package-visible for tests. */
    public static JsonObject buildCrashesBlock(
            CrashMtimeScanner.ScanResult scan, String source, JsonObject priorCache) {
        Map<String, JsonObject> priorByFile = new HashMap<>();
        if (priorCache != null
                && priorCache.has(OpsCacheSchema.CRASHES)
                && priorCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject prior = priorCache.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (prior.has(OpsCacheSchema.CRASHES_ENTRIES)
                    && prior.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                for (JsonElement el : prior.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    if (row.has(OpsCacheSchema.ENTRY_FILE)) {
                        priorByFile.put(bareFile(row.get(OpsCacheSchema.ENTRY_FILE).getAsString()), row);
                    }
                }
            }
        }

        JsonObject crashes = new JsonObject();
        ZonedDateTime scanned = scan.scannedAt().atZone(ZoneId.systemDefault());
        crashes.addProperty(OpsCacheSchema.CRASHES_SCANNED_AT, scanned.format(ISO));
        crashes.addProperty(OpsCacheSchema.CRASHES_COUNT, scan.entries().size());
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, scan.unreviewed());

        JsonArray entries = new JsonArray();
        for (CrashMtimeScanner.CrashEntry entry : scan.entries()) {
            JsonObject row = entryToJson(entry, source);
            JsonObject prior = priorByFile.get(bareFile(entry.file()));
            if (prior != null) {
                for (String key : List.of(
                        OpsCacheSchema.ENTRY_DISPLAY_LABEL,
                        "failure_kind", "primary_mod_id", "stall_mod_id", "exception",
                        "summary", "plain_english", "category", "suspect_mod_id",
                        "likely_cause", "confidence", "manual_review", "fix_hints", "fingerprint", "rule_id",
                        "rule_summary", "ticking", "mod_file", "stack_frames", "watchdog_tick_ms")) {
                    // Recompute when stale or missing; preserve a non-empty prior block when blank.
                    boolean blank = !row.has(key) || row.get(key).isJsonNull() || (row.get(key).isJsonPrimitive() && row.get(key).getAsString().isBlank());
                    if ("fix_hints".equals(key) || "stack_frames".equals(key)) {
                        blank = !row.has(key) || row.get(key).isJsonNull() || (row.get(key).isJsonArray() && row.getAsJsonArray(key).size() == 0);
                    }
                    if ("failure_kind".equals(key) && !blank && "unknown".equalsIgnoreCase(row.get(key).getAsString())
                            && prior.has(key) && !prior.get(key).isJsonNull() && !"unknown".equalsIgnoreCase(prior.get(key).getAsString())) {
                        blank = true;
                    }
                    if (blank && dev.mcstatus.watchtower.core.ops.CrashRowCarry.blocks(key, row, prior, entry.ownerRead())) { continue; }
                    if (blank && prior.has(key) && !prior.get(key).isJsonNull()) { row.add(key, "failure_kind".equals(key) ? LegacyKindMap.mapRow(prior).get(key) : prior.get(key)); }
                }
            }
            entries.add(row);
        }
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, CrashAckSync.sortNewestFirst(entries));
        if (!entries.isEmpty()) {
            crashes.add(OpsCacheSchema.CRASHES_LATEST, crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).deepCopy());
        }
        return crashes;
    }

    static JsonObject entryToJson(CrashMtimeScanner.CrashEntry entry, String source) {
        JsonObject row = new JsonObject();
        row.addProperty(OpsCacheSchema.ENTRY_FILE, entry.file());
        row.addProperty(OpsCacheSchema.ENTRY_MTIME, entry.mtime());
        row.addProperty(OpsCacheSchema.ENTRY_SIZE, entry.size());
        row.addProperty(OpsCacheSchema.ENTRY_SOURCE, source);
        if (entry.fingerprint() != null && !entry.fingerprint().isBlank()) {
            row.addProperty("fingerprint", entry.fingerprint());
        }
        if (entry.displayLabel() != null && !entry.displayLabel().isBlank()) {
            row.addProperty(OpsCacheSchema.ENTRY_DISPLAY_LABEL, entry.displayLabel());
        }
        if (entry.failureKind() != null && !entry.failureKind().isBlank()) {
            row.addProperty("failure_kind", entry.failureKind());
        }
        if (entry.primaryModId() != null && !entry.primaryModId().isBlank()) { row.addProperty("primary_mod_id", entry.primaryModId()); }
        if (entry.suspectModId() != null && !entry.suspectModId().isBlank()) { row.addProperty("suspect_mod_id", entry.suspectModId()); }
        if (entry.stallModId() != null && !entry.stallModId().isBlank()) {
            row.addProperty("stall_mod_id", entry.stallModId());
        }
        if (entry.ruleId() != null && !entry.ruleId().isBlank()) {
            row.addProperty("rule_id", entry.ruleId());
        }
        if (entry.ruleSummary() != null && !entry.ruleSummary().isBlank()) {
            row.addProperty("rule_summary", entry.ruleSummary());
        }
        if (entry.ticking() != null && entry.ticking().size() > 0) {
            // Where the crash happened: the same small object the report path keeps (a name only for a player;
            // the Desk shows it by design, see rulebook ticking-player).
            row.add("ticking", entry.ticking().deepCopy());
        }
        if (entry.exception() != null && !entry.exception().isBlank()) {
            row.addProperty("exception", entry.exception());
        }
        if (entry.plainEnglish() != null && !entry.plainEnglish().isBlank()) {
            row.addProperty("plain_english", entry.plainEnglish());
        }
        if (entry.likelyCause() != null && !entry.likelyCause().isBlank()) {
            row.addProperty("likely_cause", entry.likelyCause());
        }
        if (entry.confidence() != null && !entry.confidence().isBlank()) {
            row.addProperty("confidence", entry.confidence());
        }
        if (entry.manualReview() != null) {
            row.addProperty("manual_review", entry.manualReview());
        }
        if (entry.fixHints() != null && entry.fixHints().size() > 0) { row.add("fix_hints", entry.fixHints().deepCopy()); }
        entry.writeLiveExtras(row);
        return row;
    }

    /** The scorecard already in the cache, or null. */
    static JsonObject priorScorecard(JsonObject cache) {
        return cache.has(OpsCacheSchema.SCORECARD) && cache.get(OpsCacheSchema.SCORECARD).isJsonObject()
                ? cache.getAsJsonObject(OpsCacheSchema.SCORECARD)
                : null;
    }

    static final String[] SCORECARD_PERFORMANCE_KEYS = {
        "sample_minutes_24h", "low_tps_minutes_24h", "low_tps_minutes_7d", "mspt_p95_24h", "mspt_jitter_max_24h"
    };

    /**
     * The performance numbers of the last 24 hours and 7 days. When the rollup rows are not read yet (the Server
     * thread, a cold cache) a zero would be written and kept, so the numbers of the {@code prior} scorecard stay,
     * and with none the block carries only {@link OpsCacheSchema#ROLLUPS_PENDING}: "not read yet", which the status
     * reads as unknown, not as "no history". The marker is short-lived: any later write that can read the rollups
     * replaces the whole block. It can outlast a boot only when every later write runs on the Server thread with a
     * cold cache, or when {@code OPS_LOG_SCAN_SEC=0} stops the periodic scan; the ops-log path rebuilds it too.
     */
    static JsonObject buildScorecardBlock(Path rollupsPath, JsonObject prior) {
        JsonObject scorecard = new JsonObject();
        dev.mcstatus.watchtower.core.live.RollupSource source = StorageHandles.rollupSource(rollupsPath);
        boolean ready24 = source.rollupsReady(24);
        boolean ready7d = source.rollupsReady(24 * 7); // both asked: one flag for the whole store, so only the first starts a read
        if (!ready24 || !ready7d) {
            if (prior != null) {
                for (String key : SCORECARD_PERFORMANCE_KEYS) {
                    if (prior.has(key) && !prior.get(key).isJsonNull()) {
                        scorecard.add(key, prior.get(key).deepCopy());
                    }
                }
            }
            if (scorecard.size() == 0) {
                // Nothing known yet: the status must not read this as "no history" (a server with history is not empty).
                scorecard.addProperty(OpsCacheSchema.ROLLUPS_PENDING, true);
            }
            return scorecard;
        }
        JsonObject s24 = source.rollupSummary(24);
        // The sample count lets the status tell "no rollup yet" from "a quiet day" without reading the rollup file.
        scorecard.addProperty("sample_minutes_24h", s24.has("sample_minutes") ? s24.get("sample_minutes").getAsInt() : 0);
        JsonObject s7d = source.rollupSummary(24 * 7);
        if (s24.has("low_tps_minutes")) {
            scorecard.addProperty("low_tps_minutes_24h", s24.get("low_tps_minutes").getAsInt());
        }
        if (s7d.has("low_tps_minutes")) {
            scorecard.addProperty("low_tps_minutes_7d", s7d.get("low_tps_minutes").getAsInt());
        }
        if (s24.has("mspt_p95")) {
            scorecard.addProperty("mspt_p95_24h", s24.get("mspt_p95").getAsDouble());
        }
        if (s24.has("mspt_jitter_max_24h")) {
            scorecard.addProperty("mspt_jitter_max_24h", s24.get("mspt_jitter_max_24h").getAsDouble());
        }
        return scorecard;
    }

    static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    static String bareFile(String file) {
        if (file.startsWith("crash-reports/")) {
            return file.substring("crash-reports/".length());
        }
        return file;
    }
}
