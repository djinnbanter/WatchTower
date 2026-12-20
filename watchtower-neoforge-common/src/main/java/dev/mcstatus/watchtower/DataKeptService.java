package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryFiles;
import dev.mcstatus.watchtower.core.live.LiveRawWindow;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.issues.IssuePrune;
import dev.mcstatus.watchtower.core.report.ReportRetentionPolicy;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageUsage;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Summarizes every retained dataset in WatchTower, measures its current disk/store footprint,
 * and computes exact removal previews when an owner or admin lowers retention settings.
 */
public final class DataKeptService {

    private DataKeptService() {
    }

    /** Returns {@code { storage_engine, total_bytes, categories: [...] }} for Settings -&gt; Data kept. */
    public static JsonObject buildSummary(ServerContext serverContext) {
        Path serverDir = serverContext.serverDirectory();
        Path wtDir = WatchtowerFiles.root(serverDir);
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
        String engine = storageEngineName(serverDir);
        boolean sqlite = "sqlite".equals(engine);

        JsonObject ops = readOpsSafe(serverDir);
        JsonObject state = readStateSafe(serverDir);

        List<IssuesLiveRecord> issueRows = readIssueRecords(ops);
        long resolvedIssueCount = issueRows.stream()
                .filter(r -> IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(r.status()))
                .count();
        long issuesBytes = opsSectionBytes(ops, OpsCacheSchema.ISSUES_LIVE);

        JsonArray modHistoryEntries = ModHistoryStore.readEntries(state);
        long modHistoryBytes = ModHistoryStore.serializedBytes(state);

        JsonArray playerRows = readPlayerSessionRows(state);
        long playerBytes = sectionBytes(state, PlayerSessionStore.SECTION);

        List<AuditEvent> auditEvents = readAuditSafe(serverDir);
        long auditBytes = sqlite ? estimatedAuditBytes(auditEvents) : sizeOf(WatchtowerFiles.auditLog(serverDir));

        List<JsonObject> incidents = readIncidentsSafe(serverDir);
        long incidentBytes = sqlite ? estimatedJsonListBytes(incidents)
                : directoryJsonBytes(WatchtowerFiles.incidentsDir(serverDir));

        JsonArray digestHistory = readWeeklyDigestHistory(ops);
        long digestBytes = opsSectionBytes(ops, OpsCacheSchema.WEEKLY_DIGEST);

        ReportRetentionPolicy.SavedReportStats reportStats = ReportRetentionPolicy.measureSaved(wtDir);
        StorageUsage usage = StorageUsage.measure(wtDir, sqlite);

        long liveHistoryBytes = sqlite ? 0L : LiveHistoryFiles.totalBytes(serverDir);
        long rollupBytes = sqlite ? 0L : sizeOf(WatchtowerFiles.performanceRollups(serverDir));
        long liveRawBytes = sqlite && usage.databaseBytes() != null ? usage.databaseBytes() : 0L;

        int liveRawHours = rawInt(conf, ConfKeys.LIVE_RAW_HOURS);
        liveRawHours = sqlite ? LiveRawWindow.clampSqlite(liveRawHours) : LiveRawWindow.clampJson(liveRawHours);

        List<JsonObject> categories = new ArrayList<>();
        categories.add(category(
                "closed_issues",
                "Closed issues",
                "Issues that are fixed or closed, kept so you can look back. Open, reviewed and muted issues are never removed. Lower the days or the maximum and the oldest closed issues go.",
                "issue_keep_resolved_days", ConfKeys.ISSUE_KEEP_RESOLVED_DAYS.name(),
                clampInt(rawInt(conf, ConfKeys.ISSUE_KEEP_RESOLVED_DAYS), 0, 3650),
                0, 3650, true, "days",
                "issue_max_rows", ConfKeys.ISSUE_MAX_ROWS.name(),
                clampInt(rawInt(conf, ConfKeys.ISSUE_MAX_ROWS), 50, 5000),
                50, 5000, "rows",
                (int) resolvedIssueCount, issuesBytes,
                true, false, false));

        categories.add(category(
                "mod_history",
                "Mod history",
                "A log of every change to your mods folder, whether you made it or WatchTower did. Lower the days or the maximum and the oldest entries go.",
                "mod_history_days", ConfKeys.MOD_HISTORY_DAYS.name(),
                clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_DAYS), 0, 3650),
                0, 3650, true, "days",
                "mod_history_max_entries", ConfKeys.MOD_HISTORY_MAX_ENTRIES.name(),
                clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_MAX_ENTRIES), 10, 5000),
                10, 5000, "entries",
                modHistoryEntries.size(), modHistoryBytes,
                true, false, false));

        categories.add(category(
                "player_history",
                "Player sessions",
                "When each player joined and left. Lower the days or the maximum and the oldest sessions go.",
                "player_history_days", ConfKeys.PLAYER_HISTORY_DAYS.name(),
                PlayerSessionStore.resolveDays(conf.raw(ConfKeys.PLAYER_HISTORY_DAYS.name()).orElse(null), ignored -> {}),
                0, 365, true, "days",
                "player_history_max_rows", ConfKeys.PLAYER_HISTORY_MAX_ROWS.name(),
                clampInt(rawInt(conf, ConfKeys.PLAYER_HISTORY_MAX_ROWS), 100, 250000),
                100, 250000, "rows",
                playerRows.size(), playerBytes,
                true, false, false));

        categories.add(category(
                "live_history",
                "Live chart history",
                "Thinned-out TPS, memory and player charts, kept for longer than the full-detail window. Lower the hours and the older chart points go.",
                "live_retention_hours", ConfKeys.LIVE_RETENTION_HOURS.name(),
                clampInt(rawInt(conf, ConfKeys.LIVE_RETENTION_HOURS), 0, 8760),
                0, 8760, true, "hours",
                null, null, null, null, null, null,
                0, liveHistoryBytes,
                true, false, false));

        categories.add(category(
                "chart_rollups",
                "Hourly chart roll-ups",
                "One summary per hour, used for the trends in Insights. Lower the days and the older hours go.",
                "l1_retention_days", ConfKeys.L1_RETENTION_DAYS.name(),
                clampInt(rawInt(conf, ConfKeys.L1_RETENTION_DAYS), 0, 3650),
                0, 3650, true, "days",
                null, null, null, null, null, null,
                0, rollupBytes,
                true, false, false));

        categories.add(category(
                "live_raw",
                "Full-detail chart window",
                sqlite
                        ? "High-resolution live samples in SQLite. Change this under Settings -> Storage (owner, restart required)."
                        : "Fixed at 24 hours in JSON storage mode. Switch to SQLite under Settings -> Storage for longer full-detail windows.",
                "live_raw_hours", ConfKeys.LIVE_RAW_HOURS.name(),
                liveRawHours,
                24, sqlite ? 336 : 24, false, "hours",
                null, null, null, null, null, null,
                0, liveRawBytes,
                false, true, true));

        categories.add(category(
                "saved_reports",
                "Saved reports",
                "Saved report files (facts and brief) in the watchtower folder. Lower the days or the count and the oldest files are deleted; the popup after Save lists them.",
                "report_retention_days", ConfKeys.REPORT_RETENTION_DAYS.name(),
                clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_DAYS), 0, 3650),
                0, 3650, true, "days",
                "report_retention_count", ConfKeys.REPORT_RETENTION_COUNT.name(),
                clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_COUNT), 1, 500),
                1, 500, "reports",
                reportStats.count(), reportStats.bytes(),
                true, false, false));

        categories.add(category(
                "audit_log",
                "Audit log",
                "Who signed in, changed settings or updated mods. Lower the days or the maximum and the oldest entries go.",
                "audit_log_retention_days", ConfKeys.AUDIT_LOG_RETENTION_DAYS.name(),
                clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_RETENTION_DAYS), 0, 3650),
                0, 3650, true, "days",
                "audit_log_max_entries", ConfKeys.AUDIT_LOG_MAX_ENTRIES.name(),
                clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_MAX_ENTRIES), 100, 20000),
                100, 20000, "entries",
                auditEvents.size(), auditBytes,
                true, false, false));

        categories.add(category(
                "incidents",
                "Lag incidents",
                "Saved lag incidents, kept so you can see what happened during a spike. Lower the maximum and the oldest incidents go.",
                null, null, null, null, null, false, "days",
                "incident_max_files", ConfKeys.INCIDENT_MAX_FILES.name(),
                clampInt(rawInt(conf, ConfKeys.INCIDENT_MAX_FILES), 5, 500),
                5, 500, "incidents",
                incidents.size(), incidentBytes,
                true, false, false));

        categories.add(category(
                "weekly_digests",
                "Weekly digests",
                "The weekly summaries shown in Insights. Lower the maximum and the oldest weeks go.",
                null, null, null, null, null, false, "days",
                "weekly_digest_history_max", ConfKeys.WEEKLY_DIGEST_HISTORY_MAX.name(),
                clampInt(rawInt(conf, ConfKeys.WEEKLY_DIGEST_HISTORY_MAX), 1, 52),
                1, 52, "digests",
                digestHistory.size(), digestBytes,
                true, false, false));

        categories.add(category(
                "db_backups",
                "Pre-upgrade database backups",
                "Copies of the database made before an upgrade, so you can go back. Lower the number and the oldest copies are deleted; the popup after Save lists them.",
                null, null, null, null, null, false, "days",
                "storage_pre_migrate_backups_keep", ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP.name(),
                clampInt(rawInt(conf, ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP), 1, 20),
                1, 20, "backups",
                usage.preMigrateCount(), usage.preMigrateBytes(),
                true, false, false));

        long totalBytes = 0L;
        if (sqlite && usage.databaseBytes() != null) {
            totalBytes = usage.databaseBytes() + usage.backupBytes() + reportStats.bytes();
        } else {
            for (JsonObject c : categories) {
                totalBytes += c.get("bytes").getAsLong();
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("storage_engine", engine);
        out.addProperty("total_bytes", totalBytes);
        JsonArray arr = new JsonArray();
        for (JsonObject c : categories) {
            arr.add(c);
        }
        out.add("categories", arr);
        return out;
    }

    /** Returns {@code { total_remove, items: [{ id, label, remove_count, unit, message }] }}; saved reports and database backups also carry {@code names} (first 20, oldest first) and {@code names_more} before saving lowered settings. */
    public static JsonObject preview(ServerContext serverContext, JsonObject proposed) {
        Path serverDir = serverContext.serverDirectory();
        Path wtDir = WatchtowerFiles.root(serverDir);
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
        Instant now = Instant.now();

        JsonObject ops = readOpsSafe(serverDir);
        JsonObject state = readStateSafe(serverDir);
        List<JsonObject> items = new ArrayList<>();
        int totalRemove = 0;

        // 1. Closed issues
        int curIssueDays = clampInt(rawInt(conf, ConfKeys.ISSUE_KEEP_RESOLVED_DAYS), 0, 3650);
        int curIssueCap = clampInt(rawInt(conf, ConfKeys.ISSUE_MAX_ROWS), 50, 5000);
        int propIssueDays = readPropInt(proposed, "issueKeepResolvedDays", "issue_keep_resolved_days", curIssueDays, 0, 3650);
        int propIssueCap = readPropInt(proposed, "issueMaxRows", "issue_max_rows", curIssueCap, 50, 5000);
        if (isTightened(curIssueDays, propIssueDays) || propIssueCap < curIssueCap) {
            int drop = IssuePrune.countWouldRemove(readIssueRecords(ops), now, propIssueDays, propIssueCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("closed_issues", "Closed issues", drop, "rows",
                        removalMessage(drop, "closed issue", "closed issues", propIssueDays, "days")));
            }
        }

        // 2. Mod history
        int curModDays = clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_DAYS), 0, 3650);
        int curModCap = clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_MAX_ENTRIES), 10, 5000);
        int propModDays = readPropInt(proposed, "modHistoryDays", "mod_history_days", curModDays, 0, 3650);
        int propModCap = readPropInt(proposed, "modHistoryMaxEntries", "mod_history_max_entries", curModCap, 10, 5000);
        if (isTightened(curModDays, propModDays) || propModCap < curModCap) {
            int drop = ModHistoryStore.countWouldRemove(state, now, propModDays, propModCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("mod_history", "Mod history", drop, "entries",
                        removalMessage(drop, "mod history entry", "mod history entries", propModDays, "days")));
            }
        }

        // 3. Player history
        int curPlayerDays = PlayerSessionStore.resolveDays(conf.raw(ConfKeys.PLAYER_HISTORY_DAYS.name()).orElse(null), ignored -> {});
        int curPlayerCap = clampInt(rawInt(conf, ConfKeys.PLAYER_HISTORY_MAX_ROWS), 100, 250000);
        int propPlayerDays = readPropPlayerDays(proposed, curPlayerDays);
        int propPlayerCap = readPropInt(proposed, "playerHistoryMaxRows", "player_history_max_rows", curPlayerCap, 100, 250000);
        if (isTightened(curPlayerDays, propPlayerDays) || propPlayerCap < curPlayerCap) {
            int drop = PlayerSessionStore.countWouldRemove(state, now.getEpochSecond(), propPlayerDays, propPlayerCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("player_history", "Player sessions", drop, "rows",
                        removalMessage(drop, "player session", "player sessions", propPlayerDays, "days")));
            }
        }

        // 4. Saved reports
        int curRepDays = clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_DAYS), 0, 3650);
        int curRepCap = clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_COUNT), 1, 500);
        int propRepDays = readPropInt(proposed, "reportRetentionDays", "report_retention_days", curRepDays, 0, 3650);
        int propRepCap = readPropInt(proposed, "reportRetentionCount", "report_retention_count", curRepCap, 1, 500);
        if (isTightened(curRepDays, propRepDays) || propRepCap < curRepCap) {
            int drop = ReportRetentionPolicy.countWouldRemove(wtDir, propRepCap, propRepDays);
            if (drop > 0) {
                totalRemove += drop;
                JsonObject item = previewItem("saved_reports", "Saved reports", drop, "reports",
                        removalMessage(drop, "saved report", "saved reports", propRepDays, "days"));
                addNames(item, ReportRetentionPolicy.listWouldRemove(wtDir, propRepCap, propRepDays));
                items.add(item);
            }
        }

        // 5. Audit log
        int curAuditDays = clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_RETENTION_DAYS), 0, 3650);
        int curAuditCap = clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_MAX_ENTRIES), 100, 20000);
        int propAuditDays = readPropInt(proposed, "auditLogRetentionDays", "audit_log_retention_days", curAuditDays, 0, 3650);
        int propAuditCap = readPropInt(proposed, "auditLogMaxEntries", "audit_log_max_entries", curAuditCap, 100, 20000);
        if (isTightened(curAuditDays, propAuditDays) || propAuditCap < curAuditCap) {
            int drop = AuditLog.countWouldRemove(readAuditSafe(serverDir), now, propAuditDays, propAuditCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("audit_log", "Audit log", drop, "entries",
                        removalMessage(drop, "audit log entry", "audit log entries", propAuditDays, "days")));
            }
        }

        // 6. Incidents
        int curIncCap = clampInt(rawInt(conf, ConfKeys.INCIDENT_MAX_FILES), 5, 500);
        int propIncCap = readPropInt(proposed, "incidentMaxFiles", "incident_max_files", curIncCap, 5, 500);
        if (propIncCap < curIncCap) {
            int count = readIncidentsSafe(serverDir).size();
            int drop = Math.max(0, count - propIncCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("incidents", "Lag incidents", drop, "incidents",
                        "This removes " + formatCount(drop) + (drop == 1 ? " oldest incident" : " oldest incidents")
                                + " above the " + formatCount(propIncCap) + " cap."));
            }
        }

        // 7. Weekly digests
        int curDigestCap = clampInt(rawInt(conf, ConfKeys.WEEKLY_DIGEST_HISTORY_MAX), 1, 52);
        int propDigestCap = readPropInt(proposed, "weeklyDigestHistoryMax", "weekly_digest_history_max", curDigestCap, 1, 52);
        if (propDigestCap < curDigestCap) {
            int count = readWeeklyDigestHistory(ops).size();
            int drop = Math.max(0, count - propDigestCap);
            if (drop > 0) {
                totalRemove += drop;
                items.add(previewItem("weekly_digests", "Weekly digests", drop, "digests",
                        "This removes " + formatCount(drop) + (drop == 1 ? " oldest digest" : " oldest digests")
                                + " above the " + formatCount(propDigestCap) + " cap."));
            }
        }

        // 8. Pre-upgrade DB backups
        int curPreCap = clampInt(rawInt(conf, ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP), 1, 20);
        int propPreCap = readPropInt(proposed, "storagePreMigrateBackupsKeep", "storage_pre_migrate_backups_keep", curPreCap, 1, 20);
        if (propPreCap < curPreCap) {
            StorageUsage usage = StorageUsage.measure(wtDir, "sqlite".equals(storageEngineName(serverDir)));
            int drop = Math.max(0, usage.preMigrateCount() - propPreCap);
            if (drop > 0) {
                totalRemove += drop;
                JsonObject item = previewItem("db_backups", "Pre-upgrade database backups", drop, "backups",
                        "This removes " + formatCount(drop) + (drop == 1 ? " oldest backup" : " oldest backups")
                                + " above the " + formatCount(propPreCap) + " cap.");
                addNames(item, SqliteBackup.listPreMigrateBeyond(wtDir, propPreCap));
                items.add(item);
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("total_remove", totalRemove);
        JsonArray arr = new JsonArray();
        for (JsonObject item : items) {
            arr.add(item);
        }
        out.add("items", arr);
        return out;
    }

    /** Runs safe immediate trims when a save lowers retention caps/windows. */
    public static void applySafePrunes(ServerContext serverContext, JsonObject writtenSettings) {
        if (serverContext == null || writtenSettings == null) {
            return;
        }
        Path serverDir = serverContext.serverDirectory();
        Path wtDir = WatchtowerFiles.root(serverDir);
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
        Instant now = Instant.now();

        if (writtenSettings.has("modHistoryDays") || writtenSettings.has("modHistoryMaxEntries")) {
            int days = clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_DAYS), 0, 3650);
            int max = clampInt(rawInt(conf, ConfKeys.MOD_HISTORY_MAX_ENTRIES), 10, 5000);
            try {
                ModHistoryStore.prune(WatchtowerPaths.statePath(serverContext), now, days, max);
            } catch (Exception ignored) {
            }
        }
        if (writtenSettings.has("reportRetentionDays") || writtenSettings.has("reportRetentionCount")) {
            int days = clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_DAYS), 0, 3650);
            int count = clampInt(rawInt(conf, ConfKeys.REPORT_RETENTION_COUNT), 1, 500);
            try {
                ReportRetentionPolicy.pruneSaved(wtDir, count, days);
            } catch (Exception ignored) {
            }
        }
        if (writtenSettings.has("incidentMaxFiles")) {
            int maxFiles = clampInt(rawInt(conf, ConfKeys.INCIDENT_MAX_FILES), 5, 500);
            try {
                StorageHandles.of(serverDir).incidents().trim(maxFiles);
            } catch (Exception ignored) {
            }
        }
        if (writtenSettings.has("auditLogRetentionDays") || writtenSettings.has("auditLogMaxEntries")) {
            if (!"sqlite".equals(storageEngineName(serverDir))) {
                int days = clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_RETENTION_DAYS), 0, 3650);
                int max = clampInt(rawInt(conf, ConfKeys.AUDIT_LOG_MAX_ENTRIES), 100, 20000);
                try {
                    AuditLog.prune(WatchtowerFiles.auditLog(serverDir), days, max);
                } catch (Exception ignored) {
                }
            }
        }
        if (writtenSettings.has("storagePreMigrateBackupsKeep")) {
            int keep = clampInt(rawInt(conf, ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP), 1, 20);
            try {
                SqliteBackup.trimPreMigrate(wtDir, keep);
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean isTightened(int currentWindow, int proposedWindow) {
        if (proposedWindow <= 0) {
            return false; // switching to keep-until-full never deletes older items
        }
        if (currentWindow <= 0) {
            return true; // switching from keep-until-full to a finite window can remove old items
        }
        return proposedWindow < currentWindow;
    }

    private static String removalMessage(int drop, String singular, String plural, int window, String unit) {
        String noun = drop == 1 ? singular : plural;
        if (window > 0) {
            return "This removes " + formatCount(drop) + " " + noun + " older than " + window + " " + unit + " (or over the cap).";
        }
        return "This removes " + formatCount(drop) + " " + noun + " over the cap.";
    }

    private static String formatCount(int n) {
        return String.format(java.util.Locale.US, "%,d", n);
    }

    /** The most file names a preview item lists; the rest is reported as {@code names_more}. */
    static final int PREVIEW_NAME_CAP = 20;

    private static void addNames(JsonObject item, List<String> oldestFirst) {
        JsonArray names = new JsonArray();
        for (int i = 0; i < oldestFirst.size() && i < PREVIEW_NAME_CAP; i++) {
            names.add(oldestFirst.get(i));
        }
        item.add("names", names);
        item.addProperty("names_more", Math.max(0, oldestFirst.size() - PREVIEW_NAME_CAP));
    }

    private static JsonObject previewItem(String id, String label, int count, String unit, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("label", label);
        o.addProperty("remove_count", count);
        o.addProperty("unit", unit);
        o.addProperty("message", message);
        return o;
    }

    private static JsonObject category(
            String id, String label, String description,
            String daysKey, String daysConfKey, Integer days, Integer daysMin, Integer daysMax,
            boolean supportsUntilFull, String unit,
            String capKey, String capConfKey, Integer cap, Integer capMin, Integer capMax, String capLabel,
            int currentCount, long bytes, boolean editable, boolean ownerOnly, boolean restartRequired) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("label", label);
        o.addProperty("description", description);
        if (daysKey != null) {
            o.addProperty("days_key", daysKey);
            o.addProperty("days_conf_key", daysConfKey);
            o.addProperty("days", days);
            Integer daysDef = defaultInt(daysConfKey);
            if (daysDef != null) {
                o.addProperty("days_default", daysDef);
            }
            o.addProperty("days_min", daysMin);
            o.addProperty("days_max", daysMax);
        }
        o.addProperty("supports_until_full", supportsUntilFull);
        o.addProperty("unit", unit);
        if (capKey != null) {
            o.addProperty("cap_key", capKey);
            o.addProperty("cap_conf_key", capConfKey);
            o.addProperty("cap", cap);
            Integer capDef = defaultInt(capConfKey);
            if (capDef != null) {
                o.addProperty("cap_default", capDef);
            }
            o.addProperty("cap_min", capMin);
            o.addProperty("cap_max", capMax);
            o.addProperty("cap_label", capLabel);
        }
        o.addProperty("current_count", currentCount);
        o.addProperty("bytes", Math.max(0L, bytes));
        o.addProperty("editable", editable);
        o.addProperty("owner_only", ownerOnly);
        o.addProperty("restart_required", restartRequired);
        return o;
    }

    private static Integer defaultInt(String confKeyName) {
        if (confKeyName == null || confKeyName.isBlank()) {
            return null;
        }
        ConfKey key = ConfKeys.find(confKeyName).orElse(null);
        if (key == null || key.defaultValue() == null) {
            return null;
        }
        try {
            return Integer.parseInt(key.defaultValue().trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String storageEngineName(Path serverDir) {
        return StorageHandles.existing(serverDir)
                .filter(h -> !h.isClosed())
                .map(h -> switch (h.engine()) {
                    case SQLITE -> "sqlite";
                    case MEMORY -> "memory";
                    default -> "json";
                })
                .orElse("json");
    }

    private static JsonObject readOpsSafe(Path serverDir) {
        try {
            return StorageHandles.opsStoreForServer(serverDir).readDocument();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static JsonObject readStateSafe(Path serverDir) {
        try {
            return StateManager.loadStateObject(WatchtowerFiles.state(serverDir));
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static List<IssuesLiveRecord> readIssueRecords(JsonObject ops) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (ops == null || !ops.has(OpsCacheSchema.ISSUES_LIVE) || !ops.get(OpsCacheSchema.ISSUES_LIVE).isJsonArray()) {
            return out;
        }
        for (JsonElement el : ops.getAsJsonArray(OpsCacheSchema.ISSUES_LIVE)) {
            if (!el.isJsonObject()) {
                continue;
            }
            IssuesLiveRecord r = IssuesLiveRecord.fromJson(el.getAsJsonObject());
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    private static JsonArray readPlayerSessionRows(JsonObject state) {
        if (state == null || !state.has(PlayerSessionStore.SECTION) || !state.get(PlayerSessionStore.SECTION).isJsonObject()) {
            return new JsonArray();
        }
        JsonObject sec = state.getAsJsonObject(PlayerSessionStore.SECTION);
        return sec.has("rows") && sec.get("rows").isJsonArray() ? sec.getAsJsonArray("rows") : new JsonArray();
    }

    private static List<AuditEvent> readAuditSafe(Path serverDir) {
        try {
            return StorageHandles.of(serverDir).audit().recent(20_000);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<JsonObject> readIncidentsSafe(Path serverDir) {
        try {
            IncidentStore store = StorageHandles.of(serverDir).incidents();
            return store.listSummaries(Integer.MAX_VALUE);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static JsonArray readWeeklyDigestHistory(JsonObject ops) {
        if (ops == null || !ops.has(OpsCacheSchema.WEEKLY_DIGEST) || !ops.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()) {
            return new JsonArray();
        }
        JsonObject wd = ops.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST);
        return wd.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY) && wd.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()
                ? wd.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                : new JsonArray();
    }

    private static long opsSectionBytes(JsonObject ops, String key) {
        if (ops == null || !ops.has(key)) {
            return 0L;
        }
        return ops.get(key).toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static long sectionBytes(JsonObject state, String key) {
        if (state == null || !state.has(key)) {
            return 0L;
        }
        return state.get(key).toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static long estimatedAuditBytes(List<AuditEvent> rows) {
        long bytes = 0L;
        for (AuditEvent e : rows) {
            bytes += 128L;
            if (e.detail() != null) {
                bytes += e.detail().length();
            }
        }
        return bytes;
    }

    private static long estimatedJsonListBytes(List<JsonObject> rows) {
        long bytes = 0L;
        for (JsonObject r : rows) {
            bytes += r.toString().getBytes(StandardCharsets.UTF_8).length;
        }
        return bytes;
    }

    private static long directoryJsonBytes(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return 0L;
        }
        long sum = 0L;
        try (var s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json")) {
                    sum += sizeOf(p);
                }
            }
        } catch (IOException ignored) {
        }
        return sum;
    }

    private static long sizeOf(Path p) {
        try {
            return p != null && Files.isRegularFile(p) ? Files.size(p) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    private static int readPropInt(JsonObject body, String camel, String snake, int fallback, int min, int max) {
        if (body == null) {
            return fallback;
        }
        JsonElement el = body.has(camel) ? body.get(camel) : (body.has(snake) ? body.get(snake) : null);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return clampInt(Integer.parseInt(el.getAsString().trim()), min, max);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int readPropPlayerDays(JsonObject body, int fallback) {
        if (body == null) {
            return fallback;
        }
        JsonElement el = body.has("playerHistoryDays") ? body.get("playerHistoryDays")
                : (body.has("player_history_days") ? body.get("player_history_days") : null);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return fallback;
        }
        return PlayerSessionStore.resolveDays(el.getAsString().trim(), ignored -> {});
    }

    private static int rawInt(WatchtowerConf conf, ConfKey key) {
        int fallback = Integer.parseInt(key.defaultValue());
        String raw = conf.raw(key.name()).orElse(null);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
