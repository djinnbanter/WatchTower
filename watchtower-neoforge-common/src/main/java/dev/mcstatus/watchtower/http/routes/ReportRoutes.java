package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.ActivityScanCache;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.FactsCache;
import dev.mcstatus.watchtower.ModMutateHttp;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.QueryParams;
import dev.mcstatus.watchtower.ReportIndex;
import dev.mcstatus.watchtower.SupportComposeRunner;
import dev.mcstatus.watchtower.SupportComposeService;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SparkPaths;
import dev.mcstatus.watchtower.core.ops.ActivityLedgerScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.report.SupportBundleCatalog;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.SupportQualityGate;
import dev.mcstatus.watchtower.core.report.SupportSafePaths;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

public final class ReportRoutes {
    private static final Gson GSON = new GsonBuilder().create();

    private ReportRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/support/bundle", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleSupportBundle),
                new Route("/api/support/catalog", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleSupportCatalog),
                new Route("/api/support/compose", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.SUPPORT_COMPOSE, RequestBodies.JSON, Upload.JSON,
                        false, false, true, false, ReportRoutes::handleSupportCompose),
                new Route("/api/support/quality-gate", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, false, true, false, ReportRoutes::handleSupportQualityGate),
                new Route("/api/reports/latest", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleReportsLatest),
                new Route("/api/reports/index", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleReportsIndex),
                new Route("/api/reports/get", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleReportsGet),
                new Route("/api/reports/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleReportsStatus),
                new Route("/api/reports/run", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, ReportRoutes::handleReportsRun),
                new Route("/api/activity", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, ReportRoutes::handleActivity),
                new Route("/api/activity/scan", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, true, true, false, ReportRoutes::handleActivityScan));
    }

    private static void handleSupportCatalog(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext);
        Path serverDir = serverContext.serverDirectory();
        Path sparkDir = SparkPaths.uploadDir(serverDir, config);
        if (!SparkPaths.isUnderRoot(serverDir, sparkDir)) {
            sparkDir = WatchtowerFiles.sparkUploadDir(serverDir);
        }
        JsonObject catalog = SupportBundleCatalog.build(new SupportBundleCatalog.Request(
                serverDir,
                SupportComposeService.sources(serverDir),
                sparkDir));
        DashboardHttpServer.sendJson(ex, 200, catalog);
    }

    private static void handleSupportQualityGate(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        SupportComposeOptions options = SupportComposeOptions.fromJson(json);
        ReportConfig config = ModReportConfig.forServer(serverContext);
        Path serverDir = serverContext.serverDirectory();
        Path sparkDir = SparkPaths.uploadDir(serverDir, config);
        if (!SparkPaths.isUnderRoot(serverDir, sparkDir)) {
            sparkDir = WatchtowerFiles.sparkUploadDir(serverDir);
        }
        SupportSources sources = SupportComposeService.sources(serverDir);
        JsonObject opsDocument;
        JsonObject catalog;
        try {
            opsDocument = sources.ops().readDocument();
            catalog = SupportBundleCatalog.build(new SupportBundleCatalog.Request(serverDir, sources, sparkDir));
        } catch (IOException e) {
            JsonObject out = SupportQualityGate.failOpen("Could not fully check this pack.").toJson();
            out.addProperty("ok", true);
            DashboardHttpServer.sendJson(ex, 200, out);
            return;
        }
        SupportQualityGate.Result result = SupportQualityGate.evaluate(
                serverDir, opsDocument, catalog, options, config.loader(), serverContext.loaderVersion());
        JsonObject out = result.toJson();
        out.addProperty("ok", true);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleSupportCompose(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        if (!SupportComposeService.sources(serverContext.serverDirectory()).hasData()) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "no_data");
            err.addProperty("message", "WatchTower has not finished its first scan yet. Wait a minute, then try Support again.");
            DashboardHttpServer.sendJson(ex, 404, err);
            return;
        }
        JsonObject json = req.json();
        SupportComposeOptions options = SupportComposeOptions.fromJson(json);
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginReport()) {
            JsonObject busy = new JsonObject();
            busy.addProperty("status", "already_running");
            busy.addProperty("running", true);
            busy.addProperty("mode", "support_compose");
            DashboardHttpServer.sendJson(ex, 409, busy);
            return;
        }
        state.setReportStage("compose", "Composing support bundle");
        SupportComposeOptions finalOptions = options;
        if (!state.handOff(SupportComposeRunner.JOB, () -> SupportComposeRunner.continueAfterBegin(
                        serverContext, state, msg -> ModRuntime.logger().info("[Watchtower] {}", msg), false, finalOptions),
                () -> state.finishReport(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null, null, null, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("status", "started");
        ok.addProperty("mode", "support_compose");
        ok.addProperty("running", true);
        ok.addProperty("preset", options.preset().name());
        ok.addProperty("message", "Composing support bundle. Poll /api/reports/status, then GET /api/support/bundle.");
        DashboardHttpServer.sendJson(ex, 202, ok);
    }

    private static void handleSupportBundle(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (state.isReportRunning()) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "compose_running");
            err.addProperty("message", "Support compose still running — wait for zip_ready.");
            DashboardHttpServer.sendJson(ex, 409, err);
            return;
        }
        Path zipPath = resolveSupportZipDownload(serverContext, req.query().get("path"), state);
        if (zipPath == null || !Files.isRegularFile(zipPath)) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "not_ready");
            err.addProperty("message", "No support zip ready — POST /api/support/compose first.");
            DashboardHttpServer.sendJson(ex, 404, err);
            return;
        }
        long size = Files.size(zipPath);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/zip");
        h.set("Content-Disposition", "attachment; filename=\"" + zipPath.getFileName() + "\"");
        ex.sendResponseHeaders(200, size);
        try (InputStream in = Files.newInputStream(zipPath); OutputStream os = ex.getResponseBody()) {
            in.transferTo(os);
        }
    }

    private static Path resolveSupportZipDownload(ServerContext serverContext, String requested,
                                                  WatchtowerRuntimeState state) {
        Path reportDir = WatchtowerPaths.reportDir(serverContext);
        if (requested != null && !requested.isBlank()) {
            String bare = requested.substring(Math.max(requested.lastIndexOf('/'), requested.lastIndexOf('\\')) + 1);
            if (!SupportSafePaths.isSafeBasename(bare) || !bare.startsWith("watchtower-support-") || !bare.endsWith(".zip")) {
                return null;
            }
            return SupportSafePaths.resolveBasename(reportDir, bare);
        }
        String last = state.getLastFullPath();
        if (last != null && !last.isBlank()) {
            Path p = Path.of(last);
            Path bare = SupportSafePaths.resolveBasename(reportDir, p.getFileName().toString());
            if (bare != null && Files.isRegularFile(bare)
                    && bare.getFileName().toString().startsWith("watchtower-support-")) {
                return bare;
            }
        }
        return null;
    }

    private static void handleReportsLatest(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path reportDir = WatchtowerPaths.reportDir(serverContext);
        ReportRef latest = DashboardHttpServer.latestReportRef(reportDir);
        if (latest == null) {
            JsonObject empty = new JsonObject();
            empty.addProperty("error", "no_report");
            DashboardHttpServer.sendJson(ex, 404, empty);
            return;
        }
        ReportStore reports = StorageHandles.reportStore(reportDir);
        JsonObject factsObject = FactsCache.deepCopy(reportDir);
        if (factsObject == null) {
            JsonObject empty = new JsonObject();
            empty.addProperty("error", "no_report");
            DashboardHttpServer.sendJson(ex, 404, empty);
            return;
        }
        dropPageText(factsObject);
        Path facts = reportDir.resolve(latest.factsName());
        Path brief = DashboardHttpServer.briefFile(reportDir, latest);
        JsonObject out = new JsonObject();
        if (Files.isRegularFile(facts)) {
            out.addProperty("facts_path", facts.toString());
        }
        out.add("facts", factsObject);
        String briefText = reports.brief(latest.id());
        if (briefText != null) {
            out.addProperty("brief", briefText);
        }
        if (brief != null && Files.isRegularFile(brief)) {
            out.addProperty("brief_path", brief.toString());
        }
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleReportsIndex(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonArray reports = new JsonArray();
        Path dir = WatchtowerPaths.reportDir(serverContext);
        // BAU index excludes Support-compose facts (-support-); /api/reports/get may still load by explicit name.
        List<ReportIndex.Entry> facts = new ArrayList<>();
        for (ReportIndex.Entry indexed : ReportIndex.entries(dir)) {
            if (!ReportNames.supportArtifact(indexed.factsName())) {
                facts.add(indexed);
            }
        }
        // SQLite listReports reverses equal modified times so the later row is latest. The engine is read once.
        if (sqliteOrder(serverContext)) {
            Collections.reverse(facts);
        }
        facts.sort(Comparator.comparingLong(ReportIndex.Entry::modifiedAtMs).reversed());
        int i = 0;
        for (ReportIndex.Entry indexed : facts) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", i == 0 ? "latest" : "prev-" + i);
            entry.addProperty("label", indexed.id());
            entry.addProperty("facts", indexed.factsName());
            entry.addProperty("brief", indexed.briefName());
            if (indexed.generated() != null) {
                entry.addProperty("generated", indexed.generated());
            }
            if (indexed.windowStart() != null) {
                entry.addProperty("window_start", indexed.windowStart());
            }
            if (indexed.lookbackHours() != null) {
                entry.addProperty("lookback_hours", indexed.lookbackHours());
            }
            reports.add(entry);
            i++;
        }
        JsonObject out = new JsonObject();
        out.add("reports", reports);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleReportsGet(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String factsName = req.query().get("facts");
        if (factsName == null || factsName.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing facts parameter");
            return;
        }
        String id = SupportSafePaths.isSafeBasename(factsName) ? ReportNames.idFromFactsName(factsName) : null;
        if (id == null) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid facts filename");
            return;
        }
        Path dir = WatchtowerPaths.reportDir(serverContext);
        Path facts = dir.resolve(factsName).normalize();
        if (!facts.startsWith(dir)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Report not found");
            return;
        }
        ReportStore reportStore = StorageHandles.reportStore(dir);
        String factsJson = reportStore.factsJson(id);
        if (factsJson == null) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Report not found");
            return;
        }
        Path brief = dir.resolve(ReportNames.briefName(id));
        JsonObject out = new JsonObject();
        if (Files.isRegularFile(facts)) {
            out.addProperty("facts_path", facts.toString());
        }
        JsonObject factsObject = GSON.fromJson(factsJson, JsonObject.class);
        dropPageText(factsObject);
        out.add("facts", factsObject);
        String briefText = reportStore.brief(id);
        if (briefText != null) {
            out.addProperty("brief", briefText);
        }
        if (Files.isRegularFile(brief)) {
            out.addProperty("brief_path", brief.toString());
        }
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    /**
     * A report saved before beta.6 still holds each mod's Modrinth page text; the report answers leave it out, as new
     * reports do. GET /api/mods/modrinth-text serves the text one mod at a time. Changes the object it is given.
     */
    static void dropPageText(JsonObject facts) {
        if (facts != null && facts.has("optional") && facts.get("optional").isJsonObject()) {
            dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.dropPageText(facts.getAsJsonObject("optional"));
        }
    }

    private static void handleReportsStatus(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        WatchtowerRuntimeState state = ModRuntime.requireState();
        JsonObject out = new JsonObject();
        out.addProperty("running", state.isReportRunning());
        if (state.isReportRunning()) {
            String stage = state.getReportStage();
            if (stage != null && !stage.isBlank()) {
                out.addProperty("stage", stage);
            }
            String stageLabel = state.getReportStageLabel();
            if (stageLabel != null && !stageLabel.isBlank()) {
                out.addProperty("stage_label", stageLabel);
            }
            String stageDetail = state.getReportStageDetail();
            if (stageDetail != null && !stageDetail.isBlank()) {
                out.addProperty("stage_detail", stageDetail);
            }
        }
        state.getLastReportStarted().ifPresent(t -> out.addProperty("started_at", t.toString()));
        state.getLastReportFinished().ifPresent(t -> out.addProperty("finished_at", t.toString()));
        out.addProperty("success", state.isLastReportSuccess());
        out.addProperty("message", state.getLastReportMessage());
        out.addProperty("mode", "support_compose");
        String factsPath = state.getLastFactsPath();
        if (factsPath != null && !factsPath.isBlank()) {
            out.addProperty("facts_path", factsPath);
        }
        String zipPath = state.getLastFullPath();
        boolean zipReady = false;
        if (zipPath != null && !zipPath.isBlank()) {
            out.addProperty("zip_path", zipPath);
            try {
                Path p = Path.of(zipPath);
                zipReady = !state.isReportRunning()
                        && state.isLastReportSuccess()
                        && Files.isRegularFile(p)
                        && p.getFileName().toString().startsWith("watchtower-support-");
            } catch (Exception ignored) {
            }
        }
        out.addProperty("zip_ready", zipReady);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleReportsRun(Request req) throws IOException {
        // Legacy alias for POST /api/support/compose (Quick preset unless body supplies options).
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        SupportSources runSources = SupportComposeService.sources(serverContext.serverDirectory());
        if (!DashboardHttpServer.reportsRunHasData(runSources.ops(), runSources.rollups())) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "no_data");
            err.addProperty("message", "WatchTower has not finished its first scan yet. Wait a minute, then try Support again.");
            DashboardHttpServer.sendJson(ex, 404, err);
            return;
        }
        JsonObject json = req.json();
        SupportComposeOptions options = json.has("preset")
                ? SupportComposeOptions.fromJson(json)
                : SupportComposeOptions.quickDefaults();
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginReport()) {
            JsonObject busy = new JsonObject();
            busy.addProperty("status", "already_running");
            busy.addProperty("running", true);
            busy.addProperty("mode", "support_compose");
            DashboardHttpServer.sendJson(ex, 409, busy);
            return;
        }
        state.setReportStage("compose", "Composing support bundle");
        SupportComposeOptions finalOptions = options;
        if (!state.handOff(SupportComposeRunner.JOB, () -> SupportComposeRunner.continueAfterBegin(
                        serverContext, state, msg -> ModRuntime.logger().info("[Watchtower] {}", msg), false, finalOptions),
                () -> state.finishReport(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null, null, null, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("status", "started");
        ok.addProperty("mode", "support_compose");
        ok.addProperty("running", true);
        ok.addProperty("message",
                "Composing support bundle from continuous data. Poll /api/reports/status, then GET /api/support/bundle.");
        DashboardHttpServer.sendJson(ex, 202, ok);
    }

    private static void handleActivity(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        int hours = QueryParams.intParam(req.query(), "hours", 24);
        int maxHours = ModRuntime.config().liveRetentionHours();
        hours = Math.max(1, Math.min(maxHours, hours));
        long cutoff = Instant.now().getEpochSecond() - (long) hours * 3600L;

        NewestEvents events = new NewestEvents(ACTIVITY_EVENT_CAP);

        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            if (opsCache.has(OpsCacheSchema.ACTIVITY)) {
                JsonObject activity = opsCache.getAsJsonObject(OpsCacheSchema.ACTIVITY);
                if (activity.has(OpsCacheSchema.ACTIVITY_EVENTS)) {
                    events.offerAll(activity.getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS), cutoff);
                }
            }
        } catch (IOException ignored) {
        }

        Path dir = WatchtowerPaths.reportDir(serverContext);
        if (Files.isDirectory(dir)) {
            try {
                ReportStore reportStore = StorageHandles.reportStore(dir);
                for (ReportIndex.Entry indexed : ReportIndex.entries(dir)) {
                    try {
                        String factsJson = reportStore.factsJson(indexed.id());
                        if (factsJson == null) {
                            continue;
                        }
                        JsonObject root = GSON.fromJson(factsJson, JsonObject.class);
                        if (!root.has("events")) {
                            continue;
                        }
                        events.offerAll(root.getAsJsonArray("events"), cutoff);
                    } catch (Exception ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }

        JsonArray sorted = events.toNewestFirst();
        JsonObject out = new JsonObject();
        out.add("events", sorted);
        out.addProperty("hours", hours);
        out.addProperty("count", sorted.size());
        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            if (opsCache.has(OpsCacheSchema.INCIDENT_STORIES)
                    && opsCache.get(OpsCacheSchema.INCIDENT_STORIES).isJsonArray()) {
                out.add("incident_stories", opsCache.getAsJsonArray(OpsCacheSchema.INCIDENT_STORIES).deepCopy());
            } else {
                out.add("incident_stories", new JsonArray());
            }
        } catch (IOException e) {
            out.add("incident_stories", new JsonArray());
        }
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static final int ACTIVITY_EVENT_CAP = 2000;

    /**
     * Collects activity events from every source and keeps only the newest {@code cap}. A min-heap on time holds
     * the candidates, so memory stays at the cap however many events a busy server has in the window.
     * Repeats (same time, type and detail) are dropped; equal times keep the order they arrived in.
     */
    static final class NewestEvents {
        private record Entry(JsonObject event, long epoch, long seq, String key) {
        }

        private final int cap;
        private long seq;
        private final Set<String> keys = new HashSet<>();
        // The head is the entry to evict first: the oldest, and among equal times the one that arrived last.
        private final java.util.PriorityQueue<Entry> heap = new java.util.PriorityQueue<>((a, b) -> {
            int byTime = Long.compare(a.epoch(), b.epoch());
            return byTime != 0 ? byTime : Long.compare(b.seq(), a.seq());
        });

        NewestEvents(int cap) {
            this.cap = cap;
        }

        int size() {
            return heap.size();
        }

        void offerAll(JsonArray source, long cutoff) {
            for (JsonElement el : source) {
                if (el.isJsonObject()) {
                    offer(el.getAsJsonObject(), cutoff);
                }
            }
        }

        private void offer(JsonObject ev, long cutoff) {
            if (!ev.has("time") || !ev.get("time").isJsonPrimitive()) {
                return;
            }
            String timeStr = ev.get("time").getAsString();
            Instant instant = TimeParse.parseTime(timeStr);
            if (instant == null || instant.getEpochSecond() < cutoff) {
                return;
            }
            String type = ev.has("type") && ev.get("type").isJsonPrimitive() ? ev.get("type").getAsString() : "";
            String detail = ev.has("detail") && ev.get("detail").isJsonPrimitive() ? ev.get("detail").getAsString() : "";
            String key = timeStr + "|" + type + "|" + detail;
            if (keys.contains(key)) {
                return;
            }
            Entry entry = new Entry(ev.deepCopy(), instant.getEpochSecond(), seq++, key);
            if (heap.size() >= cap) {
                Entry oldest = heap.peek();
                if (oldest == null || entry.epoch() <= oldest.epoch()) {
                    return;
                }
                keys.remove(heap.poll().key());
            }
            keys.add(key);
            heap.add(entry);
        }

        JsonArray toNewestFirst() {
            List<Entry> list = new java.util.ArrayList<>(heap);
            list.sort((a, b) -> {
                int byTime = Long.compare(b.epoch(), a.epoch());
                return byTime != 0 ? byTime : Long.compare(a.seq(), b.seq());
            });
            JsonArray out = new JsonArray();
            for (Entry e : list) {
                out.add(e.event());
            }
            return out;
        }
    }

    private static void handleActivityScan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ActivityScanCache.Answer answer = ActivityScanCache.scanAnswer(
                    serverContext.serverDirectory().toString(),
                    () -> OpsScanService.scanActivity(serverContext));
            ActivityLedgerScanner.ScanResult scan = answer.scan();
            JsonObject out = new JsonObject();
            out.addProperty("scanned_at", scan.scannedAt().toString());
            out.addProperty("new_count", scan.newCount());
            JsonArray events = new JsonArray();
            scan.events().forEach(events::add);
            out.add("events", events);
            out.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Activity scan failed: {}", e.toString());
            ErrorBody.send(ex, 500, "scan_failed", RulebookText.say("text.common.activity_scan_failed", RulebookText.values()));
        }
    }

    /** Whether the report list comes back with equal times in SQLite order (D30: asked of the engine kind). */
    static boolean sqliteOrder(ServerContext serverContext) {
        return serverContext.storage().engine() == StorageHandle.Engine.SQLITE;
    }
}
