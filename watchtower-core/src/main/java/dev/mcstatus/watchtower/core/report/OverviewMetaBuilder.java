package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.analyze.BackupStatusResolver;
import dev.mcstatus.watchtower.core.analyze.DiskNudgeEvaluator;
import dev.mcstatus.watchtower.core.analyze.PerformanceBaselineTracker;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.analyze.RestartHygieneAdvisor;
import dev.mcstatus.watchtower.core.analyze.SafeRestartAdvisor;
import dev.mcstatus.watchtower.core.analyze.SafeRestartInputs;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector;
import dev.mcstatus.watchtower.core.collect.SparkResultCache;
import dev.mcstatus.watchtower.core.collect.log.UptimeSummaryBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.update.ReleaseVersionChecker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds Overview metadata for dashboard freshness, uptime, nudges, and environment context.
 */
public final class OverviewMetaBuilder {

    private static final double STALE_HOURS = 24.0;

    private OverviewMetaBuilder() {
    }

    public static JsonObject build(
            Path reportDir,
            Path serverDir,
            String panelId,
            JsonObject systemBasics,
            JsonObject optional,
            String modVersion,
            ReportConfig config
    ) {
        JsonObject meta = new JsonObject();
        applyReportFreshness(meta, reportDir);
        meta.add("uptime", UptimeSummaryBuilder.build(serverDir, systemBasics));

        JsonObject lastBackup = optional != null && optional.has("last_backup") && optional.get("last_backup").isJsonObject()
                ? optional.getAsJsonObject("last_backup")
                : null;
        JsonObject backupExternal = optional != null && optional.has("backup_external") && optional.get("backup_external").isJsonObject()
                ? optional.getAsJsonObject("backup_external")
                : null;
        Double diskFreeGb = systemBasics != null && systemBasics.has("disk_free_gb") && !systemBasics.get("disk_free_gb").isJsonNull()
                ? systemBasics.get("disk_free_gb").getAsDouble()
                : null;
        meta.add("disk_nudge", DiskNudgeEvaluator.evaluateDisk(diskFreeGb, lastBackup));
        meta.add("backup_nudge", DiskNudgeEvaluator.evaluateBackup(
                lastBackup, backupExternal, config.backupWarnDays(), config.backupTrackingEnabled()));

        JsonObject environment = HostEnvironmentDetector.detect(panelId, systemBasics);
        meta.add("environment", environment);

        meta.addProperty("version", modVersion != null ? modVersion : "unknown");
        meta.add("update_check", buildUpdateCheck(modVersion, config.updateCheck()));
        return meta;
    }

    /**
     * The fast crash scan writes no per-row review flag, so the scorecard cannot tell which crash is the newest
     * one still waiting. Read the review map and set the newest unreviewed crash's time, file and label on the
     * scorecard's crash block, so the restart card and the crash teaser agree with the count. With no review
     * map or no scanned rows the scorecard is left as it is.
     */
    private static void nameNewestUnreviewedCrash(JsonObject scorecard, JsonObject opsCache, Path statePath) {
        if (statePath == null || scorecard == null || opsCache == null
                || !scorecard.has("crashes") || !scorecard.get("crashes").isJsonObject()
                || !opsCache.has(OpsCacheSchema.CRASHES) || !opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            return;
        }
        JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
        if (!block.has(OpsCacheSchema.CRASHES_ENTRIES) || !block.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
            return;
        }
        JsonObject acks;
        try {
            acks = StateManager.getAcknowledgedCrashes(statePath);
        } catch (IOException | RuntimeException e) {
            // A broken state store must not take the overview down; the scorecard keeps the newest-overall crash.
            java.util.logging.Logger.getLogger(OverviewMetaBuilder.class.getName())
                    .warning("Could not read crash review state to name the newest unreviewed crash: " + e);
            return;
        }
        JsonObject best = null;
        long bestAt = Long.MIN_VALUE;
        for (com.google.gson.JsonElement el : block.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String file = row.has(OpsCacheSchema.ENTRY_FILE) && !row.get(OpsCacheSchema.ENTRY_FILE).isJsonNull()
                    ? row.get(OpsCacheSchema.ENTRY_FILE).getAsString() : "";
            if (file.isBlank() || dev.mcstatus.watchtower.core.status.CrashReviewProjection.reviewed(acks, file)) {
                continue;
            }
            long at = mtimeOf(row);
            if (best == null || at > bestAt) {
                best = row;
                bestAt = at;
            }
        }
        JsonObject crashes = scorecard.getAsJsonObject("crashes");
        crashes.remove("latest_unreviewed_at");
        crashes.remove("latest_unreviewed_file");
        crashes.remove("latest_unreviewed_label");
        if (best == null) {
            return;
        }
        // File, label and time all come from this one crash. A crash with no label is named by its file.
        // Same format as /api/crashes: UTC with Z. A millisecond mtime is read as milliseconds.
        if (bestAt > 0) {
            long seconds = bestAt > dev.mcstatus.watchtower.core.util.TimeParse.MILLIS_FLOOR ? bestAt / 1000L : bestAt;
            crashes.addProperty("latest_unreviewed_at", java.time.Instant.ofEpochSecond(seconds).toString());
        }
        String bestFile = best.get(OpsCacheSchema.ENTRY_FILE).getAsString();
        crashes.addProperty("latest_unreviewed_file", bestFile);
        String label = bestFile;
        for (String key : new String[] {OpsCacheSchema.ENTRY_DISPLAY_LABEL, "plain_english", "summary", "exception"}) {
            if (best.has(key) && !best.get(key).isJsonNull() && !best.get(key).getAsString().isBlank()) {
                label = best.get(key).getAsString();
                break;
            }
        }
        crashes.addProperty("latest_unreviewed_label", label);
    }

