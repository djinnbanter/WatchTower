package dev.mcstatus.watchtower.http.routes;

import java.util.Locale;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.AlwaysOnOpsLogScheduler;
import dev.mcstatus.watchtower.BackupExternalConfigService;
import dev.mcstatus.watchtower.DashboardAudit;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.DataKeptService;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.RulebookRoutes;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.RulebookSettingsKeys;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerConfWriter;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.core.analyze.ConfigLaunchAdvisor;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.ops.DetectorCheckCatalog;
import dev.mcstatus.watchtower.core.ops.issues.IssuePrune;
import dev.mcstatus.watchtower.core.panel.HostChoices;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SettingsRoutes {
    private SettingsRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/config", Set.of("GET"), Access.PUBLIC, null, 0, Upload.NONE,
                        false, false, SettingsRoutes::handleConfig),
                new Route("/api/settings", Set.of("GET", "POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, true, SettingsRoutes::handleSettings),
                new Route("/api/settings/data-kept", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, SettingsRoutes::handleDataKept),
                new Route("/api/settings/data-kept/preview", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, true, SettingsRoutes::handleDataKeptPreview),
                new Route("/api/config-audit", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, SettingsRoutes::handleConfigAudit));
    }

    /** The startup check, decided by the live rulebook's properties rules and limits. */
    public static JsonObject configAudit(ServerPropertiesReader.Result props, JsonObject jvmHealth) {
        return ConfigLaunchAdvisor.build(props, jvmHealth, java.time.Instant.now(), RulebookRuntime.limits());
    }

    private static void handleConfig(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        JsonObject cfg = new JsonObject();
        String version = serverContext != null ? serverContext.modVersion() : null;
        // Before sign-in the login page gets only what it needs: no host name, bind host or folder facts.
        SessionManager.SessionState session = req.session();
        boolean signedIn = session != null && session.isFullyAuthenticated();
        if (!signedIn) {
            cfg.add("mod_version", version == null ? com.google.gson.JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(version));
            cfg.addProperty("auth_required", true);
            cfg.addProperty("brand", "WatchTower");
            sendConfigBody(ex, cfg);
            return;
        }
        cfg.addProperty("live_sample_interval_sec", ModRuntime.config().liveSampleIntervalSeconds());
        cfg.addProperty("live_retention_hours", ModRuntime.config().liveRetentionHours());
        cfg.addProperty("embedded", true);
        cfg.addProperty("hostname", DashboardHttpServer.resolveHostname(serverContext));
        String bindHost = ModRuntime.config().dashboardBindHost();
        cfg.addProperty("dashboard_bind_host", bindHost);
        cfg.addProperty("bind_exposed", "0.0.0.0".equals(bindHost));
        cfg.addProperty("auth_required", true);
        cfg.add("mod_version", version == null ? com.google.gson.JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(version));
        cfg.addProperty("report_timeout_minutes", ModRuntime.config().reportTimeoutMinutes());
        if (serverContext != null) {
            Path iconPath = serverContext.serverDirectory().resolve("server-icon.png");
            if (Files.isRegularFile(iconPath)) {
                try {
                    cfg.addProperty("server_icon_mtime", Files.getLastModifiedTime(iconPath).toMillis());
                } catch (IOException ignored) {
                }
            }
        }
        sendConfigBody(ex, cfg);
    }

    private static void sendConfigBody(HttpExchange ex, JsonObject cfg) throws IOException {
        // mod_version stays in the body as null before boot, so a client can tell "not yet" from "missing".
        byte[] bytes = new GsonBuilder().serializeNulls().create().toJson(cfg).getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** The schedule a settings POST asks for, or null when the body names none. */
    private static ReportSchedule scheduleFromSettings(JsonObject json) {
        if (json.has("reportScheduleMode") && !json.get("reportScheduleMode").isJsonNull()) {
            String mode = textSetting(json, "reportScheduleMode", ConfKeys.REPORT_SCHEDULE_MODE).trim().toLowerCase(Locale.ROOT);
            if ("off".equals(mode)) {
                return ReportSchedule.off();
            }
            if (ReportSchedule.MODE_WALL_CLOCK.equals(mode)) {
                String hoursRaw = json.has("reportWallClockHours")
                        ? textSetting(json, "reportWallClockHours", ConfKeys.REPORT_WALL_CLOCK_HOURS)
                        : ReportSchedule.wallClockHoursToString(ReportSchedule.DEFAULT_WALL_CLOCK_HOURS);
                return ReportSchedule.wallClock(ReportSchedule.parseHours(hoursRaw));
            }
            return intervalFromSettings(json);
        }
        return intervalFromSettings(json);
    }

    /**
     * Minutes between reports, clamped once to 0..10080. Zero or less turns scheduled reports off, as the key's
     * own sentence says, in interval mode and with no mode alike.
     */
    private static ReportSchedule intervalFromSettings(JsonObject json) {
        if (!json.has("reportIntervalMinutes") || json.get("reportIntervalMinutes").isJsonNull()) {
            return null;
        }
        int minutes = Math.max(0, Math.min(10080, intSetting(json, "reportIntervalMinutes", ConfKeys.REPORT_INTERVAL_MINUTES)));
        return minutes <= 0 ? ReportSchedule.off() : ReportSchedule.interval(minutes);
    }

    private static void handleSettings(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardHttpServer.sendJson(ex, 200, buildSettingsJson(serverContext));
            return;
        }
        JsonObject json = req.json();
        // Internet use is the owner's call: an admin can save every other setting, and can resend an Internet use
        // value unchanged (the Desk posts the whole form), but cannot change one.
        boolean internetChange = OutboundSettings.changes(json,
                WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh());
        if (internetChange && (req.session() == null || !req.session().role().canManageAccounts())) {
            DashboardAudit.recordDenied(req.session(), DashboardAuthHttp.requestTarget(ex),
                    DashboardAuthHttp.clientIp(ex));
            ErrorBody.send(ex, 403, "owner_required",
                    RulebookText.say("text.outbound.settings_owner_only", RulebookText.values()));
            return;
        }
        try {
            Path conf = WatchtowerPaths.confPath(serverContext);
            JsonObject previous = withInternetUse(buildSettingsJson(serverContext), serverContext);
            ReportSchedule newSchedule = applySettingsToConf(conf, json);
            DataKeptService.applySafePrunes(serverContext, json);
            if (newSchedule != null) {
                WatchtowerConfWriter.applyReportScheduleToRuntime(newSchedule);
            }
            if (RulebookSettingsKeys.writes(json)) {
                RulebookRoutes.reloadAfterSettings(RulebookRoutes.contextFor(serverContext));
            }

            if (json.has("opsLogScanSec")) {
                try {
                    AlwaysOnOpsLogScheduler.get().refreshSchedule();
                } catch (Exception e) {
                    ModRuntime.logger().warn("Failed to refresh Always-On ops-log schedule after settings save: {}", e.toString());
                }
            }

            if (internetChange) {
                // The owner has now made an Internet use choice, so the upgrade notice has done its job.
                OutboundUpgradeNotice.markShown(WatchtowerPaths.statePath(serverContext));
                // The gate may have flipped: start or stop the cloud backup timer and drop a cover it no longer backs.
                dev.mcstatus.watchtower.BackupSourcePoller.get().refresh();
            }
            JsonObject applied = buildSettingsJson(serverContext);
            String changed = changedSettingKeys(previous, withInternetUse(applied, serverContext));
            DashboardAudit.record("settings_changed", req.session(),
                    null, changed.isEmpty() ? "no effective change" : changed,
                    DashboardAuthHttp.clientIp(ex));

            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("settings", applied);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (SettingRefused e) {
            JsonObject err = new JsonObject();
            err.addProperty("error", e.getMessage());
            DashboardHttpServer.sendJson(ex, 400, err);
        } catch (IllegalArgumentException e) {
            if (WatchtowerConfWriter.isLineBreakRefusal(e)) {
                JsonObject err = new JsonObject();
                err.addProperty("error", WatchtowerConfWriter.LINE_BREAK_REFUSAL);
                DashboardHttpServer.sendJson(ex, 400, err);
            } else {
                ModRuntime.logger().warn("Settings save failed: {}", e.toString());
                ErrorBody.send(ex, 500, "settings_save_failed", RulebookText.say("text.common.settings_save_failed", RulebookText.values()));
            }
        } catch (Exception e) {
            ModRuntime.logger().warn("Settings save failed: {}", e.toString());
            ErrorBody.send(ex, 500, "settings_save_failed", RulebookText.say("text.common.settings_save_failed", RulebookText.values()));
        }
    }

    private static void handleDataKept(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, DataKeptService.buildSummary(serverContext));
    }

    private static void handleDataKeptPreview(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, DataKeptService.preview(serverContext, req.json()));
    }

    /**
     * The read-modify-write behind the settings POST: one read and one write of the conf through the store, which
     * holds the same lock every other conf writer takes. Returns the report schedule the save changed, or null
     * when it left it alone. The store writes nothing when the text did not change.
     */
    public static ReportSchedule applySettingsToConf(Path conf, JsonObject json) throws IOException {
        ReportSchedule[] changed = new ReportSchedule[1];
        WatchtowerConfStore.forConfFile(conf).update(text -> {
            ReportSchedule newSchedule = scheduleFromSettings(json);
            changed[0] = newSchedule;
            if (newSchedule != null) {
                text = WatchtowerConfWriter.applyReportSchedule(text, newSchedule);
            }
            if (json.has("lookbackHours") && !json.get("lookbackHours").isJsonNull()) {
                int hours = intSetting(json, "lookbackHours", ConfKeys.LOOKBACK_HOURS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(hours));
            }
            if (json.has("incremental") && !json.get("incremental").isJsonNull()) {
                boolean incremental = boolSetting(json, "incremental", ConfKeys.INCREMENTAL);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.INCREMENTAL.name(), incremental ? "true" : "false");
            }
            if (json.has("tpsWarn") && !json.get("tpsWarn").isJsonNull()) {
                double tpsWarn = doubleSetting(json, "tpsWarn", ConfKeys.TPS_WARN);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.TPS_WARN.name(), String.valueOf(tpsWarn));
            }
            if (json.has("msptWarn") && !json.get("msptWarn").isJsonNull()) {
                double msptWarn = doubleSetting(json, "msptWarn", ConfKeys.MSPT_WARN);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.MSPT_WARN.name(), String.valueOf(msptWarn));
            }
            if (json.has("modrinthLookup") && !json.get("modrinthLookup").isJsonNull()) {
                boolean modrinthLookup = boolSetting(json, "modrinthLookup", ConfKeys.MODRINTH_LOOKUP);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.MODRINTH_LOOKUP.name(),
                        modrinthLookup ? "true" : "false");
            }
            text = RulebookSettingsKeys.apply(text, json);
            text = OutboundSettings.apply(text, json);
            if (json.has("modrinthAutoScanOnModChanges") && !json.get("modrinthAutoScanOnModChanges").isJsonNull()) {
                boolean autoScan = boolSetting(json, "modrinthAutoScanOnModChanges", ConfKeys.MODRINTH_AUTO_SCAN_ON_MOD_CHANGES);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.MODRINTH_AUTO_SCAN_ON_MOD_CHANGES.name(),
                        autoScan ? "true" : "false");
            }
            if (json.has("sparkAutoCaptureOnLag") && !json.get("sparkAutoCaptureOnLag").isJsonNull()) {
                boolean autoSpark = boolSetting(json, "sparkAutoCaptureOnLag", ConfKeys.SPARK_AUTO_CAPTURE_ON_LAG);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.SPARK_AUTO_CAPTURE_ON_LAG.name(),
                        autoSpark ? "true" : "false");
            }
            if (json.has("baselineAutoCapture") && !json.get("baselineAutoCapture").isJsonNull()) {
                boolean autoBase = boolSetting(json, "baselineAutoCapture", ConfKeys.BASELINE_AUTO_CAPTURE);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.BASELINE_AUTO_CAPTURE.name(),
                        autoBase ? "true" : "false");
            }
            if (json.has("baselineRegressionThresholdPct") && !json.get("baselineRegressionThresholdPct").isJsonNull()) {
                double thr = doubleSetting(json, "baselineRegressionThresholdPct", ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT.name(),
                        String.valueOf(thr));
            }
            if (json.has("sparkEnabled") && !json.get("sparkEnabled").isJsonNull()) {
                boolean sparkEnabled = boolSetting(json, "sparkEnabled", ConfKeys.SPARK_ENABLED);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.SPARK_ENABLED.name(),
                        sparkEnabled ? "true" : "false");
            }
            if (json.has("sparkAutoCaptureWindowSec") && !json.get("sparkAutoCaptureWindowSec").isJsonNull()) {
                int windowSec = intSetting(json, "sparkAutoCaptureWindowSec", ConfKeys.SPARK_AUTO_CAPTURE_WINDOW_SEC);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.SPARK_AUTO_CAPTURE_WINDOW_SEC.name(),
                        String.valueOf(windowSec));
            }
            if (json.has("sparkAutoCaptureCooldownSec") && !json.get("sparkAutoCaptureCooldownSec").isJsonNull()) {
                int cooldownSec = intSetting(json, "sparkAutoCaptureCooldownSec", ConfKeys.SPARK_AUTO_CAPTURE_COOLDOWN_SEC);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.SPARK_AUTO_CAPTURE_COOLDOWN_SEC.name(),
                        String.valueOf(cooldownSec));
            }
            if (json.has("updateCheck") && !json.get("updateCheck").isJsonNull()) {
                boolean updateCheck = boolSetting(json, "updateCheck", ConfKeys.UPDATE_CHECK);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.UPDATE_CHECK.name(),
                        updateCheck ? "true" : "false");
            }
            if (json.has("metricsContextBanner") && !json.get("metricsContextBanner").isJsonNull()) {
                boolean banner = boolSetting(json, "metricsContextBanner", ConfKeys.METRICS_CONTEXT_BANNER);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.METRICS_CONTEXT_BANNER.name(),
                        banner ? "true" : "false");
            }
            if (json.has("cpuDisplay") && !json.get("cpuDisplay").isJsonNull()) {
                String mode = ReportConfig.normalizeCpuDisplay(textSetting(json, "cpuDisplay", ConfKeys.CPU_DISPLAY));
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.CPU_DISPLAY.name(), mode);
            }
            if (json.has("hostChoice") && !json.get("hostChoice").isJsonNull()) {
                String picked = textSetting(json, "hostChoice", ConfKeys.HOST_CHOICE).trim().toLowerCase(java.util.Locale.ROOT);
                if (!HostChoices.AUTO.equals(picked) && !HostChoices.isValid(picked)) {
                    // text-ids: text.host.choice_refused
                    throw new SettingRefused(RulebookText.say("text.host.choice_refused", RulebookText.values()));
                }
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.HOST_CHOICE.name(), picked);
            }
            if (json.has("diskWarnPct") && !json.get("diskWarnPct").isJsonNull()) {
                int diskWarn = intSetting(json, "diskWarnPct", ConfKeys.DISK_WARN_PCT);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.DISK_WARN_PCT.name(), String.valueOf(diskWarn));
            }
            if (json.has("diskFillWarnDays") && !json.get("diskFillWarnDays").isJsonNull()) {
                int fillDays = intSetting(json, "diskFillWarnDays", ConfKeys.DISK_FILL_WARN_DAYS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.DISK_FILL_WARN_DAYS.name(), String.valueOf(fillDays));
            }
            if (json.has("backupStaleHours") && !json.get("backupStaleHours").isJsonNull()) {
                int staleHours = intSetting(json, "backupStaleHours", ConfKeys.BACKUP_STALE_HOURS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.BACKUP_STALE_HOURS.name(), String.valueOf(staleHours));
            }
            if (json.has("diskIoLatencyWarnMs") && !json.get("diskIoLatencyWarnMs").isJsonNull()) {
                double latencyMs = doubleSetting(json, "diskIoLatencyWarnMs", ConfKeys.DISK_IO_LATENCY_WARN_MS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.DISK_IO_LATENCY_WARN_MS.name(),
                        String.valueOf(latencyMs));
            }
            if (json.has("chunkWritePressureEnabled") && !json.get("chunkWritePressureEnabled").isJsonNull()) {
                boolean enabled = boolSetting(json, "chunkWritePressureEnabled", ConfKeys.CHUNK_WRITE_PRESSURE_ENABLED);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.CHUNK_WRITE_PRESSURE_ENABLED.name(),
                        enabled ? "true" : "false");
            }
            if (json.has("chunkWriteGrowthChunks") && !json.get("chunkWriteGrowthChunks").isJsonNull()) {
                int growth = intSetting(json, "chunkWriteGrowthChunks", ConfKeys.CHUNK_WRITE_GROWTH_CHUNKS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.CHUNK_WRITE_GROWTH_CHUNKS.name(),
                        String.valueOf(growth));
            }
            if (json.has("chunkWriteSustainedScans") && !json.get("chunkWriteSustainedScans").isJsonNull()) {
                int sustained = intSetting(json, "chunkWriteSustainedScans", ConfKeys.CHUNK_WRITE_SUSTAINED_SCANS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.CHUNK_WRITE_SUSTAINED_SCANS.name(),
                        String.valueOf(sustained));
            }
            if (json.has("opsPollSec") && !json.get("opsPollSec").isJsonNull()) {
                int opsPoll = intSetting(json, "opsPollSec", ConfKeys.OPS_POLL_SEC);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.OPS_POLL_SEC.name(), String.valueOf(opsPoll));
            }
            if (json.has("opsLogScanSec") && !json.get("opsLogScanSec").isJsonNull()) {
                int logScan = intSetting(json, "opsLogScanSec", ConfKeys.OPS_LOG_SCAN_SEC);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.OPS_LOG_SCAN_SEC.name(), String.valueOf(logScan));
            }
            if (json.has("reportRetentionDays") && !json.get("reportRetentionDays").isJsonNull()) {
                int retentionDays = intSetting(json, "reportRetentionDays", ConfKeys.REPORT_RETENTION_DAYS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.REPORT_RETENTION_DAYS.name(),
                        String.valueOf(retentionDays));
            }
            if (json.has("reportRetentionCount") && !json.get("reportRetentionCount").isJsonNull()) {
                int retentionCount = intSetting(json, "reportRetentionCount", ConfKeys.REPORT_RETENTION_COUNT);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.REPORT_RETENTION_COUNT.name(),
                        String.valueOf(retentionCount));
            }
            if (json.has("issueKeepResolvedDays")) {
                // JSON null is refused like any other value the setting does not allow.
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.ISSUE_KEEP_RESOLVED_DAYS.name(),
                        String.valueOf(issueKeepDays(json.get("issueKeepResolvedDays"))));
            }
            if (json.has("issueMaxRows") && !json.get("issueMaxRows").isJsonNull()) {
                int issueMax = intSetting(json, "issueMaxRows", ConfKeys.ISSUE_MAX_ROWS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.ISSUE_MAX_ROWS.name(),
                        String.valueOf(issueMax));
            }
            if (json.has("modHistoryDays") && !json.get("modHistoryDays").isJsonNull()) {
                int mhDays = intSetting(json, "modHistoryDays", ConfKeys.MOD_HISTORY_DAYS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.MOD_HISTORY_DAYS.name(),
                        String.valueOf(mhDays));
            }
            if (json.has("modHistoryMaxEntries") && !json.get("modHistoryMaxEntries").isJsonNull()) {
                int mhMax = intSetting(json, "modHistoryMaxEntries", ConfKeys.MOD_HISTORY_MAX_ENTRIES);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.MOD_HISTORY_MAX_ENTRIES.name(),
                        String.valueOf(mhMax));
            }
            if (json.has("playerHistoryDays") && !json.get("playerHistoryDays").isJsonNull()) {
                int phDays = intSetting(json, "playerHistoryDays", ConfKeys.PLAYER_HISTORY_DAYS);
                if (phDays > 0 && phDays < 7) {
                    phDays = 7;
                }
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.PLAYER_HISTORY_DAYS.name(),
                        String.valueOf(phDays));
            }
            if (json.has("playerHistoryMaxRows") && !json.get("playerHistoryMaxRows").isJsonNull()) {
                int phMax = intSetting(json, "playerHistoryMaxRows", ConfKeys.PLAYER_HISTORY_MAX_ROWS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.PLAYER_HISTORY_MAX_ROWS.name(),
                        String.valueOf(phMax));
            }
            if (json.has("l1RetentionDays") && !json.get("l1RetentionDays").isJsonNull()) {
                int l1Days = intSetting(json, "l1RetentionDays", ConfKeys.L1_RETENTION_DAYS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.L1_RETENTION_DAYS.name(),
                        String.valueOf(l1Days));
            }
            if (json.has("liveRetentionHours") && !json.get("liveRetentionHours").isJsonNull()) {
                int liveHrs = intSetting(json, "liveRetentionHours", ConfKeys.LIVE_RETENTION_HOURS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.LIVE_RETENTION_HOURS.name(),
                        String.valueOf(liveHrs));
            }
            if (json.has("auditLogRetentionDays") && !json.get("auditLogRetentionDays").isJsonNull()) {
                int auditDays = intSetting(json, "auditLogRetentionDays", ConfKeys.AUDIT_LOG_RETENTION_DAYS);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.AUDIT_LOG_RETENTION_DAYS.name(),
                        String.valueOf(auditDays));
            }
            if (json.has("auditLogMaxEntries") && !json.get("auditLogMaxEntries").isJsonNull()) {
                int auditMax = intSetting(json, "auditLogMaxEntries", ConfKeys.AUDIT_LOG_MAX_ENTRIES);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.AUDIT_LOG_MAX_ENTRIES.name(),
                        String.valueOf(auditMax));
            }
            if (json.has("incidentMaxFiles") && !json.get("incidentMaxFiles").isJsonNull()) {
                int incMax = intSetting(json, "incidentMaxFiles", ConfKeys.INCIDENT_MAX_FILES);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.INCIDENT_MAX_FILES.name(),
                        String.valueOf(incMax));
            }
            if (json.has("incidentStoryMax") && !json.get("incidentStoryMax").isJsonNull()) {
                int storyMax = intSetting(json, "incidentStoryMax", ConfKeys.INCIDENT_STORY_MAX);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.INCIDENT_STORY_MAX.name(),
                        String.valueOf(storyMax));
            }
            if (json.has("weeklyDigestHistoryMax") && !json.get("weeklyDigestHistoryMax").isJsonNull()) {
                int wdMax = intSetting(json, "weeklyDigestHistoryMax", ConfKeys.WEEKLY_DIGEST_HISTORY_MAX);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.WEEKLY_DIGEST_HISTORY_MAX.name(),
                        String.valueOf(wdMax));
            }
            if (json.has("storagePreMigrateBackupsKeep") && !json.get("storagePreMigrateBackupsKeep").isJsonNull()) {
                int preKeep = intSetting(json, "storagePreMigrateBackupsKeep", ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP);
                text = WatchtowerConfWriter.upsertLine(text, ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP.name(),
                        String.valueOf(preKeep));
            }
            refuseNonBooleanChecks(json);
            refuseNonBooleanRulebookUpdates(json);
            if (json.has("checks") && json.get("checks").isJsonObject()) {
                for (Map.Entry<String, String> entry
                        : DetectorCheckCatalog.updates(json.getAsJsonObject("checks")).entrySet()) {
                    text = WatchtowerConfWriter.upsertLine(text, entry.getKey(), entry.getValue());
                }
            }
            return text;
        });
        return changed[0];
    }

    /**
     * A copy of the settings snapshot with the state of every Internet use key added, so a change to one reaches the
     * audit row. The answer to the caller is the snapshot without these.
     */
    private static JsonObject withInternetUse(JsonObject settings, ServerContext serverContext) throws IOException {
        JsonObject copy = settings.deepCopy();
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh();
        for (Map.Entry<String, JsonElement> entry : OutboundSettings.snapshot(conf).entrySet()) {
            copy.add(entry.getKey(), entry.getValue());
        }
        return copy;
    }

    private static void refuseNonBoolean(JsonElement e, String keyName) {
        if (e == null || e.isJsonNull()) {
            return;
        }
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
            throw new SettingRefused(RulebookText.say("text.common.settings_not_boolean",
                    RulebookText.values("key", keyName)));
        }
    }

    /** A known check with a value that is not true or false is refused naming it; unknown names are still skipped. */
    private static void refuseNonBooleanChecks(JsonObject json) {
        if (json.has("checks") && json.get("checks").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("checks").entrySet()) {
                if (DetectorCheckCatalog.known(entry.getKey())) {
                    refuseNonBoolean(entry.getValue(), entry.getKey());
                }
            }
        }
    }

    private static void refuseNonBooleanRulebookUpdates(JsonObject json) {
        refuseNonBoolean(json.get("rulebookUpdates"), ConfKeys.RULEBOOK_UPDATES.name());
    }

    /** A whole number for {@code key}: not a JSON number is refused naming the key; out of range is clamped to the key's limits. */
    static int intSetting(JsonObject body, String field, ConfKey key) {
        double v = numberSetting(body, field, key);
        double lo = key.min() == null ? Integer.MIN_VALUE : key.min();
        double hi = key.max() == null ? Integer.MAX_VALUE : key.max();
        return (int) Math.max(lo, Math.min(hi, (long) v));
    }

    /** A decimal for {@code key}, refused or clamped like {@link #intSetting}. */
    static double doubleSetting(JsonObject body, String field, ConfKey key) {
        double v = numberSetting(body, field, key);
        double lo = key.min() == null ? -Double.MAX_VALUE : key.min();
        double hi = key.max() == null ? Double.MAX_VALUE : key.max();
        return Math.max(lo, Math.min(hi, v));
    }

    /** A JSON true or false for {@code key}. A string or number is refused naming the key. */
    static boolean boolSetting(JsonObject body, String field, ConfKey key) {
        JsonElement e = body.get(field);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
            throw new SettingRefused(RulebookText.say("text.common.settings_not_boolean",
                    RulebookText.values("key", key.name())));
        }
        return e.getAsBoolean();
    }

    /** Text for {@code key}. A JSON array or object is refused naming the key; a string, number or boolean reads as its text. */
    static String textSetting(JsonObject body, String field, ConfKey key) {
        JsonElement e = body.get(field);
        if (e == null || !e.isJsonPrimitive()) {
            throw new SettingRefused(RulebookText.say("text.common.settings_not_text",
                    RulebookText.values("key", key.name())));
        }
        return e.getAsString();
    }

    private static double numberSetting(JsonObject body, String field, ConfKey key) {
        JsonElement e = body.get(field);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            throw new SettingRefused(RulebookText.say("text.common.settings_not_number",
                    RulebookText.values("key", key.name())));
        }
        double v = e.getAsDouble();
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            throw new SettingRefused(RulebookText.say("text.common.settings_not_number",
                    RulebookText.values("key", key.name())));
        }
        return v;
    }

    /** A settings value the save refuses; the route answers 400 with the message. */
    public static final class SettingRefused extends IllegalArgumentException {
        public SettingRefused(String message) {
            super(message);
        }
    }

    static final String ISSUE_KEEP_REFUSAL = "Closed issues can be kept for 0 to 3650 days (0 keeps them until the list is full).";

    /** One of the allowed choices written plainly: no sign, no leading zero, no decimal point. */
    private static final java.util.regex.Pattern PLAIN_WHOLE = java.util.regex.Pattern.compile("^(0|[1-9][0-9]{0,8})$");

    /**
     * How long closed issues are kept: any whole number from 0 to 3650 (0 is keep until full).
     * Anything else, JSON null included, is refused, never clamped.
     */
    static int issueKeepDays(JsonElement value) {
        if (value != null && value.isJsonPrimitive()) {
            String text = value.getAsString().trim();
            if (PLAIN_WHOLE.matcher(text).matches()) {
                int days = Integer.parseInt(text);
                if (IssuePrune.isValidKeepDays(days)) {
                    return days;
                }
            }
        }
        throw new SettingRefused(ISSUE_KEEP_REFUSAL);
    }

    /** Diff settings snapshots into `key old -> new` pairs; cap at 12 with a trailing (+N more). */
    private static String changedSettingKeys(JsonObject previous, JsonObject applied) {
        Set<String> keys = new HashSet<>();
        if (previous != null) {
            keys.addAll(previous.keySet());
        }
        if (applied != null) {
            keys.addAll(applied.keySet());
        }
        // "host" and "host_choices" are worked out from host_choice and the panel; only host_choice is a setting.
        keys.remove("host");
        keys.remove("host_choices");
        List<String> pairs = new ArrayList<>();
        int overflow = 0;
        for (String key : keys.stream().sorted().toList()) {
            String oldVal = settingDisplayValue(previous, key);
            String newVal = settingDisplayValue(applied, key);
            if (Objects.equals(oldVal, newVal)) {
                continue;
            }
            if (pairs.size() < 12) {
                pairs.add(key + " " + oldVal + " -> " + newVal);
            } else {
                overflow++;
            }
        }
        if (pairs.isEmpty()) {
            return "";
        }
        String joined = String.join(", ", pairs);
        if (overflow > 0) {
            joined += " (+" + overflow + " more)";
        }
        return joined;
    }

    private static String settingDisplayValue(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive()) {
            return el.getAsString();
        }
        return el.toString();
    }


    public static JsonObject buildSettingsJson(ServerContext serverContext) throws IOException {
        WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh();
        Map<String, String> map = new HashMap<>(conf.present());
        map.put("SERVER_DIR", serverContext.serverDirectory().toAbsolutePath().toString());
        ReportConfig config = ModReportConfig.forServer(serverContext);
        PanelInfo panel = PanelResolver.resolve(map, serverContext.serverDirectory());

        JsonObject out = new JsonObject();
        WatchtowerScheduler scheduler = ModRuntime.requireScheduler();
        ReportSchedule schedule = scheduler.effectiveSchedule();
        int interval = scheduler.effectiveReportMinutes();
        out.addProperty("report_interval_minutes", interval);
        out.addProperty("report_schedule_mode", schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK
                ? ReportSchedule.MODE_WALL_CLOCK
                : schedule.mode() == ReportSchedule.ScheduleMode.INTERVAL
                ? ReportSchedule.MODE_INTERVAL
                : "off");
        out.addProperty("report_wall_clock_hours",
                ReportSchedule.wallClockHoursToString(
                        schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK
                                ? schedule.wallClockHours()
                                : ReportSchedule.DEFAULT_WALL_CLOCK_HOURS));
        out.addProperty("next_report_in_minutes", scheduler.minutesUntilNextReport());
        String nextAt = scheduler.nextReportAtIso();
        if (nextAt != null) {
            out.addProperty("next_report_at", nextAt);
        }
        out.addProperty("lookback_hours", config.lookbackHours());
        out.addProperty("incremental", config.incremental());
        out.addProperty("modrinth_lookup", conf.bool(ConfKeys.MODRINTH_LOOKUP));
        RulebookSettingsKeys.addTo(out, map);
        out.addProperty("modrinth_auto_scan_on_mod_changes",
                conf.bool(ConfKeys.MODRINTH_AUTO_SCAN_ON_MOD_CHANGES));
        out.addProperty("spark_enabled",
                conf.bool(ConfKeys.SPARK_ENABLED));
        out.addProperty("spark_mod_loaded", serverContext.isModLoaded("spark"));
        out.addProperty("spark_auto_capture_on_lag",
                conf.bool(ConfKeys.SPARK_AUTO_CAPTURE_ON_LAG));
        out.addProperty("spark_auto_capture_window_sec",
                conf.integer(ConfKeys.SPARK_AUTO_CAPTURE_WINDOW_SEC));
        out.addProperty("spark_auto_capture_cooldown_sec",
                conf.integer(ConfKeys.SPARK_AUTO_CAPTURE_COOLDOWN_SEC));
        out.addProperty("baseline_auto_capture",
                conf.bool(ConfKeys.BASELINE_AUTO_CAPTURE));
        out.addProperty("baseline_regression_threshold_pct",
                conf.decimal(ConfKeys.BASELINE_REGRESSION_THRESHOLD_PCT));
        String backupDir = conf.string(ConfKeys.BACKUP_DIR);
        out.addProperty("backup_dir", backupDir != null ? backupDir : "");
        String backupDirs = conf.string(ConfKeys.BACKUP_DIRS);
        out.addProperty("backup_dirs", backupDirs != null ? backupDirs : "");
        // The same list split the way it is stored, so a folder whose name holds a comma stays one item.
        JsonArray backupDirsList = new JsonArray();
        for (String d : conf.list(ConfKeys.BACKUP_DIRS)) {
            backupDirsList.add(d);
        }
        out.add("backup_dirs_list", backupDirsList);
        out.addProperty("backup_external_configured", config.isExternalBackupConfigured());
        out.addProperty("backup_poll_min", conf.integer(ConfKeys.BACKUP_POLL_MIN));
        out.addProperty("backup_webhook_enabled",
                config.backupWebhookToken() != null && !config.backupWebhookToken().isBlank());
        out.addProperty("backup_suppress_local_missing", config.backupSuppressLocalMissing());
        out.addProperty("backup_tracking_enabled", config.backupTrackingEnabled());
        out.addProperty("backup_tracking_mode", BackupExternalConfigService.deriveTrackingMode(config));
        out.addProperty("dashboard_port", ModRuntime.config().dashboardPort());
        Path markerPath = ExternalBackupDetector.resolveMarkerPath(
                serverContext.serverDirectory().toAbsolutePath().toString(), config);
        if (markerPath != null) {
            out.addProperty("backup_external_marker", markerPath.toString());
        }
        // raw(): an absent key falls back to the configured marker, as before.
        String markerRel = conf.raw(ConfKeys.BACKUP_EXTERNAL_MARKER.name()).orElse("");
        if (markerRel != null && !markerRel.isBlank()) {
            out.addProperty("backup_external_marker_rel", markerRel);
        } else if (config.backupExternalMarker() != null && !config.backupExternalMarker().isBlank()) {
            out.addProperty("backup_external_marker_rel", config.backupExternalMarker());
        }
        out.addProperty("panel", panel.panelId());
        out.addProperty("panel_display_name", PanelLabels.displayName(panel.panelId()));
        String savedHost = conf.raw(ConfKeys.HOST_CHOICE.name()).orElse(null);
        out.addProperty("host_choice", HostChoices.normalizeChoice(savedHost));
        JsonArray hostChoices = new JsonArray();
        for (HostChoices.Entry e : HostChoices.all()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", e.id());
            row.addProperty("kind", e.kind());
            row.addProperty("name", e.name());
            hostChoices.add(row);
        }
        out.add("host_choices", hostChoices);
        HostChoices.Resolved host = HostChoices.resolve(savedHost, panel);
        if (host == null) {
            out.add("host", com.google.gson.JsonNull.INSTANCE);
        } else {
            JsonObject h = new JsonObject();
            h.addProperty("id", host.id());
            h.addProperty("kind", host.kind());
            h.addProperty("name", host.name());
            h.addProperty("source", host.source());
            out.add("host", h);
        }
        out.addProperty("tps_warn", conf.decimal(ConfKeys.TPS_WARN));
        out.addProperty("mspt_warn", conf.decimal(ConfKeys.MSPT_WARN));
        out.addProperty("disk_warn_pct", conf.integer(ConfKeys.DISK_WARN_PCT));
        out.addProperty("disk_fill_warn_days",
                conf.integer(ConfKeys.DISK_FILL_WARN_DAYS));
        out.addProperty("backup_stale_hours", rawInt(conf, ConfKeys.BACKUP_STALE_HOURS));
        out.addProperty("disk_io_latency_warn_ms",
                conf.decimal(ConfKeys.DISK_IO_LATENCY_WARN_MS));
        out.addProperty("chunk_write_pressure_enabled",
                conf.bool(ConfKeys.CHUNK_WRITE_PRESSURE_ENABLED));
        out.addProperty("chunk_write_growth_chunks",
                conf.integer(ConfKeys.CHUNK_WRITE_GROWTH_CHUNKS));
        out.addProperty("chunk_write_sustained_scans",
                conf.integer(ConfKeys.CHUNK_WRITE_SUSTAINED_SCANS));
        out.addProperty("metrics_context_banner",
                conf.bool(ConfKeys.METRICS_CONTEXT_BANNER));
        out.addProperty("cpu_display",
                ReportConfig.normalizeCpuDisplay(conf.string(ConfKeys.CPU_DISPLAY)));
        out.addProperty("update_check",
                conf.bool(ConfKeys.UPDATE_CHECK));
        out.addProperty("hostname", DashboardHttpServer.resolveHostname(serverContext));
        out.addProperty("ops_poll_sec", conf.integer(ConfKeys.OPS_POLL_SEC));
        out.addProperty("ops_log_scan_sec",
                conf.integer(ConfKeys.OPS_LOG_SCAN_SEC));
        out.addProperty("report_retention_count",
                conf.integer(ConfKeys.REPORT_RETENTION_COUNT));
        out.addProperty("report_retention_days",
                conf.integer(ConfKeys.REPORT_RETENTION_DAYS));
        out.addProperty("issue_keep_resolved_days", issueKeepDaysFromConf(conf));
        out.addProperty("issue_max_rows", conf.integer(ConfKeys.ISSUE_MAX_ROWS));
        out.addProperty("mod_history_days", conf.integer(ConfKeys.MOD_HISTORY_DAYS));
        out.addProperty("mod_history_max_entries", conf.integer(ConfKeys.MOD_HISTORY_MAX_ENTRIES));
        out.addProperty("player_history_days",
                dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore.resolveDays(
                        conf.raw(ConfKeys.PLAYER_HISTORY_DAYS.name()).orElse(null), ignored -> {}));
        out.addProperty("player_history_max_rows", conf.integer(ConfKeys.PLAYER_HISTORY_MAX_ROWS));
        out.addProperty("l1_retention_days", conf.integer(ConfKeys.L1_RETENTION_DAYS));
        out.addProperty("live_retention_hours", conf.integer(ConfKeys.LIVE_RETENTION_HOURS));
        out.addProperty("audit_log_retention_days", conf.integer(ConfKeys.AUDIT_LOG_RETENTION_DAYS));
        out.addProperty("audit_log_max_entries", conf.integer(ConfKeys.AUDIT_LOG_MAX_ENTRIES));
        out.addProperty("incident_max_files", conf.integer(ConfKeys.INCIDENT_MAX_FILES));
        out.addProperty("incident_story_max", conf.integer(ConfKeys.INCIDENT_STORY_MAX));
        out.addProperty("weekly_digest_history_max", conf.integer(ConfKeys.WEEKLY_DIGEST_HISTORY_MAX));
        out.addProperty("storage_pre_migrate_backups_keep", conf.integer(ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP));
        try {
            out.addProperty("live_sample_interval_seconds", ModRuntime.config().liveSampleIntervalSeconds());
        } catch (IllegalStateException e) {
            out.addProperty("live_sample_interval_seconds", 1);
        }
        out.add("checks", DetectorCheckCatalog.toJson(map));
        return out;
    }

    /** The stored choice (0..3650), or 30 when the file holds anything outside that range. */
    private static int issueKeepDaysFromConf(WatchtowerConf conf) {
        int fallback = Integer.parseInt(ConfKeys.ISSUE_KEEP_RESOLVED_DAYS.defaultValue());
        int days = rawInt(conf, ConfKeys.ISSUE_KEEP_RESOLVED_DAYS);
        return IssuePrune.isValidKeepDays(days) ? days : fallback;
    }

    /** The integer as the file holds it, with no clamp; the key default when absent, blank or not a number. */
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

    private static void handleConfigAudit(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.configAuditEnabled()) {
                JsonObject disabled = new JsonObject();
                disabled.addProperty("status", "disabled");
                disabled.addProperty("read_only", true);
                disabled.addProperty("source", "server.properties");
                disabled.addProperty("path", "server.properties");
                disabled.add("properties", new JsonArray());
                JsonObject summary = new JsonObject();
                summary.addProperty("fine", 0);
                summary.addProperty("consider", 0);
                summary.addProperty("missing", 0);
                disabled.add("summary", summary);
                DashboardHttpServer.sendJson(ex, 200, disabled);
                return;
            }
            ServerPropertiesReader.Result props = ServerPropertiesReader.read(serverContext.serverDirectory());
            JsonObject jvmHealth = null;
            try {
                JsonObject live = LiveMetricsService.get().getLiveResponse();
                if (live != null && live.has("latest") && live.get("latest").isJsonObject()) {
                    JsonObject latest = live.getAsJsonObject("latest");
                    if (latest.has("jvm_health_live") && latest.get("jvm_health_live").isJsonObject()) {
                        jvmHealth = latest.getAsJsonObject("jvm_health_live");
                    }
                }
            } catch (Exception ignored) {
            }
            DashboardHttpServer.sendJson(ex, 200, configAudit(props, jvmHealth));
        } catch (Exception e) {
            ModRuntime.logger().warn("Config audit failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("status", "unavailable");
            err.addProperty("read_only", true);
            err.addProperty("detail", e.getMessage() != null ? e.getMessage() : "Config audit failed");
            err.add("properties", new JsonArray());
            DashboardHttpServer.sendJson(ex, 200, err);
        }
    }

}
