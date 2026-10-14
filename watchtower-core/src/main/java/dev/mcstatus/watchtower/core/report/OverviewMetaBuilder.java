package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupStatusResolver;
import dev.mcstatus.watchtower.core.analyze.DiskNudgeEvaluator;
import dev.mcstatus.watchtower.core.analyze.PerformanceBaselineTracker;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.analyze.RestartHygieneAdvisor;
import dev.mcstatus.watchtower.core.analyze.SafeRestartAdvisor;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;
import dev.mcstatus.watchtower.core.collect.SparkCollector;
import dev.mcstatus.watchtower.core.collect.SparkProfileBuilder;
import dev.mcstatus.watchtower.core.collect.UptimeSummaryBuilder;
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
            JsonObject liveLatest) {
        double tpsWarn = config.tpsWarn();
        double msptWarn = config.msptWarn();
        JsonObject optional = facts != null && facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional") : null;
        JsonObject systemBasics = facts != null && facts.has("system") && facts.get("system").isJsonObject()
                ? facts.getAsJsonObject("system") : null;
        JsonObject scorecard = ScorecardBuilder.build(
                facts, opsCache, rollupsPath, tpsWarn, msptWarn, lowTpsThreshold);
        meta.add("scorecard", scorecard);
        if (config.l1RollupEnabled()) {
            try {
                int hours = PerformanceInsightEngine.windowToHours("7d");
                List<JsonObject> rows = MetricsStores.rollupsAt(rollupsPath).rollupsForHours(hours);
                if (rows.size() >= 60) {
                    JsonObject insights = PerformanceInsightEngine.analyze(
                            rows, "7d", config.msptWarn(), config.tpsWarn());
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
                                baseline, rows, config.baselineRegressionThresholdPct(), modsInv);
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
        if (crashes.has("latest_label")) {
            JsonObject tldr = new JsonObject();
            tldr.addProperty("label", crashes.get("latest_label").getAsString());
            if (crashes.has("latest_file")) {
                tldr.addProperty("file", crashes.get("latest_file").getAsString());
            }
            if (crashes.has("latest_at")) {
                tldr.addProperty("at", crashes.get("latest_at").getAsString());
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
                var collected = SparkCollector.collect(config.serverDir(), config);
                if (collected.isPresent()) {
                    JsonObject diskProfile = SparkProfileBuilder.build(
                            collected.get(), config.serverDir(), config);
                    if (diskProfile != null
                            && diskProfile.has("fresh")
                            && diskProfile.get("fresh").getAsBoolean()) {
                        JsonObject sparkTldr = sparkTldrFromProfile(diskProfile);
                        if (sparkTldr != null) {
                            meta.add("spark_tldr", sparkTldr);
                        }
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
            if (backupsLive.has("scanned_at")) {
                meta.addProperty("backups_scanned_at", backupsLive.get("scanned_at").getAsString());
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
            if (activity.has(OpsCacheSchema.ACTIVITY_SCANNED_AT)) {
                meta.addProperty("activity_scanned_at", activity.get(OpsCacheSchema.ACTIVITY_SCANNED_AT).getAsString());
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

        attachSafeRestart(meta, opsCache, optional, systemBasics, config, liveLatest);
        attachRestartHygiene(meta, rollupsPath, systemBasics, config, liveLatest);
    }

    private static void attachRestartHygiene(
            JsonObject meta,
            Path rollupsPath,
            JsonObject systemBasics,
            ReportConfig config,
            JsonObject liveLatest) {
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
                List<JsonObject> rows = MetricsStores.rollupsAt(rollupsPath).rollupsForHours(hours);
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
                input.add("current_stats", PerformanceInsightEngine.buildRamSizingStats(current));
                input.add("prior_stats", PerformanceInsightEngine.buildRamSizingStats(prior));
                input.add("hour_of_week", PerformanceInsightEngine.buildHourOfWeek(rows));
            }

            meta.add("restart_hygiene", RestartHygieneAdvisor.evaluate(input));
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
            JsonObject liveLatest) {
        try {
            JsonObject input = new JsonObject();
            input.addProperty("backup_warn_days", config.backupWarnDays());
            input.addProperty("disk_warn_pct", config.diskWarnPct());
            input.addProperty("lookback_hours", config.lookbackHours());
            input.addProperty("backup_tracking_enabled", config.backupTrackingEnabled());

            if (optional != null) {
                if (optional.has("last_backup") && optional.get("last_backup").isJsonObject()) {
                    input.add("last_backup", optional.getAsJsonObject("last_backup").deepCopy());
                }
                if (optional.has("backup_external") && optional.get("backup_external").isJsonObject()) {
                    input.add("backup_external", optional.getAsJsonObject("backup_external").deepCopy());
                }
                if (optional.has("chunky_pregen") && optional.get("chunky_pregen").isJsonObject()) {
                    input.add("chunky_pregen", optional.getAsJsonObject("chunky_pregen").deepCopy());
                }
                if (optional.has("dh_pregen") && optional.get("dh_pregen").isJsonObject()) {
                    input.add("dh_pregen", optional.getAsJsonObject("dh_pregen").deepCopy());
                }
            }
            if (opsCache != null) {
                if (opsCache.has(OpsCacheSchema.BACKUPS_LIVE) && opsCache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                    input.add("backups_live", opsCache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).deepCopy());
                }
                if (opsCache.has(OpsCacheSchema.BACKUP_EXTERNAL)
                        && opsCache.get(OpsCacheSchema.BACKUP_EXTERNAL).isJsonObject()) {
                    input.add("backup_external", opsCache.getAsJsonObject(OpsCacheSchema.BACKUP_EXTERNAL).deepCopy());
                }
            }
            if (meta.has("disk_nudge") && meta.get("disk_nudge").isJsonObject()) {
                input.add("disk_nudge", meta.getAsJsonObject("disk_nudge").deepCopy());
            }
            if (meta.has("scorecard") && meta.get("scorecard").isJsonObject()) {
                JsonObject sc = meta.getAsJsonObject("scorecard");
                if (sc.has("grade")) {
                    input.addProperty("scorecard_grade", sc.get("grade").getAsString());
                }
                if (sc.has("crashes") && sc.get("crashes").isJsonObject()) {
                    input.add("crashes", sc.getAsJsonObject("crashes").deepCopy());
                }
            }

            if (liveLatest != null) {
                if (liveLatest.has("players_online") && !liveLatest.get("players_online").isJsonNull()) {
                    input.addProperty("players_online", liveLatest.get("players_online").getAsInt());
                }
                if (liveLatest.has("disk_use_pct") && !liveLatest.get("disk_use_pct").isJsonNull()) {
                    input.addProperty("disk_use_pct", liveLatest.get("disk_use_pct").getAsDouble());
                }
                if (liveLatest.has("chunky_pregen") && liveLatest.get("chunky_pregen").isJsonObject()) {
                    input.add("chunky_pregen", liveLatest.getAsJsonObject("chunky_pregen").deepCopy());
                }
                if (liveLatest.has("dh_pregen") && liveLatest.get("dh_pregen").isJsonObject()) {
                    input.add("dh_pregen", liveLatest.getAsJsonObject("dh_pregen").deepCopy());
                }
            }

            if (!input.has("disk_use_pct") && systemBasics != null
                    && systemBasics.has("disk_use_pct") && !systemBasics.get("disk_use_pct").isJsonNull()) {
                input.addProperty("disk_use_pct", systemBasics.get("disk_use_pct").getAsDouble());
            }

            if (meta.has("safe_restart") && meta.get("safe_restart").isJsonObject()) {
                input.add("previous", meta.getAsJsonObject("safe_restart").deepCopy());
            }

            meta.add("safe_restart", SafeRestartAdvisor.evaluate(input));
        } catch (Exception ignored) {
            // Non-fatal: Overview card hides when absent
        }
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
            Path latestFacts = ReportArtifactFinder.findLatestFacts(reportDir);
            if (latestFacts == null) {
                // No legacy BAU facts: neutral for schedule Off — do not force stale / "run a report" homework.
                // Scan/support freshness (ops_cache_updated_at, last_support_compose_at) is layered on by the HTTP handler.
                meta.addProperty("stale", false);
                return;
            }
            Instant mtime = Files.getLastModifiedTime(latestFacts).toInstant();
            ZonedDateTime at = mtime.atZone(ZoneId.systemDefault());
            meta.addProperty("last_report_at", at.toString());
            double ageHours = Duration.between(mtime, Instant.now()).toMinutes() / 60.0;
            meta.addProperty("age_hours", Math.round(ageHours * 10.0) / 10.0);
            meta.addProperty("stale", ageHours >= STALE_HOURS);
            meta.addProperty("last_report_file", latestFacts.getFileName().toString());
        } catch (IOException ignored) {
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
}