    /** The MSPT warn line (limit.band.mspt.danger): conf first, then the live book. Falls back to the report config. */
    public static double msptBand(LimitResolver limits, ReportConfig config) {
        double v = limits == null ? Double.NaN : limits.value("limit.band.mspt.danger");
        return Double.isNaN(v) ? config.msptWarn() : v;
    }

    /** The TPS warn line (limit.band.tps.warn): conf first, then the live book. Falls back to the report config. */
    public static double tpsBand(LimitResolver limits, ReportConfig config) {
        double v = limits == null ? Double.NaN : limits.value("limit.band.tps.warn");
        return Double.isNaN(v) ? config.tpsWarn() : v;
    }

    /** The baseline regression percent: conf first, then the book (limit.baseline.regression_pct). */
    public static double baselineRegressionPct(LimitResolver limits) {
        return limits.value("limit.baseline.regression_pct");
    }

    /**
     * A meta answer a cache kept, brought up to the stored status block as it is now: the same block the Issues peek
     * and the status route read. Status and scorecard grade then agree and are never older than those readers.
     * With no stored block the answer comes back as it was. The input is not changed, but the returned object shares
     * its other members with the cached answer: do not mutate it.
     */
    public static JsonObject withCurrentStatus(JsonObject meta, JsonObject storedStatus) {
        if (meta == null || storedStatus == null) {
            return meta;
        }
        JsonObject status = storedStatus.deepCopy();
        JsonObject out = new JsonObject();
        for (String key : meta.keySet()) {
            out.add(key, meta.get(key));
        }
        out.add("status", status);
        if (meta.has("scorecard") && meta.get("scorecard").isJsonObject()) {
            JsonObject scorecard = meta.getAsJsonObject("scorecard").deepCopy();
            adoptStatus(scorecard, status);
            out.add("scorecard", scorecard);
        }
        return out;
    }

