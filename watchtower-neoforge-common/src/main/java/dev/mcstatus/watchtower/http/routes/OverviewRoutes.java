package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.AlwaysOnOpsLogScheduler;
import dev.mcstatus.watchtower.BackupPollScheduler;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.OpsPollScheduler;
import dev.mcstatus.watchtower.PlayerRosterService;
import dev.mcstatus.watchtower.PlayerSessionService;
import dev.mcstatus.watchtower.PlayerWindowService;
import dev.mcstatus.watchtower.QueryParams;
import dev.mcstatus.watchtower.RuleCards;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.analyze.ModRestartNudge;
import dev.mcstatus.watchtower.core.analyze.PerformanceBaselineTracker;
import dev.mcstatus.watchtower.core.analyze.PerformanceContext;
import dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.analyze.RssHeapEvaluator;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.http.Access;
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
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

public final class OverviewRoutes {
    private OverviewRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/live", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handleLive),
                new Route("/api/players", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePlayers),
                new Route("/api/players/week", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePlayersWeek),
                new Route("/api/samples", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handleSamples),
                new Route("/api/overview/meta", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, req -> handleOverviewMeta(deps, req)),
                new Route("/api/performance/rollups", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePerformanceRollups),
                new Route("/api/performance/insights", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePerformanceInsights),
                new Route("/api/performance/dashboard", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePerformanceDashboard),
                new Route("/api/performance/baseline", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, OverviewRoutes::handlePerformanceBaseline),
                new Route("/api/performance/export", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handlePerformanceExport),
                new Route("/api/server/icon", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OverviewRoutes::handleServerIcon));
    }

    private static void handleLive(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        JsonObject body = LiveMetricsService.get().getLiveResponse();
        body.addProperty("hostname", DashboardHttpServer.resolveHostname(req.server()));
        addStorageHealth(body, req.server());
        addBackupDiskFacts(body, req.server());
        DashboardHttpServer.sendJson(ex, 200, body);
    }

    private static final long BACKUP_FACTS_TTL_MS = 30_000L;
    private static volatile JsonObject cachedBackupFacts;
    private static volatile long cachedBackupFactsAt;

    /**
     * Adds {@code storage.backups_inside_server_dir} and {@code storage.backups_gb} when the live body carries a
     * storage object. Worked out from the backup folders and the stored backup inventory, kept for 30 seconds so
     * the Overview poll does not repeat it. Nothing is scanned here.
     */
    static void addBackupDiskFacts(JsonObject body, ServerContext server) {
        if (server == null || body == null || !body.has("storage") || !body.get("storage").isJsonObject()) {
            return;
        }
        long now = System.currentTimeMillis();
        JsonObject facts = cachedBackupFacts;
        if (facts == null || now - cachedBackupFactsAt >= BACKUP_FACTS_TTL_MS) {
            facts = new JsonObject();
            try {
                ReportConfig config = ModReportConfig.forServer(server);
                java.util.List<Path> dirs = dev.mcstatus.watchtower.core.collect.panel.CraftyCollector
                        .discoverBackupDirs(config, config.serverDir());
                JsonObject doc = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
                JsonObject backupsLive = doc.has(OpsCacheSchema.BACKUPS_LIVE)
                        && doc.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()
                        ? doc.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE) : null;
                dev.mcstatus.watchtower.core.analyze.BackupDiskFacts.apply(
                        facts, Path.of(config.serverDir()), dirs, backupsLive);
            } catch (Exception e) {
                // A facts failure leaves the two fields out; the live body is otherwise unchanged.
                facts = new JsonObject();
            }
            cachedBackupFacts = facts;
            cachedBackupFactsAt = now;
        }
        JsonObject storage = body.getAsJsonObject("storage");
        for (String key : facts.keySet()) {
            storage.add(key, facts.get(key));
        }
    }

    /**
     * Adds {@code storage.state}, {@code cause} and {@code since} to the live body only while the database is
     * degraded; the detail never goes out. The live body already carries the disk-usage {@code storage} object,
     * so the health fields go beside those fields instead of replacing them.
     */
    public static void addStorageHealth(JsonObject body, ServerContext server) {
        if (server == null) {
            return;
        }
        server.storage().health().current().ifPresent(h -> {
            JsonObject storage = body.has("storage") && body.get("storage").isJsonObject()
                    ? body.getAsJsonObject("storage")
                    : new JsonObject();
            storage.addProperty("state", "degraded");
            storage.addProperty("cause", h.cause() == dev.mcstatus.watchtower.core.storage.StorageHealth.Cause.DAMAGED
                    ? "damaged" : "stopped");
            storage.addProperty("since", h.since().toString());
            body.add("storage", storage);
        });
    }

    private static void handlePlayers(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject roster = PlayerRosterService.get().getRoster(serverContext);
        PlayerWindowService.get().addTo(roster, serverContext);
        PlayerSessionService.get().addLastSeen(roster, serverContext);
        JsonObject out = new JsonObject();
        out.add("player_directory", roster);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handlePlayersWeek(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Instant before = null;
        String rawBefore = req.query().get("before");
        if (rawBefore != null) {
            before = parseBefore(rawBefore);
            if (before == null) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "bad_before");
                err.addProperty("message", "before must be a whole number of milliseconds since 1970, above zero.");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
        }
        DashboardHttpServer.sendJson(ex, 200, PlayerSessionService.get().week(serverContext, before));
    }

    /** The {@code before} bound of the week route: epoch milliseconds above zero, or null when it is not that. */
    static Instant parseBefore(String raw) {
        if (raw == null || !raw.matches("[0-9]{1,15}")) {
            return null;
        }
        long ms = Long.parseLong(raw);
        return ms > 0 ? Instant.ofEpochMilli(ms) : null;
    }

    private static void handleSamples(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        int maxMinutes = ModRuntime.config().liveRetentionHours() * 60;
        Integer minutes = null;
        Integer hours = null;
        Integer maxPoints = null;
        Map<String, String> query = req.query();
        for (String key : List.of("minutes", "hours", "max_points")) {
            String raw = query.get(key);
            if (raw == null) {
                continue;
            }
            try {
                int v = Integer.parseInt(raw);
                switch (key) {
                    case "minutes" -> minutes = v;
                    case "hours" -> hours = v;
                    default -> maxPoints = v;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        int resolvedMaxPoints = maxPoints != null ? maxPoints : 2000;
        if (minutes != null) {
            minutes = Math.max(1, Math.min(maxMinutes, minutes));
            DashboardHttpServer.sendJson(ex, 200, LiveMetricsService.get().metrics().liveSamplesForMinutes(minutes, resolvedMaxPoints));
            return;
        }
        int resolvedHours = hours != null ? hours : 24;
        resolvedHours = Math.max(1, Math.min(2160, resolvedHours));
        DashboardHttpServer.sendJson(ex, 200, LiveMetricsService.get().metrics().liveSamplesForHours(resolvedHours, resolvedMaxPoints));
    }

    private static void handleServerIcon(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path icon = serverContext.serverDirectory().resolve("server-icon.png");
        if (!Files.isRegularFile(icon)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "No server icon");
            return;
        }
        byte[] bytes = Files.readAllBytes(icon);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "image/png");
        h.set("Cache-Control", "private, max-age=300");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void handleOverviewMeta(Deps deps, Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        if (deps.overviewMeta() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject cached;
        try {
            cached = deps.overviewMeta().get();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
        // The cache may hold an answer up to a minute old; the status the peek and the status route show is the
        // stored block. A moved grade or crash count rebuilds the answer (the fields that depend on it are cached too);
        // an unchanged one only gets the stored block laid over it.
        try {
            JsonElement section = StorageHandles.opsStoreForServer(serverContext.serverDirectory())
                    .readSection(OpsCacheSchema.STATUS);
            JsonObject stored = section != null && section.isJsonObject() ? section.getAsJsonObject() : null;
            if (OverviewMetaBuilder.statusMoved(cached, stored)) {
                deps.invalidateOverview().run();
                try {
                    cached = deps.overviewMeta().get();
                } catch (RuntimeException e) {
                    // the old answer stays, and the stored status still goes over it below; the cache already warned once
                }
            }
            JsonObject withQueue = stored;
            if (stored != null) {
                JsonObject doc = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
                withQueue = dev.mcstatus.watchtower.core.status.StatusQueueCounts.overlay(stored,
                        IssueRoutes.issuesListFor(doc == null ? new JsonObject() : doc),
                        StateManager.getAcknowledgedIssues(
                                WatchtowerPaths.statePath(serverContext)).keySet());
            }
            cached = OverviewMetaBuilder.withCurrentStatus(cached, withQueue);
        } catch (IOException ignored) {
            // an unreadable store keeps the cached answer
        }
        DashboardHttpServer.sendJson(ex, 200, cached);
    }

    public static JsonObject buildOverviewMeta(ServerContext serverContext) {
        try {
            return buildOverviewMetaOnce(serverContext);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static JsonObject buildOverviewMetaOnce(ServerContext serverContext) throws IOException {
        Path reportDir = WatchtowerPaths.reportDir(serverContext);
        Path serverDir = serverContext.serverDirectory();
        Map<String, String> map = new HashMap<>(
                WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh().present());
        ReportConfig config = ModReportConfig.forServer(serverContext);
        PanelInfo panel = PanelResolver.resolve(map, serverDir);
        String version = serverContext.modVersion();

        JsonObject optional = new JsonObject();
        try {
            JsonObject ops = StorageHandles.opsStoreForServer(serverDir).readDocument();
            if (ops != null) {
                if (ops.has(OpsCacheSchema.BACKUPS_LIVE) && ops.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                    JsonObject backupsLive = ops.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
                    if (backupsLive.has("last_backup") && backupsLive.get("last_backup").isJsonObject()) {
                        JsonObject lb = backupsLive.getAsJsonObject("last_backup").deepCopy();
                        if (!lb.has("size_gb") && lb.has("size_mb") && lb.get("size_mb").isJsonPrimitive()
                                && lb.get("size_mb").getAsJsonPrimitive().isNumber()) {
                            lb.addProperty("size_gb", lb.get("size_mb").getAsDouble() / 1024.0);
                        }
                        if (!lb.has("age_days") && lb.has("age_hours") && lb.get("age_hours").isJsonPrimitive()
                                && lb.get("age_hours").getAsJsonPrimitive().isNumber()) {
                            lb.addProperty("age_days", lb.get("age_hours").getAsDouble() / 24.0);
                        }
                        optional.add("last_backup", lb);
                    }
                }
                if (ops.has(OpsCacheSchema.BACKUP_EXTERNAL) && ops.get(OpsCacheSchema.BACKUP_EXTERNAL).isJsonObject()) {
                    optional.add("backup_external", ops.getAsJsonObject(OpsCacheSchema.BACKUP_EXTERNAL).deepCopy());
                }
            }
        } catch (IOException ignored) {
        }
        JsonObject systemBasics = HostMetricsCollector.collectSystemBasics(serverDir.toAbsolutePath().toString());

        JsonObject meta = OverviewMetaBuilder.build(
                reportDir, serverDir, panel.panelId(), systemBasics, optional, version, config);
        JsonObject updateCheck = meta.has("update_check") ? meta.getAsJsonObject("update_check") : new JsonObject();
        updateCheck.addProperty("checked_at", Instant.now().toString());
        meta.add("update_check", updateCheck);
        applyRssHint(meta);
        applyScorecardAndOpsMeta(serverContext, meta, reportDir, config, optional, systemBasics);
        RuleCards.applyAdvice(meta, serverContext);
        return meta;
    }

    private static void applyScorecardAndOpsMeta(
            ServerContext serverContext, JsonObject meta, Path reportDir, ReportConfig config,
            JsonObject optional, JsonObject systemBasics) {
        if (serverContext == null) {
            return;
        }
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(serverContext);
        JsonObject opsCache;
        try {
            opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
        } catch (IOException e) {
            opsCache = OpsCacheReader.empty();
        }
        if (opsCache.has(OpsCacheSchema.UPDATED_AT)) {
            meta.addProperty("ops_cache_updated_at", opsCache.get(OpsCacheSchema.UPDATED_AT).getAsString());
        }
        if (opsCache.has(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT)
                && !opsCache.get(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT).isJsonNull()) {
            meta.addProperty("last_support_compose_at",
                    opsCache.get(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT).getAsString());
        }
        JsonObject facts = new JsonObject();
        if (systemBasics != null) {
            facts.add("system", systemBasics);
        }
        if (optional != null) {
            facts.add("optional", optional);
        }
        JsonObject liveLatest = null;
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            if (live != null) {
                liveLatest = live.has("latest") && live.get("latest").isJsonObject()
                        ? live.getAsJsonObject("latest") : live;
                if (live.has("chunky_pregen") && live.get("chunky_pregen").isJsonObject()) {
                    if (liveLatest == null) {
                        liveLatest = new JsonObject();
                    }
                    liveLatest.add("chunky_pregen", live.getAsJsonObject("chunky_pregen").deepCopy());
                }
                if (live.has("dh_pregen") && live.get("dh_pregen").isJsonObject()) {
                    if (liveLatest == null) {
                        liveLatest = new JsonObject();
                    }
                    liveLatest.add("dh_pregen", live.getAsJsonObject("dh_pregen").deepCopy());
                }
            }
        } catch (Exception ignored) {
        }
        OverviewMetaBuilder.applyOpsMeta(
                meta, facts, opsCache, rollupsPath,
                WatchtowerPaths.statePath(serverContext),
                config, OverviewMetaBuilder.scorecardLowTpsMinutes(RulebookRuntime.limits()),
                OpsPollScheduler.get().isPollActive(),
                AlwaysOnOpsLogScheduler.get().isActive(),
                BackupPollScheduler.get().isActive(),
                liveLatest, RulebookRuntime.limits());
        attachModRestartNudge(serverContext, meta);
    }

    private static void attachModRestartNudge(ServerContext serverContext, JsonObject meta) {
        try {
            if (serverContext == null) {
                meta.add("mod_restart_nudge", ModRestartNudge.inactive());
                return;
            }
            Path statePath = WatchtowerPaths.statePath(serverContext);
            long bootEpoch = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime() / 1000L;
            JsonObject nudge = ModRestartNudge.readAndClear(statePath, bootEpoch);
            meta.add("mod_restart_nudge", nudge);
        } catch (Exception ignored) {
            meta.add("mod_restart_nudge", ModRestartNudge.inactive());
        }
    }

    private static void handlePerformanceRollups(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        int hours = QueryParams.intParam(req.query(), "hours", 24);
        hours = Math.max(1, Math.min(2160, hours));
        DashboardHttpServer.sendJson(ex, 200, LiveMetricsService.get().metrics().rollupApiResponse(hours));
    }

    /**
     * The window label for the span the answer really used (R45 D15). {@link PerformanceInsightEngine#windowToHours}
     * maps {@code 30d} to 720 hours and every other label to 168, so an unknown label is answered as {@code 7d}.
     */
    static String answeredWindow(String asked) {
        return PerformanceInsightEngine.windowToHours(asked) == 720 ? "30d" : "7d";
    }

    /** Hours of rollup rows the answer can hold: the asked span, cut to the rollup retention (R45 D15). */
    static int dataHours(int hours, int retentionDays) {
        return Math.max(0, Math.min(hours, retentionDays * 24));
    }

    /**
     * The insights answer for the running server: the live limits, and the server's scope, so a rule's
     * {@code applies_to} is matched against it (R15b spec 5.9).
     */
    static JsonObject insightsFor(List<JsonObject> rows, String window, ReportConfig config,
                                  ServerContext serverContext) {
        return PerformanceInsightEngine.analyze(rows, window,
                OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config),
                Instant.now(), RulebookRuntime.limits(),
                PerformanceInsightEngine.metaOf(RuleCards.scopeOf(serverContext)));
    }

    private static void handlePerformanceInsights(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String window = answeredWindow(req.query().get("window"));
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.l1RollupEnabled()) {
                JsonObject disabled = new JsonObject();
                disabled.addProperty("enabled", false);
                disabled.addProperty("window", window);
                DashboardHttpServer.sendJson(ex, 200, disabled);
                return;
            }
            int hours = PerformanceInsightEngine.windowToHours(window);
            List<JsonObject> rows = LiveMetricsService.get().metrics().rollupsForHours(hours);
            JsonObject out = insightsFor(rows, window, config, serverContext);
            out.addProperty("data_hours", dataHours(hours, config.l1RetentionDays()));
            RuleCards.applyInsights(out, serverContext);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Performance insights failed: {}", e.toString());
            ErrorBody.send(ex, 500, "insights_failed", RulebookText.say("text.common.insights_failed", RulebookText.values()));
        }
    }

    /** The dashboard context for the running server: its scope rides on the context (R15b D47, spec 5.9). */
    static PerformanceContext scopedContext(PerformanceContext ctx, ServerContext serverContext) {
        return ctx.withMeta(PerformanceInsightEngine.metaOf(RuleCards.scopeOf(serverContext)));
    }

    private static void handlePerformanceDashboard(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        // Response contract: PerformanceDashboardBuilderTest + PerformanceDashboardBuilder.build
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String window = answeredWindow(req.query().get("window"));
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.l1RollupEnabled()) {
                JsonObject disabled = new JsonObject();
                disabled.addProperty("enabled", false);
                disabled.addProperty("window", window);
                DashboardHttpServer.sendJson(ex, 200, disabled);
                return;
            }
            int hours = PerformanceInsightEngine.windowToHours(window);
            Path rollupsPath = WatchtowerPaths.performanceRollupsPath(serverContext);
            int loadHours = Math.min(hours * 2, config.l1RetentionDays() * 24);
            List<JsonObject> rows = LiveMetricsService.get().metrics().rollupsForHours(loadHours);

            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            List<JsonObject> incidents = StorageHandles.incidentStore(
                    WatchtowerPaths.incidentsDir(serverContext)).listSummaries(50);

            JsonObject scorecardPerf = null;
            try {
                JsonObject scorecard = ScorecardBuilder.build(
                        opsCache,
                        rollupsPath,
                        OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config),
                        OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                        OverviewMetaBuilder.scorecardLowTpsMinutes(RulebookRuntime.limits()));
                if (scorecard.has("performance")) {
                    scorecardPerf = scorecard.getAsJsonObject("performance");
                }
            } catch (Exception e) {
                // The answer goes out without the scorecard block; say why at debug (R45 T5a).
                ModRuntime.logger().debug("Performance dashboard scorecard skipped: {}", e.toString());
            }

            Double xmxGb = null;
            String xmxSource = null;
            Double hostMemGb = null;
            String ramSource = null;
            try {
                JsonObject liveResp = LiveMetricsService.get().getLiveResponse();
                if (liveResp != null && liveResp.has("latest") && liveResp.get("latest").isJsonObject()) {
                    JsonObject latest = liveResp.getAsJsonObject("latest");
                    if (latest.has("jvm_health_live") && latest.get("jvm_health_live").isJsonObject()) {
                        JsonObject jh = latest.getAsJsonObject("jvm_health_live");
                        if (jh.has("xmx_gb") && !jh.get("xmx_gb").isJsonNull()) {
                            xmxGb = jh.get("xmx_gb").getAsDouble();
                            xmxSource = "live";
                        } else if (jh.has("heap_max_gb") && !jh.get("heap_max_gb").isJsonNull()) {
                            xmxGb = jh.get("heap_max_gb").getAsDouble();
                            xmxSource = "live";
                        }
                    }
                    if (xmxGb == null && latest.has("heap_mb") && latest.get("heap_mb").isJsonObject()) {
                        JsonObject heap = latest.getAsJsonObject("heap_mb");
                        if (heap.has("max") && !heap.get("max").isJsonNull()) {
                            xmxGb = heap.get("max").getAsDouble() / 1024.0;
                            xmxSource = "live";
                        }
                    }
                    if (latest.has("mem_total_gb") && !latest.get("mem_total_gb").isJsonNull()) {
                        hostMemGb = latest.get("mem_total_gb").getAsDouble();
                    }
                    if (latest.has("ram_source") && !latest.get("ram_source").isJsonNull()) {
                        ramSource = latest.get("ram_source").getAsString();
                    }
                    if (latest.has("java_xmx_gb") && !latest.get("java_xmx_gb").isJsonNull() && xmxGb == null) {
                        xmxGb = latest.get("java_xmx_gb").getAsDouble();
                        xmxSource = "live";
                    }
                }
                if (liveResp != null && liveResp.has("ram_envelope") && liveResp.get("ram_envelope").isJsonObject()) {
                    JsonObject env = liveResp.getAsJsonObject("ram_envelope");
                    if (hostMemGb == null && env.has("host_mem_gb") && !env.get("host_mem_gb").isJsonNull()) {
                        hostMemGb = env.get("host_mem_gb").getAsDouble();
                    }
                    if ((ramSource == null || ramSource.isBlank())
                            && env.has("ram_source") && !env.get("ram_source").isJsonNull()) {
                        ramSource = env.get("ram_source").getAsString();
                    }
                }
            } catch (Exception ignored) {
            }

            long windowStart = java.time.Instant.now().getEpochSecond() - (long) hours * 3600L;
            Path statePath = WatchtowerPaths.statePath(serverContext);
            JsonObject perfBaseline = null;
            try {
                boolean critical = false;
                int unreviewed = 0;
                if (scorecardPerf != null) {
                    // scorecard performance block may not carry grade — check full scorecard via ops
                }
                try {
                    JsonObject scorecardFull = ScorecardBuilder.build(
                            opsCache, rollupsPath,
                            OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config),
                            OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config), OverviewMetaBuilder.scorecardLowTpsMinutes(RulebookRuntime.limits()));
                    OverviewMetaBuilder.adoptStoredStatus(scorecardFull, opsCache);
                    if (scorecardFull.has("grade") && "critical".equalsIgnoreCase(
                            scorecardFull.get("grade").getAsString())) {
                        critical = true;
                    }
                    if (scorecardFull.has("crashes") && scorecardFull.get("crashes").isJsonObject()) {
                        JsonObject cr = scorecardFull.getAsJsonObject("crashes");
                        if (cr.has("unreviewed")) {
                            unreviewed = cr.get("unreviewed").getAsInt();
                        }
                    }
                } catch (Exception ignored) {
                }
                int healthyStreak = StateManager.getLagHealthyStreak(statePath);
                PerformanceBaselineTracker.maybeAutoCapture(
                        statePath, rows, config.baselineAutoCapture(),
                        healthyStreak, critical, unreviewed);
                perfBaseline = PerformanceBaselineTracker.getBaseline(statePath);
            } catch (Exception e) {
                ModRuntime.logger().debug("Perf baseline auto-capture skipped: {}", e.toString());
            }
            Double diskFreeGb = null;
            Double diskUsePct = null;
            JsonObject storageOptional = null;
            try {
                JsonObject liveResp = LiveMetricsService.get().getLiveResponse();
                if (liveResp != null && liveResp.has("latest") && liveResp.get("latest").isJsonObject()) {
                    JsonObject latest = liveResp.getAsJsonObject("latest");
                    if (latest.has("disk_free_gb") && !latest.get("disk_free_gb").isJsonNull()) {
                        diskFreeGb = latest.get("disk_free_gb").getAsDouble();
                    }
                    if (latest.has("disk_use_pct") && !latest.get("disk_use_pct").isJsonNull()) {
                        diskUsePct = latest.get("disk_use_pct").getAsDouble();
                    }
                }
            } catch (Exception ignoredDisk) {
            }
            if ((diskFreeGb == null || diskUsePct == null)
                    && opsCache.has(OpsCacheSchema.DISK_PROJECTION)
                    && opsCache.get(OpsCacheSchema.DISK_PROJECTION).isJsonObject()) {
                JsonObject dp = opsCache.getAsJsonObject(OpsCacheSchema.DISK_PROJECTION);
                if (diskFreeGb == null && dp.has("disk_free_gb") && !dp.get("disk_free_gb").isJsonNull()) {
                    diskFreeGb = dp.get("disk_free_gb").getAsDouble();
                }
                if (diskUsePct == null && dp.has("disk_use_pct") && !dp.get("disk_use_pct").isJsonNull()) {
                    diskUsePct = dp.get("disk_use_pct").getAsDouble();
                }
            }

            PerformanceContext ctx = new PerformanceContext(
                    opsCache, incidents, scorecardPerf, windowStart, xmxGb, xmxSource,
                    perfBaseline, OverviewMetaBuilder.baselineRegressionPct(RulebookRuntime.limits()),
                    diskFreeGb, diskUsePct, storageOptional,
                    config.diskFillWarnDays(), config.diskFillLookbackHours(),
                    config.diskFillMinSpanHours(), config.diskFillOutlierGb(),
                    config.diskIoLatencyWarnMs(),
                    hostMemGb, ramSource);
            JsonObject out = PerformanceDashboardBuilder.build(rows, window,
                    OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                    OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config), scopedContext(ctx, serverContext),
                    RulebookRuntime.limits());
            out.addProperty("data_hours", dataHours(hours, config.l1RetentionDays()));
            RuleCards.applyInsights(out, serverContext);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Performance dashboard failed: {}", e.toString());
            ErrorBody.send(ex, 500, "dashboard_failed", RulebookText.say("text.common.dashboard_failed", RulebookText.values()));
        }
    }

    private static void handlePerformanceBaseline(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            JsonObject json = req.json();
            String action = json.has("action") ? json.get("action").getAsString() : "set_now";
            if (!"set_now".equals(action)) {
                JsonObject err = new JsonObject();
                err.addProperty("error", "unsupported action");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            ReportConfig config = ModReportConfig.forServer(serverContext);
            // Need ≥7d for evaluate(); setBaselineNow still uses last 24h from these rows.
            int loadHours = Math.min(
                    Math.max(PerformanceBaselineTracker.COMPARE_WINDOW_HOURS, 168),
                    config.l1RetentionDays() * 24);
            List<JsonObject> rows = LiveMetricsService.get().metrics().rollupsForHours(loadHours);
            Path statePath = WatchtowerPaths.statePath(serverContext);
            JsonObject baseline = PerformanceBaselineTracker.setBaselineNow(statePath, rows);
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            JsonObject modsInv = opsCache.has(OpsCacheSchema.MODS_INVENTORY)
                    && opsCache.get(OpsCacheSchema.MODS_INVENTORY).isJsonObject()
                    ? opsCache.getAsJsonObject(OpsCacheSchema.MODS_INVENTORY) : null;
            JsonObject eval = PerformanceBaselineTracker.evaluate(
                    baseline, rows, OverviewMetaBuilder.baselineRegressionPct(RulebookRuntime.limits()), modsInv);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("baseline", baseline);
            out.add("baseline_regression", eval);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Performance baseline set failed: {}", e.toString());
            ErrorBody.send(ex, 500, "baseline_failed", RulebookText.say("text.common.baseline_failed", RulebookText.values()));
        }
    }

    private static void handlePerformanceExport(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String window = req.query().get("window");
        if (window == null || window.isBlank()) {
            window = "7d";
        }
        String format = req.query().get("format");
        if (format != null && !format.isBlank() && !"csv".equalsIgnoreCase(format)) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Only format=csv is supported");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            int hours = PerformanceInsightEngine.windowToHours(window);
            List<JsonObject> rows = LiveMetricsService.get().metrics().rollupsForHours(hours);
            String csv = PerformanceInsightEngine.rowsToCsv(rows);
            String filename = "watchtower-performance-" + window + ".csv";
            Headers h = ex.getResponseHeaders();
            DashboardAuthHttp.applySecurityHeaders(h);
            h.set("Content-Type", "text/csv; charset=utf-8");
            h.set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
            byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception e) {
            ModRuntime.logger().warn("Performance export failed: {}", e.toString());
            DashboardHttpServer.send(ex, 500, "text/plain", "export failed");
        }
    }

    private static void applyRssHint(JsonObject meta) {
        double ratioWarn = RulebookRuntime.limits().value("limit.memory.rss_heap_ratio_warn");
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            JsonObject latest = live.has("latest") && live.get("latest").isJsonObject()
                    ? live.getAsJsonObject("latest") : live;
            Double rss = latest.has("java_rss_gb") && !latest.get("java_rss_gb").isJsonNull()
                    ? latest.get("java_rss_gb").getAsDouble() : null;
            Double heapMaxGb = null;
            if (latest.has("heap_mb") && latest.get("heap_mb").isJsonObject()) {
                JsonObject heap = latest.getAsJsonObject("heap_mb");
                if (heap.has("max")) {
                    heapMaxGb = heap.get("max").getAsDouble() / 1024.0;
                }
            }
            if (heapMaxGb == null && latest.has("java_xmx_gb") && !latest.get("java_xmx_gb").isJsonNull()) {
                heapMaxGb = latest.get("java_xmx_gb").getAsDouble();
            }
            meta.add("rss_hint", RssHeapEvaluator.evaluate(rss, heapMaxGb, ratioWarn));
        } catch (Exception ignored) {
            meta.add("rss_hint", RssHeapEvaluator.evaluate(null, null, ratioWarn));
        }
    }
}
