package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.BackupPendingOverlay;
import dev.mcstatus.watchtower.BackupVerifyScheduler;
import dev.mcstatus.watchtower.ConfigHealthScanCache;
import dev.mcstatus.watchtower.CorruptJarScanCache;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.ForensicsIndexCache;
import dev.mcstatus.watchtower.ModMutateHttp;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.ModrinthScanRunner;
import dev.mcstatus.watchtower.ModsDeepJobScheduler;
import dev.mcstatus.watchtower.ModsScanCache;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.ReportRunOptions;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.ModJarPaths;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.collect.ConfigHealthScanner;
import dev.mcstatus.watchtower.core.collect.CorruptedJarScanner;
import dev.mcstatus.watchtower.core.collect.ForensicsFindService;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModDependencyGraph;
import dev.mcstatus.watchtower.core.collect.ModForensicsCollector;
import dev.mcstatus.watchtower.core.collect.ModIconService;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.mods.ModUpdatePlanner;
import dev.mcstatus.watchtower.core.collect.mods.ModUpdateRequirementsChecker;
import dev.mcstatus.watchtower.core.collect.mods.ModUpdateScanPlanner;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.ModConfigService;
import dev.mcstatus.watchtower.core.ops.IssueListBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.ops.OpsModsTreeSource;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class ModRoutes {
    private static final Pattern MOD_ICON_ID = Pattern.compile("[a-z0-9_.\\-]{1,64}");
    private static final ModIconService MOD_ICONS = new ModIconService();

    /** The include_nested flag; missing, null or a wrong type means true. */
    static boolean includeNested(JsonObject body) {
        return dev.mcstatus.watchtower.core.util.Json.bool(body, "include_nested", true);
    }

    /** The ignored flag; missing, null or a wrong type means true. */
    static boolean ignoredFlag(JsonObject body) {
        return dev.mcstatus.watchtower.core.util.Json.bool(body, "ignored", true);
    }

    /** One plain sentence for the find-class answer, so the Desk shows the words of the server and counts nothing. */
    static String findClassMessage(JsonObject result) {
        java.util.Set<String> jarsWithMatch = new java.util.HashSet<>();
        if (result.has("matches") && result.get("matches").isJsonArray()) {
            for (com.google.gson.JsonElement m : result.getAsJsonArray("matches")) {
                if (m.isJsonObject() && m.getAsJsonObject().has("jar")
                        && m.getAsJsonObject().get("jar").isJsonPrimitive()) {
                    jarsWithMatch.add(m.getAsJsonObject().get("jar").getAsString());
                }
            }
        }
        if (jarsWithMatch.size() == 1) {
            return RulebookText.say("text.forensics.class_found_one", RulebookText.values());
        }
        if (jarsWithMatch.size() > 1) {
            return RulebookText.say("text.forensics.class_found", RulebookText.values("count", jarsWithMatch.size()));
        }
        int jars = result.has("jar_count") && result.get("jar_count").isJsonPrimitive()
                && result.get("jar_count").getAsJsonPrimitive().isNumber()
                ? result.get("jar_count").getAsInt() : 0;
        if (jars <= 0) {
            return RulebookText.say("text.forensics.class_no_jars", RulebookText.values());
        }
        if (jars == 1) {
            return RulebookText.say("text.forensics.class_none_one", RulebookText.values());
        }
        return RulebookText.say("text.forensics.class_none", RulebookText.values("jars", jars));
    }

    /** A request body the route cannot use; the route answers 400 with this message, never 500. */
    static final class BadBody extends Exception {
        BadBody(String message) {
            super(message);
        }
    }

    /** A string field: absent or null gives null, a string gives itself, anything else is a bad body. */
    static String stringField(JsonObject body, String key) throws BadBody {
        if (body == null || !body.has(key) || body.get(key).isJsonNull()) {
            return null;
        }
        com.google.gson.JsonElement v = body.get(key);
        if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
            throw new BadBody(key + " must be a string");
        }
        return v.getAsString();
    }

    record FindClassQuery(String className, boolean includeNested) {
    }

    static FindClassQuery parseFindClass(JsonObject body) throws BadBody {
        String className = stringField(body, "class");
        if (className == null || className.isBlank()) {
            throw new BadBody("class required");
        }
        return new FindClassQuery(className, includeNested(body));
    }

    record FindPackageQuery(String pkg, String mode) {
    }

    static FindPackageQuery parseFindPackage(JsonObject body) throws BadBody {
        String pkg = stringField(body, "package");
        if (pkg == null || pkg.isBlank()) {
            throw new BadBody("package required");
        }
        String mode = stringField(body, "mode");
        return new FindPackageQuery(pkg, mode == null ? "prefix" : mode);
    }

    record ClientModIgnoreQuery(String modId, boolean ignored, String note) {
    }

    static ClientModIgnoreQuery parseClientModIgnore(JsonObject body) throws BadBody {
        String modId = stringField(body, "mod_id");
        if (modId == null || modId.isBlank()) {
            throw new BadBody("Missing mod_id");
        }
        return new ClientModIgnoreQuery(modId, ignoredFlag(body), stringField(body, "note"));
    }

    /** The find-class answer sent to the Desk: the lookup result plus cache flag, refreshing flag and the plain sentence. */
    static JsonObject findClassAnswer(JsonObject lookup, boolean fromCache) {
        if (fromCache) {
            lookup.addProperty("from_cache", true);
        }
        lookup.addProperty("refreshing", false);
        lookup.addProperty("message", findClassMessage(lookup));
        return lookup;
    }

    /** The answer while the class index is still being built on its job thread: nothing yet, ask again. */
    static JsonObject indexBuildingAnswer() {
        JsonObject out = new JsonObject();
        out.addProperty("state", ModForensicsCollector.STATE_BUILDING);
        out.addProperty("refreshing", true);
        out.addProperty("message", RulebookText.say("text.common.forensics_index_building", RulebookText.values()));
        out.add("matches", new JsonArray());
        return out;
    }

    private ModRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/modrinth/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModrinthStatus),
                new Route("/api/modrinth/scan", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModrinthScan),
                new Route("/api/modrinth/cache/clear", Set.of("POST"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModrinthCacheClear),
                new Route("/api/mods/scan", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, true, ModRoutes::handleModsScan),
                new Route("/api/mods/disable", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_DISABLE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsDisable),
                new Route("/api/mods/enable", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_DISABLE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsEnable),
                new Route("/api/mods/tree", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsTree),
                new Route("/api/mods/updates/plan", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, false, ModRoutes::handleModsUpdatesPlan),
                new Route("/api/mods/icon", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModIcon),
                // Beta.6: one mod's Modrinth page text from the cache; mod rows no longer carry it.
                new Route("/api/mods/modrinth-text", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModrinthText),
                new Route("/api/mods/forensics/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsForensicsStatus),
                new Route("/api/mods/forensics/find-class", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, false, ModRoutes::handleModsForensicsFindClass),
                new Route("/api/mods/forensics/find-package", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, false, ModRoutes::handleModsForensicsFindPackage),
                new Route("/api/mods/forensics/scan-corrupt", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsForensicsScanCorrupt),
                new Route("/api/mods/forensics/config-health", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsForensicsConfigHealth),
                new Route("/api/mods/configs", Set.of("GET", "PUT"), Access.CAPABILITY, AccountCapabilities.MODS_CONFIG, RequestBodies.CONFIG_SAVE, Upload.NONE,
                        true, true, ModRoutes::handleModsConfigs),
                new Route("/api/mods/configs/undo", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_CONFIG, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsConfigsUndo),
                new Route("/api/mods/mutate/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsMutateStatus),
                new Route("/api/mods/mutate/versions", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsMutateVersions),
                new Route("/api/mods/mutate/swap", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_MUTATE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsMutateSwap),
                new Route("/api/mods/mutate/batch", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_MUTATE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsMutateBatch),
                new Route("/api/mods/mutate/install", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_MUTATE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsMutateInstall),
                new Route("/api/mods/mutate/quarantine", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_DISABLE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsMutateQuarantine),
                new Route("/api/mods/mutate/undo", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.MODS_MUTATE, RequestBodies.JSON, Upload.JSON,
                        true, true, ModRoutes::handleModsMutateUndo),
                new Route("/api/mods/mutate/jobs", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsMutateJobs),
                new Route("/api/mods/mutate/backups", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsMutateBackups),
                new Route("/api/mods/history", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleModsHistory),
                new Route("/api/ops-cache", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleOpsCache),
                new Route("/api/client-mods/ignores", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, ModRoutes::handleClientModIgnores),
                new Route("/api/client-mods/ignore", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, ModRoutes::handleClientModIgnore));
    }

    private static void handleModrinthStatus(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        WatchtowerRuntimeState state = ModRuntime.requireState();
        ReportConfig config = serverContext != null
                ? ModReportConfig.forServer(serverContext, ReportRunOptions.empty())
                : null;
        boolean enabled = config != null && config.modrinthLookup() && !config.disasterRecovery();

        Path statusFile = serverContext != null
                ? WatchtowerPaths.watchtowerRoot(serverContext).resolve(ModrinthScanJob.STATUS_FILENAME)
                : null;
        JsonObject loaded = ModrinthScanJob.loadStatus(statusFile);
        final JsonObject out = (state.getLastModrinthStatus() != null && loaded.entrySet().isEmpty())
                ? state.getLastModrinthStatus().deepCopy()
                : loaded;
        out.addProperty("enabled", enabled);
        out.addProperty("running", state.isModrinthScanRunning());
        out.add("stage_bands", ModrinthScanJob.stageBands());
        if (state.isModrinthScanRunning()) {
            String stage = state.getModrinthStage();
            if (stage != null && !stage.isBlank()) {
                out.addProperty("stage", stage);
            }
            String stageLabel = state.getModrinthStageLabel();
            if (stageLabel != null && !stageLabel.isBlank()) {
                out.addProperty("stage_label", stageLabel);
            }
            String stageDetail = state.getModrinthStageDetail();
            if (stageDetail != null && !stageDetail.isBlank()) {
                out.addProperty("stage_detail", stageDetail);
            }
            JsonObject progress = new JsonObject();
            progress.addProperty("done", state.getModrinthProgressDone());
            progress.addProperty("total", state.getModrinthProgressTotal());
            out.add("progress", progress);
            JsonObject batch = new JsonObject();
            batch.addProperty("index", state.getModrinthBatchIndex());
            batch.addProperty("count", state.getModrinthBatchCount());
            batch.addProperty("size", state.getModrinthBatchSize());
            out.add("batch", batch);
            if (state.getModrinthEtaSeconds() != null) {
                out.addProperty("eta_seconds", state.getModrinthEtaSeconds());
            } else {
                out.add("eta_seconds", com.google.gson.JsonNull.INSTANCE);
            }
            out.add("success", com.google.gson.JsonNull.INSTANCE);
            out.remove("error");
        } else if (out.has("success") && !out.get("success").isJsonNull()) {
            // keep persisted success
        } else {
            out.addProperty("success", state.isLastModrinthScanSuccess());
            String msg = state.getLastModrinthScanMessage();
            if (msg != null && !msg.isBlank() && !state.isLastModrinthScanSuccess()) {
                out.addProperty("error", msg);
            }
        }
        JsonObject lastRun = out.has("last_run") && out.get("last_run").isJsonObject()
                ? out.getAsJsonObject("last_run") : new JsonObject();
        state.getLastModrinthScanStarted().ifPresent(t -> {
            if (!lastRun.has("started_at")) {
                lastRun.addProperty("started_at", t.toString());
            }
        });
        state.getLastModrinthScanFinished().ifPresent(t -> lastRun.addProperty("finished_at", t.toString()));
        if (lastRun.size() > 0) {
            out.add("last_run", lastRun);
        }
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleModrinthScan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext, ReportRunOptions.empty());
        if (!config.modrinthLookup() || config.disasterRecovery()) {
            JsonObject disabled = new JsonObject();
            disabled.addProperty("status", "disabled");
            disabled.addProperty("enabled", false);
            disabled.addProperty("error", "Modrinth lookup is disabled. Enable it in Settings → Monitoring.");
            DashboardHttpServer.sendJson(ex, 400, disabled);
            return;
        }
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginModrinthScan()) {
            JsonObject busy = new JsonObject();
            busy.addProperty("status", "already_running");
            busy.addProperty("running", true);
            DashboardHttpServer.sendJson(ex, 409, busy);
            return;
        }
        state.setModrinthScanStage("prepare", "Preparing Modrinth scan");
        if (!state.handOff(ModrinthScanRunner.JOB, () -> ModrinthScanRunner.continueAfterBegin(
                serverContext,
                state,
                msg -> ModRuntime.logger().info("[Watchtower] {}", msg)
        ), () -> state.finishModrinthScan(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("status", "started");
        ok.addProperty("running", true);
        ok.addProperty("enabled", true);
        ok.addProperty("stage", "prepare");
        ok.addProperty("stage_label", "Preparing Modrinth scan");
        DashboardHttpServer.sendJson(ex, 202, ok);
    }

    /**
     * Beta.5: empties the Modrinth cache and starts the normal scan, so every mod is looked up again now. Refused
     * with 409 while a scan runs, before anything is deleted.
     */
    private static void handleModrinthCacheClear(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext, ReportRunOptions.empty());
        if (!config.modrinthLookup() || config.disasterRecovery()) {
            ErrorBody.send(ex, 400, "disabled", RulebookText.say("text.mods.scan.error_disabled", RulebookText.values()));
            return;
        }
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginModrinthScan()) {
            ErrorBody.send(ex, 409, "scan_running",
                    RulebookText.say("text.mods.scan.error_scan_running", RulebookText.values()));
            return;
        }
        try {
            Files.deleteIfExists(dev.mcstatus.watchtower.core.WatchtowerFiles.modrinthCache(
                    serverContext.serverDirectory()));
        } catch (IOException e) {
            String message = RulebookText.say("text.mods.scan.error_cache_clear", RulebookText.values());
            state.finishModrinthScan(false, message, null);
            ErrorBody.send(ex, 500, "cache_clear_failed", message);
            return;
        }
        state.setModrinthScanStage("prepare", "Preparing Modrinth scan");
        if (!state.handOff(ModrinthScanRunner.JOB, () -> ModrinthScanRunner.continueAfterBegin(
                serverContext,
                state,
                msg -> ModRuntime.logger().info("[Watchtower] {}", msg)
        ), () -> state.finishModrinthScan(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("result", "ok");
        ok.addProperty("scan_started", true);
        DashboardHttpServer.sendJson(ex, 200, ok);
    }

    private static void handleModsScan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ModsScanCache.Answer answer = ModsScanCache.scanAnswer(
                    serverContext.serverDirectory().toString(),
                    () -> {
                        OpsLogTailScanner.ScanResult scan = OpsScanService.scanOpsLog(serverContext);
                        JsonArray runningMods = OpsScanService.scanRunningMods(serverContext);
                        return new ModsScanCache.Snapshot(
                                scan.scannedAt(),
                                scan.modLogErrors(),
                                scan.kubejsFailures(),
                                runningMods);
                    });
            DashboardHttpServer.sendJson(ex, 200, modsScanBody(answer));
        } catch (Exception e) {
            ModRuntime.logger().warn("Mod scan failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "scan failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModsDisable(Request req) throws IOException {
        ModMutateHttp.handleDisable(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsEnable(Request req) throws IOException {
        ModMutateHttp.handleEnable(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsTree(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String modId = req.query().get("mod_id");
        if (modId == null || modId.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "mod_id required");
            return;
        }
        JsonArray mods;
        String source = "ops-cache";
        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            mods = OpsModsTreeSource.resolveModsArray(opsCache);
        } catch (Exception e) {
            ModRuntime.logger().debug("Mods tree ops-cache read failed: {}", e.toString());
            mods = new JsonArray();
        }
        if (mods == null || mods.size() == 0) {
            JsonObject empty = new JsonObject();
            empty.addProperty("error", "scanning_pending");
            empty.addProperty("message",
                    "No mod dependency data yet — Scanning fills mods_light / running_mods while the server runs.");
            DashboardHttpServer.sendJson(ex, 404, empty);
            return;
        }
        try {
            JsonObject match = null;
            for (JsonElement el : mods) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject mod = el.getAsJsonObject();
                if (modId.equals(mod.has("id") && !mod.get("id").isJsonNull()
                        ? mod.get("id").getAsString() : null)) {
                    match = mod;
                    break;
                }
            }
            if (match == null) {
                JsonObject err = new JsonObject();
                err.addProperty("error", "mod_not_found");
                err.addProperty("message", "Mod not found in Scanning data");
                DashboardHttpServer.sendJson(ex, 404, err);
                return;
            }
            ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);
            JsonObject out = new JsonObject();
            out.addProperty("mod_id", modId);
            out.addProperty("source", source);
            if (match.has("side_score") && !match.get("side_score").isJsonNull()) {
                out.addProperty("side_score", match.get("side_score").getAsString());
            }
            out.add("dependents", graph.toTree(modId, ModDependencyGraph.Direction.DEPENDENTS, 6));
            out.add("dependencies", graph.toTree(modId, ModDependencyGraph.Direction.DEPENDENCIES, 6));
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Mods tree failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "tree failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModrinthText(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String mod = req.query().get("mod");
        if (mod == null || !MOD_ICON_ID.matcher(mod).matches()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid mod parameter");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext, ReportRunOptions.empty());
        ModrinthLookupService.CachedText text =
                ModrinthLookupService.cachedText(mod, config,
                        serverContext.serverDirectory().toAbsolutePath().normalize().toString());
        // body and url stay in the answer as null, so the Desk can tell "nothing cached" from an old server.
        byte[] bytes = new com.google.gson.GsonBuilder().serializeNulls().create()
                .toJson(modrinthTextBody(mod, text)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (java.io.OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** The GET /api/mods/modrinth-text answer: {@code mod}, then {@code body} and {@code url}, each null when unknown. */
    static JsonObject modrinthTextBody(String mod, ModrinthLookupService.CachedText text) {
        JsonObject out = new JsonObject();
        out.addProperty("mod", mod);
        out.add("body", text.body() != null ? new com.google.gson.JsonPrimitive(text.body()) : com.google.gson.JsonNull.INSTANCE);
        out.add("url", text.url() != null ? new com.google.gson.JsonPrimitive(text.url()) : com.google.gson.JsonNull.INSTANCE);
        if (text.body() == null && text.why() != null) {
            out.addProperty("why", text.why());
        }
        return out;
    }

    private static void handleModIcon(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String id = req.query().get("id");
        if (id == null || !MOD_ICON_ID.matcher(id).matches()) {
            DashboardHttpServer.send(ex, 404, "text/plain", "No icon");
            return;
        }
        Path modsDir = serverContext.serverDirectory().resolve("mods");
        Optional<ModIconService.Icon> icon = MOD_ICONS.load(modsDir, ModJarMetadataCache.get().entries(), id);
        if (icon.isEmpty()) {
            DashboardHttpServer.send(ex, 404, "text/plain", "No icon");
            return;
        }
        Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Cache-Control", "private, max-age=86400");
        h.set("ETag", icon.get().etag());
        if (icon.get().etag().equals(ex.getRequestHeaders().getFirst("If-None-Match"))) {
            ex.sendResponseHeaders(304, -1);
            ex.close();
            return;
        }
        byte[] bytes = icon.get().bytes();
        h.set("Content-Type", "image/png");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void handleModsForensicsStatus(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject cache = null;
            try {
                cache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            } catch (Exception ignored) {
            }
            JsonObject modsDeep = cache != null && cache.has(OpsCacheSchema.MODS_DEEP)
                    && cache.get(OpsCacheSchema.MODS_DEEP).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.MODS_DEEP) : null;
            JsonObject lastScan = lastScanFromModsDeep(modsDeep);
            String indexState = ModForensicsCollector.STATE_IDLE;
            String builtAt = null;
            int jarCount = 0;
            int entryCount = 0;
            boolean stale = false;
            if (config.modForensicsScan()) {
                Path modsDir = serverContext.serverDirectory().resolve("mods");
                Path cachePath = JarClassIndex.defaultCachePath(
                        serverContext.serverDirectory().toAbsolutePath().toString());
                if (cachePath != null && Files.isRegularFile(cachePath)) {
                    try {
                        JarClassIndex index = JarClassIndex.loadCached(modsDir, cachePath);
                        if (index != null) {
                            indexState = ModForensicsCollector.STATE_READY;
                            builtAt = index.stats().builtAt();
                            jarCount = index.stats().jarCount();
                            entryCount = index.stats().entryCount();
                            stale = false;
                        } else {
                            // Cache present but fingerprint mismatch — report stale without jar walk.
                            indexState = ModForensicsCollector.STATE_READY;
                            JarClassIndex.BuildStats peek = JarClassIndex.peekCacheStats(cachePath);
                            if (peek != null) {
                                builtAt = peek.builtAt();
                                jarCount = peek.jarCount();
                                entryCount = peek.entryCount();
                            }
                            stale = true;
                        }
                    } catch (Exception ignored) {
                        indexState = ModForensicsCollector.STATE_ERROR;
                    }
                }
            } else {
                indexState = ModForensicsCollector.STATE_SKIPPED;
            }
            JsonObject status = ModForensicsCollector.status(
                    config, indexState, builtAt, jarCount, entryCount, stale, lastScan);
            if (modsDeep != null) {
                status.add("mods_deep", modsDeep.deepCopy());
            }
            JsonObject job = ModsDeepJobScheduler.lastStatus();
            if (job != null) {
                status.add("mods_deep_job", job);
            }
            status.addProperty("mods_deep_running", ModsDeepJobScheduler.isRunning());
            if (status.has("config") && status.get("config").isJsonObject()) {
                JsonObject cfg = status.getAsJsonObject("config");
                cfg.addProperty("mods_deep_on_jar_change", config.modsDeepOnJarChange());
                cfg.addProperty("mods_deep_seed_on_boot", config.modsDeepSeedOnBoot());
                cfg.addProperty("mods_deep_max_jars_per_wake", config.modsDeepMaxJarsPerWake());
            }
            DashboardHttpServer.sendJson(ex, 200, status);
        } catch (Exception e) {
            ModRuntime.logger().warn("Forensics status failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "status failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModsForensicsFindClass(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        if (host == null || !host.allowForensicsFind(ex)) {
            DashboardHttpServer.send(ex, 429, "text/plain", "Rate limit: 10 find requests per minute");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.modForensicsScan()) {
                JsonObject skipped = new JsonObject();
                skipped.addProperty("state", ModForensicsCollector.STATE_SKIPPED);
                skipped.addProperty("error", "MOD_FORENSICS_SCAN is disabled");
                skipped.add("matches", new JsonArray());
                DashboardHttpServer.sendJson(ex, 503, skipped);
                return;
            }
            JsonObject json = req.json();
            FindClassQuery query;
            try {
                query = parseFindClass(json);
            } catch (BadBody bad) {
                DashboardHttpServer.send(ex, 400, "text/plain", bad.getMessage());
                return;
            }
            Path serverDir = serverContext.serverDirectory().toAbsolutePath();
            Path modsDir = serverDir.resolve("mods");
            String token = JarClassIndex.fingerprintToken(modsDir);
            Optional<JarClassIndex> ready = ForensicsIndexCache.lookupOrStart(serverDir.toString(), token, () -> {
                JsonArray mods = ModJarMetadataReader.listModsFromDir(serverDir.toString());
                return JarClassIndex.build(
                        modsDir, mods, JarClassIndex.defaultCachePath(serverDir.toString()));
            });
            if (ready.isEmpty()) {
                DashboardHttpServer.sendJson(ex, 200, indexBuildingAnswer());
                return;
            }
            JsonObject result = findClassAnswer(
                    ForensicsFindService.lookupClass(ready.get(), query.className(), query.includeNested()), true);
            DashboardHttpServer.sendJson(ex, 200, result);
        } catch (Exception e) {
            ModRuntime.logger().warn("Forensics find-class failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "find-class failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModsForensicsFindPackage(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        if (host == null || !host.allowForensicsFind(ex)) {
            DashboardHttpServer.send(ex, 429, "text/plain", "Rate limit: 10 find requests per minute");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.modForensicsScan()) {
                JsonObject skipped = new JsonObject();
                skipped.addProperty("state", ModForensicsCollector.STATE_SKIPPED);
                skipped.addProperty("error", "MOD_FORENSICS_SCAN is disabled");
                skipped.add("matches", new JsonArray());
                DashboardHttpServer.sendJson(ex, 503, skipped);
                return;
            }
            JsonObject json = req.json();
            FindPackageQuery query;
            try {
                query = parseFindPackage(json);
            } catch (BadBody bad) {
                DashboardHttpServer.send(ex, 400, "text/plain", bad.getMessage());
                return;
            }
            Path serverDir = serverContext.serverDirectory().toAbsolutePath();
            Path modsDir = serverDir.resolve("mods");
            String token = JarClassIndex.fingerprintToken(modsDir);
            Optional<JarClassIndex> ready = ForensicsIndexCache.lookupOrStart(serverDir.toString(), token, () -> {
                JsonArray mods = ModJarMetadataReader.listModsFromDir(serverDir.toString());
                return JarClassIndex.build(
                        modsDir, mods, JarClassIndex.defaultCachePath(serverDir.toString()));
            });
            if (ready.isEmpty()) {
                DashboardHttpServer.sendJson(ex, 200, indexBuildingAnswer());
                return;
            }
            JsonObject result = ForensicsFindService.lookupPackage(ready.get(), query.pkg(), query.mode());
            result.addProperty("refreshing", false);
            DashboardHttpServer.sendJson(ex, 200, result);
        } catch (Exception e) {
            ModRuntime.logger().warn("Forensics find-package failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "find-package failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    static JsonObject modsScanBody(ModsScanCache.Answer answer) {
        ModsScanCache.Snapshot snap = answer.snapshot();
        int modErrors = snap.modLogErrors().size();
        JsonObject out = new JsonObject();
        out.addProperty("scanned_at", snap.scannedAt().toString());
        out.addProperty("mod_error_count", modErrors);
        out.addProperty("running_mod_count", snap.runningMods().size());
        out.add("mod_log_errors", snap.modLogErrors());
        out.add("running_mods", snap.runningMods());
        JsonArray kube = new JsonArray();
        snap.kubejsFailures().forEach(kube::add);
        out.add("kubejs_failures", kube);
        out.addProperty("refreshing", answer.refreshing());
        return out;
    }

    static JsonObject scanCorruptBody(List<CorruptedJarScanner.Hit> hits, boolean refreshing) {
        JsonObject out = new JsonObject();
        out.addProperty("corrupt_count", hits.size());
        out.add("corrupt", CorruptedJarScanner.toJson(hits));
        out.addProperty("refreshing", refreshing);
        return out;
    }

    private static void handleModsForensicsScanCorrupt(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.modForensicsScan()) {
                JsonObject skipped = new JsonObject();
                skipped.addProperty("state", ModForensicsCollector.STATE_SKIPPED);
                skipped.addProperty("error", "MOD_FORENSICS_SCAN is disabled");
                DashboardHttpServer.sendJson(ex, 503, skipped);
                return;
            }
            if (!config.forensicsCorruptJarWalk()) {
                JsonObject skipped = new JsonObject();
                skipped.addProperty("state", ModForensicsCollector.STATE_SKIPPED);
                skipped.addProperty("error", "FORENSICS_CORRUPT_JAR_WALK is disabled");
                skipped.add("corrupt", new JsonArray());
                DashboardHttpServer.sendJson(ex, 400, skipped);
                return;
            }
            Path modsDir = serverContext.serverDirectory().resolve("mods");
            CorruptJarScanCache.Answer answer = CorruptJarScanCache.scanAnswer(
                    serverContext.serverDirectory().toString(),
                    () -> CorruptedJarScanner.scanModsDir(modsDir));
            List<CorruptedJarScanner.Hit> hits = answer.hits();
            DashboardHttpServer.sendJson(ex, 200, scanCorruptBody(hits, answer.refreshing()));
        } catch (Exception e) {
            ModRuntime.logger().warn("Forensics scan-corrupt failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "scan-corrupt failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModsForensicsConfigHealth(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.modForensicsScan()) {
                JsonObject skipped = new JsonObject();
                skipped.addProperty("state", ModForensicsCollector.STATE_SKIPPED);
                skipped.add("issues", new JsonArray());
                DashboardHttpServer.sendJson(ex, 503, skipped);
                return;
            }
            Path serverDir = serverContext.serverDirectory().toAbsolutePath();
            ConfigHealthScanCache.Answer answer = ConfigHealthScanCache.get(
                    serverDir.toString(),
                    () -> new ConfigHealthScanCache.Scan(
                            ConfigHealthScanner.scan(serverDir),
                            Instant.now()));
            JsonObject out = new JsonObject();
            out.addProperty("scanned_at", answer.scannedAt().toString());
            out.add("issues", ConfigHealthScanner.toJson(answer.issues()));
            out.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Forensics config-health failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "config-health failed");
            DashboardHttpServer.sendJson(ex, 500, err);
        }
    }

    private static void handleModsConfigs(Request req) throws IOException {
        ModMutateHttp.handleConfigs(req.exchange(), req.body(), req.server());
    }

    private static void handleModsConfigsUndo(Request req) throws IOException {
        ModMutateHttp.handleConfigsUndo(req.exchange(), req.body(), req.server());
    }

    private static void handleModsMutateStatus(Request req) throws IOException {
        ModMutateHttp.handleStatus(req.exchange(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsMutateVersions(Request req) throws IOException {
        ModMutateHttp.handleVersions(req.exchange(), req.server());
    }

    private static void handleModsMutateSwap(Request req) throws IOException {
        ModMutateHttp.handleSwap(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsMutateBatch(Request req) throws IOException {
        ModMutateHttp.handleBatch(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsMutateInstall(Request req) throws IOException {
        ModMutateHttp.handleInstall(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    private static void handleModsMutateQuarantine(Request req) throws IOException {
        ModMutateHttp.handleQuarantine(req.exchange(), req.body(), req.server(), ModRuntime.requireState());
    }

    /**
     * The undo row holds mods.mutate. Putting a quarantined jar back is the same act as quarantining it, so
     * it also needs mods.disable; undoing a swap or an install does not.
     */
    private static void handleModsMutateUndo(Request req) throws IOException {
        ModMutateBackupStore.BackupRecord target = ModMutateHttp.resolveUndoBackup(req.body(), req.server());
        boolean quarantine = target != null && ModMutateJob.KIND_QUARANTINE.equals(target.kind);
        if (quarantine && !hasCapability(req, AccountCapabilities.MODS_DISABLE)) {
            ErrorBody.send(req.exchange(), 403, "capability_required",
                    RulebookText.say("text.common.refusal_capability_required",
                            RulebookText.values("capability", AccountCapabilities.MODS_DISABLE)),
                    AccountCapabilities.MODS_DISABLE);
            return;
        }
        ModMutateHttp.handleUndo(req.exchange(), req.body(), req.server(), ModRuntime.requireState(),
                target == null ? null : target.backup_id);
    }

    private static boolean hasCapability(Request req, String capability) {
        DashboardAuthStore store = DashboardAuthServices.store();
        DashboardAuthRecord account = store == null || req.session() == null ? null
                : store.findById(req.session().accountId());
        return AccountCapabilities.has(account, capability);
    }

    private static void handleModsMutateJobs(Request req) throws IOException {
        ModMutateHttp.handleJobGet(req.exchange(), ModRuntime.requireState());
    }

    private static void handleModsMutateBackups(Request req) throws IOException {
        ModMutateHttp.handleBackups(req.exchange(), req.server());
    }

    private static void handleModsHistory(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path statePath = WatchtowerPaths.statePath(serverContext);
        JsonObject state = StorageHandles.stateStore(statePath).read();
        int retentionDays = ModHistoryStore.DEFAULT_RETENTION_DAYS;
        int maxEntries = ModHistoryStore.DEFAULT_MAX_ENTRIES;
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh();
            retentionDays = ModHistoryStore.parseConfInt(
                    conf.raw(ConfKeys.MOD_HISTORY_DAYS.name()), ModHistoryStore.DEFAULT_RETENTION_DAYS, 0);
            maxEntries = ModHistoryStore.parseConfInt(
                    conf.raw(ConfKeys.MOD_HISTORY_MAX_ENTRIES.name()), ModHistoryStore.DEFAULT_MAX_ENTRIES, 1);
        } catch (RuntimeException ignored) {
        }
        ModMutateBackupStore backupStore = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverContext));
        Path modsDir = serverContext.serverDirectory().resolve("mods");
        JsonObject out = modsHistoryBody(
                state, backupStore, modsDir, req.query(), retentionDays, maxEntries, Instant.now());
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    static JsonObject modsHistoryBody(
            JsonObject state,
            ModMutateBackupStore backupStore,
            Path modsDir,
            Map<String, String> query,
            int retentionDays,
            int maxEntries,
            Instant now) {
        Map<String, ModMutateBackupStore.BackupRecord> backupsById = new HashMap<>();
        if (backupStore != null) {
            for (ModMutateBackupStore.BackupRecord rec : backupStore.listBackups(null)) {
                if (rec != null && rec.backup_id != null && !rec.backup_id.isBlank()) {
                    backupsById.put(rec.backup_id, rec);
                }
            }
        }
        String sourceFilter = query != null ? query.get("source") : null;
        String modIdFilter = query != null ? query.get("mod_id") : null;
        int limit = parsePositiveInt(query != null ? query.get("limit") : null);

        JsonArray rawEntries = ModHistoryStore.readEntries(state);
        JsonArray filtered = new JsonArray();
        for (JsonElement el : rawEntries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject entry = el.getAsJsonObject().deepCopy();
            if (!matchesHistoryFilter(entry, sourceFilter, modIdFilter)) {
                continue;
            }
            overlayUndoStatus(entry, backupsById, modsDir);
            filtered.add(entry);
        }

        int total = filtered.size();
        JsonArray page = new JsonArray();
        int cap = limit > 0 ? Math.min(limit, total) : total;
        for (int i = 0; i < cap; i++) {
            page.add(filtered.get(i));
        }

        JsonObject out = new JsonObject();
        out.add("entries", page);
        out.addProperty("total", total);
        out.addProperty("retention_days", retentionDays);
        out.addProperty("max_entries", maxEntries);
        out.addProperty("scanned_at", (now != null ? now : Instant.now()).toString());
        return out;
    }

    private static boolean matchesHistoryFilter(JsonObject entry, String sourceFilter, String modIdFilter) {
        if (sourceFilter != null && !sourceFilter.isBlank()) {
            String src = Json.str(entry, "source", "");
            if (!sourceFilter.trim().equalsIgnoreCase(src)) {
                return false;
            }
        }
        if (modIdFilter != null && !modIdFilter.isBlank()) {
            String wanted = modIdFilter.trim();
            boolean anyMod = false;
            if (entry.has("items") && entry.get("items").isJsonArray()) {
                for (JsonElement el : entry.getAsJsonArray("items")) {
                    if (el.isJsonObject() && wanted.equalsIgnoreCase(Json.str(el.getAsJsonObject(), "mod_id", ""))) {
                        anyMod = true;
                        break;
                    }
                }
            }
            if (!anyMod) {
                return false;
            }
        }
        return true;
    }

    private static void overlayUndoStatus(
            JsonObject entry,
            Map<String, ModMutateBackupStore.BackupRecord> backupsById,
            Path modsDir) {
        boolean entryUndoable = false;
        String entryBackupKind = null;
        if (entry.has("items") && entry.get("items").isJsonArray()) {
            for (JsonElement el : entry.getAsJsonArray("items")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject item = el.getAsJsonObject();
                String backupId = Json.str(item, "backup_id", null);
                String kind = Json.str(item, "kind", "");
                String jar = Json.str(item, "jar", null);
                boolean itemUndoable = false;
                String itemBackupKind = null;
                if (backupId != null && backupsById.containsKey(backupId)) {
                    ModMutateBackupStore.BackupRecord rec = backupsById.get(backupId);
                    itemUndoable = true;
                    itemBackupKind = rec.kind != null && !rec.kind.isBlank() ? rec.kind : null;
                } else if ("disabled".equals(kind) && isToggleReversible(modsDir, jar, true)) {
                    itemUndoable = true;
                    itemBackupKind = "disable";
                } else if ("enabled".equals(kind) && isToggleReversible(modsDir, jar, false)) {
                    itemUndoable = true;
                    itemBackupKind = "enable";
                }
                item.addProperty("undoable", itemUndoable);
                if (itemBackupKind != null) {
                    item.addProperty("backup_kind", itemBackupKind);
                } else {
                    item.remove("backup_kind");
                }
                if (itemUndoable) {
                    entryUndoable = true;
                    if (entryBackupKind == null && itemBackupKind != null) {
                        entryBackupKind = itemBackupKind;
                    }
                }
            }
        }
        entry.addProperty("undoable", entryUndoable);
        if (entryBackupKind != null) {
            entry.addProperty("backup_kind", entryBackupKind);
        } else {
            entry.remove("backup_kind");
        }
    }

    private static boolean isToggleReversible(Path modsDir, String jar, boolean currentlyDisabled) {
        if (modsDir == null || jar == null || jar.isBlank()) {
            return false;
        }
        Path current = ModJarPaths.resolveTopLevelJar(modsDir, jar);
        if (current == null || !Files.isRegularFile(current)) {
            return false;
        }
        String oppositeName = currentlyDisabled
                ? ModJarDisable.enabledNameFor(jar)
                : ModJarDisable.disabledNameFor(jar);
        Path opposite = ModJarPaths.resolveTopLevelJar(modsDir, oppositeName);
        return opposite != null && !Files.exists(opposite);
    }

    private static int parsePositiveInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return v > 0 ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static JsonObject lastScanFromModsDeep(JsonObject modsDeep) {
        if (modsDeep == null) {
            return null;
        }
        JsonObject lastScan = new JsonObject();
        String at = null;
        if (modsDeep.has("class_index") && modsDeep.get("class_index").isJsonObject()) {
            at = Json.str(modsDeep.getAsJsonObject("class_index"), "built_at", null);
        }
        if (at == null || at.isBlank()) {
            at = Json.str(modsDeep, "updated_at", null);
        }
        if (at != null && !at.isBlank()) {
            lastScan.addProperty("at", at);
        }
        int corrupt = modsDeep.has("corrupt_jars") && modsDeep.get("corrupt_jars").isJsonArray()
                ? modsDeep.getAsJsonArray("corrupt_jars").size() : 0;
        lastScan.addProperty("corrupt_jars", corrupt);
        int configIssues = modsDeep.has("config_health") && modsDeep.get("config_health").isJsonArray()
                ? modsDeep.getAsJsonArray("config_health").size() : 0;
        lastScan.addProperty("config_issues", configIssues);
        lastScan.addProperty("stderr_merged", Json.bool(modsDeep, "stderr_merged", false));
        return lastScan;
    }

    /** True when no report has finished. Also true before the runtime state exists, so an early request still answers. */
    static boolean staleReportNow() {
        var state = ModRuntime.state();
        return state == null || state.getLastReportFinished().isEmpty();
    }

    private static void handleOpsCache(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject doc = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
        // A backup being checked reads pending: overlaid from memory on the answer, never stored.
        StatusLimits limits = StatusLimits.of(RulebookRuntime.limits());
        Instant now = Instant.now();
        boolean staleReport = staleReportNow();
        JsonObject body = BackupPendingOverlay.onDocument(
                opsCacheBody(doc, limits, now, staleReport, issueRulesNow(), ramAdviceNow(serverContext, doc)),
                BackupVerifyScheduler.get().pendingDetail());
        addBackupGrowth(body, WatchtowerPaths.statePath(serverContext));
        DashboardHttpServer.sendJson(ex, 200, body);
    }

    /** B22: {@code backups_live.growth_gb_per_day} from the stored daily rows. Nothing is written; a failure leaves it out. */
    static void addBackupGrowth(JsonObject body, Path statePath) {
        try {
            JsonObject state = StateManager.loadStateObject(statePath);
            if (state != null && state.has(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION)
                    && state.get(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION).isJsonObject()) {
                dev.mcstatus.watchtower.core.collect.DailyFactsStore.applyBackupGrowth(body,
                        state.getAsJsonObject(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION));
            }
        } catch (Exception ignored) {
            // Growth is a nice-to-have; the rest of the answer is unchanged.
        }
    }

    /** The issue rules of the running rulebook; the built-in book before startup installs one. */
    private static List<Rule> issueRulesNow() {
        var book = dev.mcstatus.watchtower.core.rulebook.RulebookHolder.installed() != null
                ? RulebookRuntime.service().current()
                : dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        return book.rules().stream().filter(r -> "issues".equals(r.showsOn())).toList();
    }

    /**
     * The /api/ops-cache answer: the document with its stored status block. An old cache has no block, so the answer
     * carries one worked out now; the stored document is not changed and nothing is written back (R46).
     */
    static JsonObject opsCacheAnswer(JsonObject doc, StatusLimits limits, Instant now, Set<String> pendingBackups) {
        return BackupPendingOverlay.onDocument(opsCacheBody(doc, limits, now), pendingBackups);
    }

    /** The ops-cache document with its status block and the one issue list (issues_list) the Desk reads. */
    static JsonObject opsCacheBody(JsonObject doc, StatusLimits limits, Instant now, boolean staleReport,
                                   List<Rule> issueRules) {
        return opsCacheBody(doc, limits, now, staleReport, issueRules, null);
    }

    /** As above, with the RAM advice, so a heap-out-of-memory row can offer a copyable -Xmx flag. */
    static JsonObject opsCacheBody(JsonObject doc, StatusLimits limits, Instant now, boolean staleReport,
                                   List<Rule> issueRules, JsonObject ramSizing) {
        JsonObject out = opsCacheBody(doc, limits, now);
        JsonObject peek = IssueRoutes.issuesPeekBody(doc, staleReport, limits, now);
        out.add("issues_list", IssueListBuilder.build(doc, peek, issueRules, ramSizing));
        return out;
    }

    private static final long RAM_ADVICE_TTL_MS = 60_000L;
    private static volatile JsonObject cachedRamAdvice;
    private static volatile long cachedRamAdviceAt;

    /**
     * The RAM advice for the Issues list. Worked out only when the ledger holds a heap-out-of-memory row, from the
     * last week of rollups, and kept for a minute so a busy page does not repeat the work. Null when unknown.
     */
    static JsonObject ramAdviceNow(ServerContext serverContext, JsonObject doc) {
        if (!IssueListBuilder.hasHeapRow(doc)) {
            return null;
        }
        long nowMs = System.currentTimeMillis();
        JsonObject hit = cachedRamAdvice;
        if (hit != null && nowMs - cachedRamAdviceAt < RAM_ADVICE_TTL_MS) {
            return hit;
        }
        try {
            double xmx = Double.NaN;
            double hostMem = Double.NaN;
            String ramSource = null;
            JsonObject live = dev.mcstatus.watchtower.LiveMetricsService.get().getLiveResponse();
            JsonObject latest = live != null && live.has("latest") && live.get("latest").isJsonObject()
                    ? live.getAsJsonObject("latest") : null;
            if (latest != null) {
                JsonObject jh = latest.has("jvm_health_live") && latest.get("jvm_health_live").isJsonObject()
                        ? latest.getAsJsonObject("jvm_health_live") : null;
                if (jh != null && jh.has("xmx_gb") && jh.get("xmx_gb").isJsonPrimitive()) {
                    xmx = jh.get("xmx_gb").getAsDouble();
                } else if (latest.has("java_xmx_gb") && latest.get("java_xmx_gb").isJsonPrimitive()) {
                    xmx = latest.get("java_xmx_gb").getAsDouble();
                }
                if (latest.has("mem_total_gb") && latest.get("mem_total_gb").isJsonPrimitive()) {
                    hostMem = latest.get("mem_total_gb").getAsDouble();
                }
                if (latest.has("ram_source") && latest.get("ram_source").isJsonPrimitive()) {
                    ramSource = latest.get("ram_source").getAsString();
                }
            }
            var config = ModReportConfig.forServer(serverContext);
            int hours = Math.min(168, config.l1RetentionDays() * 24);
            List<JsonObject> rows = dev.mcstatus.watchtower.LiveMetricsService.get().metrics().rollupsForHours(hours);
            JsonObject advice = ramAdviceFrom(rows, xmx, hostMem, ramSource);
            cachedRamAdvice = advice;
            cachedRamAdviceAt = nowMs;
            return advice;
        } catch (Exception e) {
            return null;
        }
    }

    /** The RAM advice for these rollup rows. Unknown memory is NaN. */
    static JsonObject ramAdviceFrom(List<JsonObject> rows, double xmxGb, double hostMemGb, String ramSource) {
        var limits = RulebookRuntime.limits();
        double msptWarn = limits.value("limit.band.mspt.danger");
        if (Double.isNaN(msptWarn)) {
            msptWarn = 50.0;
        }
        return dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder.ramSizingFor(
                rows, "7d", msptWarn, xmxGb, Double.isNaN(xmxGb) ? "unknown" : "live", hostMemGb, ramSource, limits);
    }

    static JsonObject opsCacheBody(JsonObject doc, StatusLimits limits, Instant now) {
        JsonObject out = doc.deepCopy();
        dev.mcstatus.watchtower.core.collect.ToldErrors.strip(out);
        if (out.has(OpsCacheSchema.MODRINTH_SCAN) && out.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            // beta.6: the page text comes from GET /api/mods/modrinth-text, one mod at a time.
            ModrinthLookupService.dropPageText(out.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN));
        }
        if (!out.has(OpsCacheSchema.STATUS)) {
            out.add(OpsCacheSchema.STATUS, StatusStamp.readOrCompute(doc, null, limits, now));
        }
        return out;
    }

    private static void handleClientModIgnores(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ignores = StateManager.getIgnoredClientMods(WatchtowerPaths.statePath(serverContext));
        JsonObject out = new JsonObject();
        out.add("ignored_client_mods", ignores);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleClientModIgnore(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        ClientModIgnoreQuery query;
        try {
            query = parseClientModIgnore(json);
        } catch (BadBody bad) {
            DashboardHttpServer.send(ex, 400, "text/plain", bad.getMessage());
            return;
        }
        String modId = query.modId();
        boolean ignored = query.ignored();
        Path statePath = WatchtowerPaths.statePath(serverContext);
        if (ignored) {
            StateManager.ignoreClientMod(statePath, modId, Instant.now(), DashboardAuthHttp.actorOf(ex), query.note());
        } else {
            StateManager.unignoreClientMod(statePath, modId);
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("ignored_client_mods", StateManager.getIgnoredClientMods(statePath));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleModsUpdatesPlan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null || serverContext.serverDirectory() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject body = req.json();
        List<String> selected = new ArrayList<>();
        if (body != null && body.has("selected") && body.get("selected").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("selected")) {
                if (el.isJsonPrimitive()) {
                    String s = el.getAsString();
                    if (s != null && !s.isBlank()) {
                        selected.add(s.trim());
                    }
                } else if (el.isJsonObject()) {
                    String s = Json.str(el.getAsJsonObject(), "mod_id", null);
                    if (s != null && !s.isBlank()) {
                        selected.add(s.trim());
                    }
                }
            }
        }
        Path serverDir = serverContext.serverDirectory();
        JsonObject opsCache;
        try {
            opsCache = StorageHandles.opsStoreForServer(serverDir).readDocument();
        } catch (Exception ignored) {
            opsCache = new JsonObject();
        }
        String mc = serverContext.minecraftVersion();
        String neo = serverContext.loaderVersion();
        ModUpdateRequirementsChecker.RuntimeVersions runtime =
                ModUpdateRequirementsChecker.RuntimeVersions.of(mc, neo);
        ModUpdatePlanner.SelectionPlan plan =
                ModUpdateScanPlanner.replanFromCache(serverDir, selected, opsCache, runtime);
        Map<String, String> fpByMod = new LinkedHashMap<>();
        for (ModUpdatePlanner.PlannedStep st : plan.steps()) {
            if (st.modId() != null && !st.modId().isBlank()) {
                fpByMod.put(
                        st.modId().trim().toLowerCase(Locale.ROOT),
                        ModMutateHttp.expectedFingerprintFor(serverDir, st.modId(), st.versionId()));
            }
        }
        DashboardHttpServer.sendJson(ex, 200, plan.withFingerprints(fpByMod).toJson());
    }
}