    /** True when the stored status differs from the one in a cached answer in grade, crash counts or open issue counts. */
    public static boolean statusMoved(JsonObject meta, JsonObject storedStatus) {
        if (meta == null || storedStatus == null) {
            return false;
        }
        JsonObject cached = meta.has("status") && meta.get("status").isJsonObject() ? meta.getAsJsonObject("status") : null;
        if (cached == null) {
            return true;
        }
        for (String key : new String[] {"grade", "unreviewed_crashes", "unreviewed_crash_groups", "open_issue_count",
                "needs_you_count", "issues_badge_count"}) {
            if (!sameField(cached, storedStatus, key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameField(JsonObject a, JsonObject b, String key) {
        String x = a.has(key) && !a.get(key).isJsonNull() ? a.get(key).getAsString() : "";
        String y = b.has(key) && !b.get(key).isJsonNull() ? b.get(key).getAsString() : "";
        return x.equals(y);
    }

    /** The scorecard takes the stored status block's grade, word and reasons, when the document has one. */
    public static void adoptStoredStatus(JsonObject scorecard, JsonObject opsCache) {
        if (scorecard != null && opsCache != null && opsCache.has(OpsCacheSchema.STATUS)
                && opsCache.get(OpsCacheSchema.STATUS).isJsonObject()) {
            adoptStatus(scorecard, opsCache.getAsJsonObject(OpsCacheSchema.STATUS));
        }
    }

    /** The scorecard shows the status block's grade, word and reasons: one projection, not two. */
    private static void adoptStatus(JsonObject scorecard, JsonObject status) {
        for (String key : new String[] {"grade", "grade_word"}) {
            if (status.has(key) && !status.get(key).isJsonNull()) {
                scorecard.add(key, status.get(key).deepCopy());
            }
        }
        if (status.has("reasons") && status.get("reasons").isJsonArray()) {
            scorecard.add("grade_reasons", status.getAsJsonArray("reasons").deepCopy());
        }
    }

    /** Low-TPS minutes in 24h that turn the scorecard degraded (limit.scorecard.low_tps_minutes_24h). */
    public static int scorecardLowTpsMinutes(LimitResolver limits) {
        return (int) limits.value("limit.scorecard.low_tps_minutes_24h");
    }

    public static void applyOpsMeta(
            JsonObject meta,
            JsonObject facts,
            JsonObject opsCache,
            Path rollupsPath,
            Path statePath,
            ReportConfig config,
            int lowTpsThreshold,
            boolean opsPollActive,
            boolean opsLogScanActive,
            boolean backupPollActive,
            JsonObject liveLatest,
            LimitResolver limits) {
        double tpsWarn = tpsBand(limits, config);
        double msptWarn = msptBand(limits, config);
        JsonObject optional = facts != null && facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional") : null;
        JsonObject systemBasics = facts != null && facts.has("system") && facts.get("system").isJsonObject()
                ? facts.getAsJsonObject("system") : null;
        JsonObject scorecard = ScorecardBuilder.build(
                opsCache, rollupsPath, tpsWarn, msptWarn, lowTpsThreshold);
        nameNewestUnreviewedCrash(scorecard, opsCache, statePath);
        meta.add("scorecard", scorecard);
        // The stored status block, or one worked out now for an old cache; nothing is written back (R46).
        JsonObject statusBlock = StatusStamp.readOrCompute(opsCache, facts,
                limits == null ? StatusLimits.live() : StatusLimits.of(limits), Instant.now());
        meta.add("status", statusBlock);
        adoptStatus(scorecard, statusBlock);
        if (config.l1RollupEnabled()) {
            try {
                int hours = PerformanceInsightEngine.windowToHours("7d");
                List<JsonObject> rows = StorageHandles.rollupSource(rollupsPath).rollupsForHours(hours);
                if (rows.size() >= 60) {
                    // The report's meta is the running server's, so the insight rules see its scope (R15b 5.9).
                    JsonObject serverMeta = facts != null && facts.has("meta") && facts.get("meta").isJsonObject()
                            ? facts.getAsJsonObject("meta") : null;
                    JsonObject insights = PerformanceInsightEngine.analyze(
                            rows, "7d", msptWarn, tpsWarn, Instant.now(), limits, serverMeta);
                    if (insights.has("insights") && !insights.getAsJsonArray("insights").isEmpty()) {
                        JsonObject top = insights.getAsJsonArray("insights").get(0).getAsJsonObject();
                        JsonObject tldr = new JsonObject();
                        if (top.has("title")) {
                            tldr.addProperty("label", top.get("title").getAsString());
                        }
                        if (top.has("detail")) {
                            tldr.addProperty("detail", top.get("detail").getAsString());
                        }
                        tldr.addProperty("window", "7d");
                        meta.add("performance_insights_tldr", tldr);
                    }
                }
                // Prefer baseline regression teaser when active (1.1.2)
                try {
                    JsonObject baseline = PerformanceBaselineTracker.getBaseline(statePath);
                    if (baseline != null && !rows.isEmpty()) {
                        JsonObject modsInv = opsCache.has(OpsCacheSchema.MODS_INVENTORY)
                                && opsCache.get(OpsCacheSchema.MODS_INVENTORY).isJsonObject()
                                ? opsCache.getAsJsonObject(OpsCacheSchema.MODS_INVENTORY) : null;
                        JsonObject eval = PerformanceBaselineTracker.evaluate(
                                baseline, rows, baselineRegressionPct(limits), modsInv);
                        if (eval.has("active") && eval.get("active").getAsBoolean()) {
                            JsonObject baseTldr = new JsonObject();
                            if (eval.has("label")) {
                                baseTldr.addProperty("label", eval.get("label").getAsString());
                            }
                            if (eval.has("detail")) {
                                baseTldr.addProperty("detail", eval.get("detail").getAsString());
                            }
                            baseTldr.addProperty("window", "7d");
                            baseTldr.addProperty("kind", "baseline_regression");
                            meta.add("baseline_regression_tldr", baseTldr);
                            meta.add("performance_insights_tldr", baseTldr);
                        }
                    }
                } catch (Exception ignoredBaseline) {
                }
            } catch (Exception ignored) {
            }
        }
        JsonObject crashes = scorecard.has("crashes") ? scorecard.getAsJsonObject("crashes") : new JsonObject();
        // While crashes wait for review, the teaser names the newest one that waits (file, label and time from
        // that one crash), even when the newest crash overall has no label.
        boolean waiting = crashes.has("unreviewed") && crashes.get("unreviewed").getAsInt() > 0
                && crashes.has("latest_unreviewed_file");
        if (waiting || crashes.has("latest_label")) {
            JsonObject tldr = new JsonObject();
            if (waiting) {
                String file = crashes.get("latest_unreviewed_file").getAsString();
                tldr.addProperty("label", crashes.has("latest_unreviewed_label")
                        ? crashes.get("latest_unreviewed_label").getAsString() : file);
                tldr.addProperty("file", file);
                if (crashes.has("latest_unreviewed_at")) {
                    tldr.addProperty("at", crashes.get("latest_unreviewed_at").getAsString());
                }
            } else {
                tldr.addProperty("label", crashes.get("latest_label").getAsString());
                if (crashes.has("latest_file")) {
                    tldr.addProperty("file", crashes.get("latest_file").getAsString());
                }
                if (crashes.has("latest_at")) {
                    tldr.addProperty("at", crashes.get("latest_at").getAsString());
                }
            }
            if (crashes.has("unreviewed")) {
                tldr.addProperty("unreviewed", crashes.get("unreviewed").getAsInt());
            }
            meta.add("crash_tldr", tldr);
        }
        if (opsCache.has(OpsCacheSchema.LAG_ISSUES)) {
            JsonObject lagIssues = opsCache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES);
            if (lagIssues.has(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT)
                    && lagIssues.get(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT).getAsInt() > 0
                    && lagIssues.has(OpsCacheSchema.LAG_ISSUES_ENTRIES)
                    && !lagIssues.getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES).isEmpty()) {
                JsonObject latest = lagIssues.getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES).get(0).getAsJsonObject();
                JsonObject lagTldr = new JsonObject();
                if (latest.has("title")) {
                    lagTldr.addProperty("label", latest.get("title").getAsString());
                }
                if (latest.has("narrative")) {
                    lagTldr.addProperty("narrative", latest.get("narrative").getAsString());
                }
                if (latest.has("incident_id")) {
                    lagTldr.addProperty("incident_id", latest.get("incident_id").getAsString());
                }
                if (latest.has("severity")) {
                    lagTldr.addProperty("severity", latest.get("severity").getAsString());
                }
                String startedAt = latest.has("started_at") ? latest.get("started_at").getAsString()
                        : latest.has("time") ? latest.get("time").getAsString() : null;
                if (startedAt != null && !startedAt.isBlank()) {
                    lagTldr.addProperty("started_at", startedAt);
                }
                meta.add("lag_tldr", lagTldr);
            }
        }
        if (optional != null && optional.has("spark_profile")) {
            JsonObject sparkProfile = optional.getAsJsonObject("spark_profile");
            if (sparkProfile.has("fresh") && sparkProfile.get("fresh").getAsBoolean()) {
                JsonObject sparkTldr = sparkTldrFromProfile(sparkProfile);
                if (sparkTldr != null) {
                    meta.add("spark_tldr", sparkTldr);
                }
            }
        }
        // Continuous path: fresh on-disk / auto-capture Spark without a report embed
        if (!meta.has("spark_tldr") && config.sparkEnabled()) {
            try {
                // Built once per profile file, limits and book; later polls read the cached profile.
                JsonObject diskProfile = SparkResultCache.shared().profile(config.serverDir(), config, limits);
                if (diskProfile != null
                        && diskProfile.has("fresh")
                        && diskProfile.get("fresh").getAsBoolean()) {
                    JsonObject sparkTldr = sparkTldrFromProfile(diskProfile);
                    if (sparkTldr != null) {
                        meta.add("spark_tldr", sparkTldr);
                    }
                }
            } catch (Exception | LinkageError ignored) {
                // optional Overview peek — never fail meta for Spark parse issues
            }
        }
        meta.addProperty("ops_poll_active", opsPollActive);
        meta.addProperty("ops_log_scan_active", opsLogScanActive);
        meta.addProperty("backup_poll_active", backupPollActive);
        if (opsCache.has(OpsCacheSchema.BACKUPS_LIVE)) {
            JsonObject backupsLive = opsCache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
            if (backupsLive.has(OpsCacheSchema.BACKUPS_LIVE_UPDATED_AT)) {
                meta.addProperty("backups_scanned_at", backupsLive.get(OpsCacheSchema.BACKUPS_LIVE_UPDATED_AT).getAsString());
            }
        }
        if (opsCache.has(OpsCacheSchema.LOG_STALE)) {
            JsonObject ls = opsCache.getAsJsonObject(OpsCacheSchema.LOG_STALE);
            if (ls.has("active") && ls.get("active").getAsBoolean()) {
                JsonObject tldr = new JsonObject();
                tldr.addProperty("active", true);
                if (ls.has("gap_minutes")) {
                    tldr.addProperty("gap_minutes", ls.get("gap_minutes").getAsDouble());
                }
                if (ls.has("last_mtime")) {
                    tldr.addProperty("last_mtime", ls.get("last_mtime").getAsString());
                }
                meta.add("log_stale_tldr", tldr);
            }
        }
        if (opsCache.has(OpsCacheSchema.ACTIVITY)) {
            JsonObject activity = opsCache.getAsJsonObject(OpsCacheSchema.ACTIVITY);
            if (activity.has(OpsCacheSchema.ACTIVITY_UPDATED_AT)) {
                meta.addProperty("activity_scanned_at", activity.get(OpsCacheSchema.ACTIVITY_UPDATED_AT).getAsString());
            }
        }
        if (opsCache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
            JsonObject modBlock = opsCache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
            if (modBlock.has(OpsCacheSchema.MOD_LOG_SCANNED_AT)) {
                meta.addProperty("mods_scanned_at", modBlock.get(OpsCacheSchema.MOD_LOG_SCANNED_AT).getAsString());
            }
        }
        if (opsCache.has(OpsCacheSchema.RUNNING_MODS)) {
            JsonObject rm = opsCache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_COUNT)) {
                meta.addProperty("running_mod_count", rm.get(OpsCacheSchema.RUNNING_MODS_COUNT).getAsInt());
            }
        }
        if (opsCache.has(OpsCacheSchema.MOD_ISSUES)) {
            JsonObject modIssues = opsCache.getAsJsonObject(OpsCacheSchema.MOD_ISSUES);
            if (modIssues.has(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT)
                    && modIssues.get(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT).getAsInt() > 0
                    && modIssues.has(OpsCacheSchema.MOD_ISSUES_ENTRIES)
                    && !modIssues.getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES).isEmpty()) {
                JsonObject latest = modIssues.getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES).get(0).getAsJsonObject();
                JsonObject modTldr = new JsonObject();
                if (latest.has("title")) {
                    modTldr.addProperty("label", latest.get("title").getAsString());
                }
                if (latest.has("mod_id")) {
                    modTldr.addProperty("mod_id", latest.get("mod_id").getAsString());
                }
                if (latest.has("severity")) {
                    modTldr.addProperty("severity", latest.get("severity").getAsString());
                }
                modTldr.addProperty("count", modIssues.get(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT).getAsInt());
                meta.add("mod_tldr", modTldr);
            }
        }
        if (opsCache.has(OpsCacheSchema.RIGHT_NOW)) {
            meta.add(OpsCacheSchema.RIGHT_NOW, opsCache.getAsJsonObject(OpsCacheSchema.RIGHT_NOW).deepCopy());
        }
        if (opsCache.has(OpsCacheSchema.MODS_INVENTORY)) {
            JsonObject inv = opsCache.getAsJsonObject(OpsCacheSchema.MODS_INVENTORY);
            if (inv.has("tldr")) {
                JsonObject tldr = new JsonObject();
                tldr.addProperty("label", inv.get("tldr").getAsString());
                if (inv.has("diff") && inv.getAsJsonObject("diff").has("added_count")) {
                    tldr.addProperty("added_count", inv.getAsJsonObject("diff").get("added_count").getAsInt());
                }
                if (inv.has("diff") && inv.getAsJsonObject("diff").has("removed_count")) {
                    tldr.addProperty("removed_count", inv.getAsJsonObject("diff").get("removed_count").getAsInt());
                }
                meta.add("mods_changed_tldr", tldr);
            }
        }
        if (opsCache.has(OpsCacheSchema.DISK_JUMP)) {
            JsonObject diskJump = opsCache.getAsJsonObject(OpsCacheSchema.DISK_JUMP);
            if (diskJump.has("active") && diskJump.get("active").getAsBoolean()) {
                JsonObject tldr = new JsonObject();
                tldr.addProperty("active", true);
                if (diskJump.has("message")) {
                    tldr.addProperty("label", diskJump.get("message").getAsString());
                }
                if (diskJump.has("delta_pct")) {
                    tldr.addProperty("delta_pct", diskJump.get("delta_pct").getAsDouble());
                }
                meta.add("disk_jump_tldr", tldr);
            }
        }
        if (opsCache.has(OpsCacheSchema.DISK_PROJECTION)
                && opsCache.get(OpsCacheSchema.DISK_PROJECTION).isJsonObject()) {
            JsonObject proj = opsCache.getAsJsonObject(OpsCacheSchema.DISK_PROJECTION);
            meta.add("disk_projection", proj.deepCopy());
            if ("filling".equals(proj.has("verdict") ? proj.get("verdict").getAsString() : "")
                    && proj.has("days_until_full")
                    && !proj.get("days_until_full").isJsonNull()
                    && proj.get("days_until_full").getAsDouble() <= config.diskFillWarnDays()) {
                JsonObject tldr = new JsonObject();
                tldr.addProperty("active", true);
                if (proj.has("message")) {
                    tldr.addProperty("label", proj.get("message").getAsString());
                }
                tldr.addProperty("days_until_full", proj.get("days_until_full").getAsDouble());
                if (proj.has("confidence")) {
                    tldr.addProperty("confidence", proj.get("confidence").getAsString());
                }
                meta.add("disk_projection_tldr", tldr);
            }
        }
        JsonObject lastBackup = optional != null && optional.has("last_backup") && optional.get("last_backup").isJsonObject()
                ? optional.getAsJsonObject("last_backup") : null;
        JsonObject backupExternal = opsCache.has(OpsCacheSchema.BACKUP_EXTERNAL)
                ? opsCache.getAsJsonObject(OpsCacheSchema.BACKUP_EXTERNAL)
                : (optional != null && optional.has("backup_external") && optional.get("backup_external").isJsonObject()
                ? optional.getAsJsonObject("backup_external") : null);
        boolean localConfigured = config.hasBackupDirs();
        boolean externalConfigured = backupExternal != null && backupExternal.has("configured")
                && backupExternal.get("configured").getAsBoolean();
        BackupStatusResolver.Resolved backupResolved = BackupStatusResolver.resolve(
                lastBackup, backupExternal, localConfigured, externalConfigured, config.backupSuppressLocalMissing());
        meta.addProperty("backup_mode", BackupStatusResolver.modeId(backupResolved.mode()));
        meta.add("backup_nudge", dev.mcstatus.watchtower.core.analyze.DiskNudgeEvaluator.evaluateBackup(
                lastBackup, backupExternal, config.backupWarnDays(), config.backupTrackingEnabled()));
        if (externalConfigured && backupExternal != null) {
            JsonObject extTldr = new JsonObject();
            String status = backupExternal.has("status") ? backupExternal.get("status").getAsString() : "unknown";
            if (backupExternal.has("source")) {
                extTldr.addProperty("source", backupExternal.get("source").getAsString());
            }
            if (backupExternal.has("age_hours")) {
                extTldr.addProperty("age_hours", backupExternal.get("age_hours").getAsDouble());
            }
            if (backupExternal.has("stale")) {
                extTldr.addProperty("stale", backupExternal.get("stale").getAsBoolean());
            }
            extTldr.addProperty("status", status);
            boolean stale = backupExternal.has("stale") && backupExternal.get("stale").getAsBoolean();
            if ("success".equals(status) && !stale) {
                extTldr.addProperty("label", "External backup OK");
            } else if ("stale".equals(status) || stale) {
                extTldr.addProperty("label", "External backup stale");
            } else if ("missing".equals(status)) {
                extTldr.addProperty("label", "External backup missing");
            } else if ("running".equals(status)) {
                extTldr.addProperty("label", "External backup running");
            }
            meta.add("backup_external_tldr", extTldr);
        }

        attachSafeRestart(meta, opsCache, optional, systemBasics, config, liveLatest, limits);
        attachRestartHygiene(meta, rollupsPath, systemBasics, config, liveLatest, limits);
    }

    private static void attachRestartHygiene(
            JsonObject meta,
            Path rollupsPath,
            JsonObject systemBasics,
            ReportConfig config,
            JsonObject liveLatest,
            LimitResolver limits) {
        try {
            JsonObject input = new JsonObject();
            input.addProperty("enabled", config.restartHygieneEnabled());
            Instant now = Instant.now();
            input.addProperty("now", now.toString());

            Double uptimeSec = null;
            if (liveLatest != null
                    && liveLatest.has("java_uptime_sec")
                    && !liveLatest.get("java_uptime_sec").isJsonNull()) {
                uptimeSec = liveLatest.get("java_uptime_sec").getAsDouble();
            }
            if (uptimeSec == null && systemBasics != null
                    && systemBasics.has("java_uptime_sec") && !systemBasics.get("java_uptime_sec").isJsonNull()) {
                uptimeSec = systemBasics.get("java_uptime_sec").getAsDouble();
            }
            if (uptimeSec != null) {
                input.addProperty("uptime_sec", uptimeSec);
            }

            if (config.l1RollupEnabled() && rollupsPath != null) {
                int hours = PerformanceInsightEngine.windowToHours("7d");
                List<JsonObject> rows = StorageHandles.rollupSource(rollupsPath).rollupsForHours(hours);
                long nowEpoch = now.getEpochSecond();
                long currentStart = nowEpoch - 12L * 3600L;
                long priorStart = nowEpoch - 24L * 3600L;
                List<JsonObject> current = new ArrayList<>();
                List<JsonObject> prior = new ArrayList<>();
                for (JsonObject row : rows) {
                    long epoch = PerformanceInsightEngine.rowEpochPublic(row);
                    if (epoch >= currentStart) {
                        current.add(row);
                    } else if (epoch >= priorStart) {
                        prior.add(row);
                    }
                }
                input.add("current_stats", PerformanceInsightEngine.buildRamSizingStats(current, limits));
                input.add("prior_stats", PerformanceInsightEngine.buildRamSizingStats(prior, limits));
                input.add("hour_of_week", PerformanceInsightEngine.buildHourOfWeek(rows));
            }

            meta.add("restart_hygiene", RestartHygieneAdvisor.evaluate(input, limits));
        } catch (Exception ignored) {
            // Non-fatal: Overview hides inactive/missing advice
        }
    }

    private static void attachSafeRestart(
            JsonObject meta,
            JsonObject opsCache,
            JsonObject optional,
            JsonObject systemBasics,
            ReportConfig config,
            JsonObject liveLatest,
            LimitResolver limits) {
        try {
            JsonObject previous = meta.has("safe_restart") && meta.get("safe_restart").isJsonObject()
                    ? meta.getAsJsonObject("safe_restart") : null;
            JsonObject input = safeRestartInput(meta, opsCache, optional, systemBasics, config, liveLatest, previous);
            meta.add("safe_restart", SafeRestartAdvisor.evaluate(input, limits));
        } catch (Exception ignored) {
            // Non-fatal: Overview card hides when absent
        }
    }

    /**
     * What the Overview card hands the safe-restart advisor. {@code meta} must already hold the {@code status}
     * block and the {@code scorecard}; the health word, grade and unreviewed count come from the status block.
     * The facts card builds the same keys through {@link SafeRestartInputs#from}.
     */
    public static JsonObject safeRestartInput(
            JsonObject meta,
            JsonObject opsCache,
            JsonObject optional,
            JsonObject systemBasics,
            ReportConfig config,
            JsonObject liveLatest,
            JsonObject previous) {
        JsonObject statusBlock = meta.has("status") && meta.get("status").isJsonObject()
                ? meta.getAsJsonObject("status") : null;
        JsonObject scorecard = meta.has("scorecard") && meta.get("scorecard").isJsonObject()
                ? meta.getAsJsonObject("scorecard") : null;
        JsonObject diskNudge = meta.has("disk_nudge") && meta.get("disk_nudge").isJsonObject()
                ? meta.getAsJsonObject("disk_nudge") : null;
        Integer players = null;
        Double diskUse = null;
        if (liveLatest != null) {
            if (liveLatest.has("players_online") && !liveLatest.get("players_online").isJsonNull()) {
                players = liveLatest.get("players_online").getAsInt();
            }
            if (liveLatest.has("disk_use_pct") && !liveLatest.get("disk_use_pct").isJsonNull()) {
                diskUse = liveLatest.get("disk_use_pct").getAsDouble();
            }
        }
        if (diskUse == null && systemBasics != null
                && systemBasics.has("disk_use_pct") && !systemBasics.get("disk_use_pct").isJsonNull()) {
            diskUse = systemBasics.get("disk_use_pct").getAsDouble();
        }
        return SafeRestartInputs.from(new SafeRestartInputs.Parts(
                new SafeRestartInputs.Settings(config.backupWarnDays(), config.diskWarnPct(),
                        config.lookbackHours(), config.backupTrackingEnabled()),
                optional, opsCache, liveLatest, players, diskUse, diskNudge, statusBlock, scorecard,
                null, previous, null));
    }

    private static JsonObject sparkTldrFromProfile(JsonObject sparkProfile) {
        if (sparkProfile == null) {
            return null;
        }
        JsonObject sparkTldr = new JsonObject();
        if (sparkProfile.has("verdict") && sparkProfile.get("verdict").isJsonObject()) {
            JsonObject verdict = sparkProfile.getAsJsonObject("verdict");
            if (verdict.has("headline")) {
                sparkTldr.addProperty("label", verdict.get("headline").getAsString());
            }
            if (verdict.has("grade")) {
                sparkTldr.addProperty("grade", verdict.get("grade").getAsString());
            }
        }
        if (sparkProfile.has("mod_hints")
                && sparkProfile.get("mod_hints").isJsonArray()
                && !sparkProfile.getAsJsonArray("mod_hints").isEmpty()) {
            JsonObject top = sparkProfile.getAsJsonArray("mod_hints").get(0).getAsJsonObject();
            if (top.has("mod_id")) {
                sparkTldr.addProperty("mod_id", top.get("mod_id").getAsString());
            }
            if (top.has("pct")) {
                sparkTldr.addProperty("pct", top.get("pct").getAsDouble());
            }
        }
        if (sparkProfile.has("captured_at")) {
            sparkTldr.addProperty("captured_at", sparkProfile.get("captured_at").getAsString());
        }
        if (sparkProfile.has("source_path")) {
            sparkTldr.addProperty("source_path", sparkProfile.get("source_path").getAsString());
        }
        sparkTldr.addProperty("fresh", true);
        return sparkTldr.has("label") || sparkTldr.has("grade") || sparkTldr.has("mod_id")
                ? sparkTldr : null;
    }

    private static void applyReportFreshness(JsonObject meta, Path reportDir) {
        try {
            ReportStore reports = StorageHandles.reportStore(reportDir);
            List<ReportRef> listed = reports.listReports();
            if (listed.isEmpty()) {
                // No legacy BAU facts: neutral for schedule Off — do not force stale / "run a report" homework.
                // Scan/support freshness (ops_cache_updated_at, last_support_compose_at) is layered on by the HTTP handler.
                meta.addProperty("stale", false);
                return;
            }
            ReportRef latest = listed.get(0);
            Instant mtime = Instant.ofEpochMilli(latest.modifiedAtMs());
            ZonedDateTime at = mtime.atZone(ZoneId.systemDefault());
            meta.addProperty("last_report_at", at.toString());
            double ageHours = Duration.between(mtime, Instant.now()).toMinutes() / 60.0;
            meta.addProperty("age_hours", Math.round(ageHours * 10.0) / 10.0);
            meta.addProperty("stale", ageHours >= STALE_HOURS);
            meta.addProperty("last_report_file", latest.factsName());
        } catch (IOException ignored) {
            meta.addProperty("stale", false);
        } catch (IllegalStateException stopped) { // a stopped world (D34) reads as no report yet
            dev.mcstatus.watchtower.core.storage.StorageStoppedState.rethrowUnlessStopped(stopped);
            meta.addProperty("stale", false);
        }
    }

    private static JsonObject buildUpdateCheck(String modVersion, boolean enabled) {
        if (!enabled) {
            JsonObject placeholder = new JsonObject();
            placeholder.addProperty("enabled", false);
            placeholder.addProperty("current", modVersion != null ? modVersion : "unknown");
            placeholder.addProperty("update_available", false);
            return placeholder;
        }
        return ReleaseVersionChecker.check(modVersion, true);
    }

    /** The row's mtime in whole numbers, or 0 when it is missing or not a number. Never throws. */
    private static long mtimeOf(JsonObject row) {
        try {
            return row.has(OpsCacheSchema.ENTRY_MTIME) && !row.get(OpsCacheSchema.ENTRY_MTIME).isJsonNull()
                    ? row.get(OpsCacheSchema.ENTRY_MTIME).getAsLong() : 0L;
        } catch (RuntimeException e) {
            return 0L;
        }
    }
}
