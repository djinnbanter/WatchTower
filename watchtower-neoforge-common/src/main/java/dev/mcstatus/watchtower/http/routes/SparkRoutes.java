package dev.mcstatus.watchtower.http.routes;

import com.google.gson.Gson;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.SparkAutoCaptureTrigger;
import dev.mcstatus.watchtower.SparkProfileScanCache;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.collect.SparkBytebinImport;
import dev.mcstatus.watchtower.core.collect.SparkCallTrees;
import dev.mcstatus.watchtower.core.collect.SparkCollector;
import dev.mcstatus.watchtower.core.collect.SparkHeapCollector;
import dev.mcstatus.watchtower.core.collect.SparkProfileBuilder;
import dev.mcstatus.watchtower.core.collect.SparkProfileEntry;
import dev.mcstatus.watchtower.core.collect.SparkProfileFacts;
import dev.mcstatus.watchtower.core.collect.SparkProfileScan;
import dev.mcstatus.watchtower.core.collect.SparkProfileUpload;
import dev.mcstatus.watchtower.core.collect.SparkSkippedProfile;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

public final class SparkRoutes {
    private static final Gson GSON = new GsonBuilder().create();

    private SparkRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/spark/profiles", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, SparkRoutes::handleSparkProfiles),
                new Route("/api/spark/profile", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, SparkRoutes::handleSparkProfile),
                new Route("/api/spark/import", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, SparkRoutes::handleSparkImport),
                new Route("/api/spark/upload", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.SPARK_UPLOAD, Upload.OCTET_STREAM,
                        false, true, true, false, SparkRoutes::handleSparkUpload),
                new Route("/api/spark/tree", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, SparkRoutes::handleSparkTree),
                new Route("/api/spark/compare", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, SparkRoutes::handleSparkCompare));
    }

    private static void handleSparkProfiles(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            Path root = Path.of(config.serverDir()).toAbsolutePath().normalize();
            JsonObject out = new JsonObject();
            out.addProperty("spark_enabled", config.sparkEnabled());
            out.addProperty("enabled", config.sparkEnabled());
            JsonArray searchDirs = new JsonArray();
            for (SparkCollector.SearchDir dir : SparkCollector.searchDirs(root, config)) {
                searchDirs.add(root.relativize(dir.path().toAbsolutePath().normalize()).toString().replace('\\', '/') + "/");
            }
            out.add("search_dirs", searchDirs);
            SparkProfileScanCache.Answer listed = SparkProfileScanCache.get(
                    config.serverDir(),
                    () -> SparkCollector.scanProfiles(config.serverDir(), config));
            SparkProfileScan scan = listed.scan();
            JsonArray profiles = new JsonArray();
            SparkProfileEntry newestAuto = null;
            for (SparkProfileEntry entry : scan.profiles()) {
                JsonObject row = entry.toJson();
                boolean autoCaptured = entry.sourceFile().toLowerCase(Locale.ROOT).startsWith("auto-");
                row.addProperty("auto_captured", autoCaptured);
                if (autoCaptured && newestAuto == null) {
                    newestAuto = entry;
                }
                profiles.add(row);
            }
            out.add("profiles", profiles);
            JsonArray skipped = new JsonArray();
            for (SparkSkippedProfile skip : scan.skipped()) {
                skipped.add(skip.toJson());
            }
            out.add("skipped", skipped);
            out.addProperty("refreshing", listed.refreshing());
            JsonArray heapArtifacts = new JsonArray();
            SparkHeapCollector.collect(config.serverDir(), config).ifPresent(heap -> {
                JsonObject row = new JsonObject();
                row.addProperty("source_path",
                        SparkCollector.relativeSourcePath(config.serverDir(), heap.sourcePath()));
                row.addProperty("source_file", heap.sourceFile());
                row.addProperty("source_kind", heap.sourceKind());
                row.addProperty("captured_at", SparkProfileFacts.formatCapturedAt(heap.capturedAt()));
                try {
                    row.addProperty("size_bytes", Files.size(heap.sourcePath()));
                } catch (IOException ignored) {
                    // Size is optional list metadata.
                }
                row.addProperty("pairing", "separate_artifact");
                heapArtifacts.add(row);
            });
            out.add("heap_artifacts", heapArtifacts);
            out.addProperty("report_profile_path", (String) null);
            JsonObject autoCapture = new JsonObject();
            autoCapture.addProperty("enabled", config.sparkAutoCaptureOnLag());
            autoCapture.addProperty("in_flight", SparkAutoCaptureTrigger.get().isInFlight());
            if (newestAuto != null) {
                out.addProperty("auto_profile_path", newestAuto.sourcePath());
                autoCapture.addProperty("reason", "tick_lag");
                autoCapture.addProperty("captured_at",
                        SparkProfileFacts.formatCapturedAt(newestAuto.capturedAt()));
                autoCapture.addProperty("source_path", newestAuto.sourcePath());
            }
            out.add("auto_capture", autoCapture);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark profile list failed: {}", e.toString());
            ErrorBody.send(ex, 500, "list_failed", RulebookText.say("text.common.spark_list_failed", RulebookText.values()));
        }
    }

    private static void handleSparkProfile(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        String sourcePath = req.query().get("path");
        if (sourcePath == null || sourcePath.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing path parameter");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.sparkEnabled()) {
                JsonObject err = new JsonObject();
                err.addProperty("error", "spark_disabled");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            JsonObject profile = loadSparkProfile(host, config, sourcePath);
            if (profile == null) {
                JsonObject err = new JsonObject();
                err.addProperty("error", "profile_not_found");
                DashboardHttpServer.sendJson(ex, 404, err);
                return;
            }
            JsonObject out = new JsonObject();
            out.add(SparkProfileFacts.KEY, profile);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark profile parse failed: {}", e.toString());
            ErrorBody.send(ex, 500, "parse_failed", RulebookText.say("text.common.spark_parse_failed", RulebookText.values()));
        }
    }

    private static void handleSparkImport(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        JsonObject body = req.json();
        String url = body.has("url") && !body.get("url").isJsonNull()
                ? body.get("url").getAsString() : null;
        if (url == null || url.isBlank()) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "invalid_spark_url");
            err.addProperty("message", "Missing url");
            DashboardHttpServer.sendJson(ex, 400, err);
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            SparkBytebinImport.Result result = SparkBytebinImport.importFromUrl(config.serverDir(), config, url);
            if (result instanceof SparkBytebinImport.Result.Err err) {
                int status = switch (err.code()) {
                    case "spark_disabled", "invalid_spark_url", "invalid_server" -> 400;
                    case "turned_off" -> 403;
                    case "not_found" -> 404;
                    case "parse_failed" -> 422;
                    default -> 502;
                };
                JsonObject out = new JsonObject();
                out.addProperty("error", err.code());
                out.addProperty("message", err.message());
                DashboardHttpServer.sendJson(ex, status, out);
                return;
            }
            SparkBytebinImport.Result.Ok ok = (SparkBytebinImport.Result.Ok) result;
            if (host != null) {
                host.clearSparkProfileCache();
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("source_path", ok.sourcePath());
            out.add("entry", ok.entry().toJson());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark import failed: {}", e.toString());
            ErrorBody.send(ex, 500, "import_failed", RulebookText.say("text.common.spark_import_failed", RulebookText.values()));
        }
    }

    private static void handleSparkUpload(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        byte[] bytes = req.body();
        String requestedName = req.query().get("name");
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            SparkProfileUpload.Result result =
                    SparkProfileUpload.save(config.serverDir(), config, requestedName, bytes);
            if (result instanceof SparkProfileUpload.Result.Err err) {
                int status = switch (err.code()) {
                    case "spark_disabled", "invalid_server", "empty_upload" -> 400;
                    case "too_large" -> 413;
                    case "parse_failed" -> 422;
                    default -> 500;
                };
                sendSparkError(ex, status, err.code(), err.message());
                return;
            }
            SparkProfileUpload.Result.Ok ok = (SparkProfileUpload.Result.Ok) result;
            SparkProfileScanCache.invalidate(config.serverDir());
            if (host != null) {
                host.clearSparkProfileCache();
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("source_path", ok.sourcePath());
            out.add("entry", ok.entry().toJson());
            DashboardHttpServer.sendJson(ex, 201, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark upload failed: {}", e.toString());
            sendSparkError(ex, 500, "upload_failed", RulebookText.say("text.common.spark_upload_failed", RulebookText.values()));
        }
    }

    static JsonObject loadSparkProfile(DashboardHttpServer host, ReportConfig config, String sourcePath)
            throws IOException {
        var result = SparkCollector.readProfile(config.serverDir(), config, sourcePath);
        if (result.isEmpty()) {
            return null;
        }
        var collected = result.get();
        Path file = collected.sourcePath().toAbsolutePath().normalize();
        String key = file + "|" + Files.getLastModifiedTime(file).toMillis() + "|" + Files.size(file);
        if (host != null) {
            JsonObject cached = host.cachedSparkProfile(collected.relativeSourcePath(), key);
            if (cached != null) {
                return cached;
            }
        }
        JsonObject profile = SparkProfileBuilder.build(collected, config.serverDir(), config,
                RulebookRuntime.limits());
        if (profile == null) {
            return null;
        }
        JsonObject fullCallTree = null;
        if (profile.has("call_tree") && profile.get("call_tree").isJsonObject()) {
            fullCallTree = profile.getAsJsonObject("call_tree");
            profile.add("call_tree", SparkCallTrees.slim(fullCallTree, SparkCallTrees.PROFILE_PREVIEW_NODES));
        }
        if (host != null) {
            host.rememberSparkProfile(collected.relativeSourcePath(), key, profile, fullCallTree);
        }
        return profile;
    }

    private static void handleSparkTree(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        Map<String, String> query = req.query();
        String sourcePath = query.get("path");
        if (sourcePath == null || sourcePath.isBlank()) {
            sendSparkError(ex, 400, "missing_path", "Missing path parameter");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject profile = loadSparkProfile(host, config, sourcePath);
            if (profile == null) {
                sendSparkError(ex, 404, "profile_not_found", "Spark profile was not found");
                return;
            }
            int maxNodes = Math.max(25, Math.min(250_000,
                    parseInt(query.get("max_nodes"), 250_000)));
            JsonObject out = new JsonObject();
            out.addProperty("analysis_version", intValue(profile, "analysis_version", 1));
            out.addProperty("source_path", sourcePath);
            out.addProperty("thread", query.get("thread"));
            out.addProperty("window", query.get("window"));
            out.addProperty("source", query.get("source"));
            out.addProperty("search", query.get("search"));
            out.addProperty("min_share", doubleValue(query.get("min_share"), 0));
            out.addProperty("max_nodes", maxNodes);
            JsonElement tree = fullSparkTree(host, sourcePath, profile);
            if (tree != null && tree.isJsonObject()) {
                JsonObject bounded = boundedSparkTree(tree.getAsJsonObject(), query, maxNodes);
                out.add("tree", bounded);
                out.addProperty("truncated", booleanValue(bounded, "truncated", false));
                out.addProperty("returned_nodes", intValue(bounded, "nodes_emitted", 0));
            } else {
                JsonArray nodes = boundedMethodNodes(profile, query, maxNodes);
                out.add("nodes", nodes);
                out.addProperty("truncated",
                        profile.has("top_methods") && profile.getAsJsonArray("top_methods").size() > nodes.size());
                out.addProperty("returned_nodes", nodes.size());
                JsonArray caveats = new JsonArray();
                caveats.add("This profile predates the v2 call-tree contract; only flat hot methods are available.");
                out.add("caveats", caveats);
            }
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark tree failed: {}", e.toString());
            sendSparkError(ex, 500, "tree_failed", RulebookText.say("text.common.spark_tree_failed", RulebookText.values()));
        }
    }

    private static void handleSparkCompare(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        Map<String, String> query = req.query();
        String baselinePath = query.get("baseline");
        String targetPath = query.get("target");
        if (baselinePath == null || targetPath == null) {
            sendSparkError(ex, 400, "missing_profile", "baseline and target are required");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject baseline = loadSparkProfile(host, config, baselinePath);
            JsonObject target = loadSparkProfile(host, config, targetPath);
            if (baseline == null || target == null) {
                sendSparkError(ex, 404, "profile_not_found", "One or both Spark profiles were not found");
                return;
            }
            DashboardHttpServer.sendJson(ex, 200, buildSparkComparison(baselinePath, baseline, targetPath, target));
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark compare failed: {}", e.toString());
            sendSparkError(ex, 500, "compare_failed", RulebookText.say("text.common.spark_compare_failed", RulebookText.values()));
        }
    }

    private static JsonObject buildSparkComparison(
            String baselinePath, JsonObject baseline, String targetPath, JsonObject target) {
        String baselineMode = sparkMode(baseline);
        String targetMode = sparkMode(target);
        String baselineThread = sparkThreadScope(baseline);
        String targetThread = sparkThreadScope(target);
        JsonArray warnings = new JsonArray();
        boolean compatible = baselineMode.equalsIgnoreCase(targetMode);
        if (!compatible) {
            warnings.add("Sampler modes differ; execution and allocation profiles cannot be compared.");
        }
        if (!baselineThread.equalsIgnoreCase(targetThread)) {
            compatible = false;
            warnings.add("Thread scopes differ; choose profiles captured from comparable threads.");
        }
        String baselineEngine = stringValue(baseline, "engine", "unknown");
        String targetEngine = stringValue(target, "engine", "unknown");
        if (!baselineEngine.equalsIgnoreCase(targetEngine)) {
            warnings.add("Profiler engines differ; sampling behavior may change source shares.");
        }
        double baselineDuration = numberValue(objectValue(baseline, "window"), "duration_sec");
        double targetDuration = numberValue(objectValue(target, "window"), "duration_sec");
        if (baselineDuration > 0 && targetDuration > 0
                && Math.max(baselineDuration, targetDuration) / Math.min(baselineDuration, targetDuration) >= 2) {
            warnings.add("Capture durations differ by at least 2×.");
        }
        JsonObject baselineSettings = objectValue(objectValue(baseline, "capture"), "profiler_settings");
        JsonObject targetSettings = objectValue(objectValue(target, "capture"), "profiler_settings");
        double baselineThreshold = numberValue(baselineSettings, "tick_length_threshold");
        double targetThreshold = numberValue(targetSettings, "tick_length_threshold");
        if (Double.compare(baselineThreshold, targetThreshold) != 0) {
            warnings.add("Tick filters differ; the profiles represent different tick populations.");
        }

        JsonObject out = new JsonObject();
        out.addProperty("compatible", compatible);
        out.addProperty("normalization", "share_and_capture_context");
        out.add("warnings", warnings);
        out.add("baseline", sparkCompareSnapshot(baselinePath, baseline));
        out.add("target", sparkCompareSnapshot(targetPath, target));

        JsonObject deltas = new JsonObject();
        JsonObject baseCtx = objectValue(baseline, "context");
        JsonObject targetCtx = objectValue(target, "context");
        addDelta(deltas, "tps", numberValue(baseCtx, "tps_1m"), numberValue(targetCtx, "tps_1m"));
        addDelta(deltas, "mspt_p95_ms", numberValue(baseCtx, "mspt_p95_1m"),
                numberValue(targetCtx, "mspt_p95_1m"));
        addDelta(deltas, "players", numberValue(baseCtx, "players"), numberValue(targetCtx, "players"));
        addDelta(deltas, "entities", numberValue(baseCtx, "world_entities"),
                numberValue(targetCtx, "world_entities"));
        out.add("deltas", deltas);
        out.add("source_deltas", compareSourceShares(baseline, target));
        out.add("config_deltas", compareSparkConfigs(baseline, target));
        return out;
    }

    private static JsonObject sparkCompareSnapshot(String path, JsonObject profile) {
        JsonObject out = new JsonObject();
        out.addProperty("source_path", path);
        out.addProperty("captured_at", stringValue(profile, "captured_at", null));
        out.addProperty("mode", sparkMode(profile));
        out.addProperty("thread_scope", sparkThreadScope(profile));
        out.addProperty("duration_ms", numberValue(profile, "duration_ms"));
        JsonObject ctx = objectValue(profile, "context");
        out.addProperty("tps", numberValue(ctx, "tps_1m"));
        out.addProperty("mspt_p95_ms", numberValue(ctx, "mspt_p95_1m"));
        return out;
    }

    private static JsonArray compareSourceShares(JsonObject baseline, JsonObject target) {
        Map<String, Double> before = sparkSourceShares(baseline);
        Map<String, Double> after = sparkSourceShares(target);
        Set<String> ids = new HashSet<>(before.keySet());
        ids.addAll(after.keySet());
        List<String> ordered = new ArrayList<>(ids);
        ordered.sort(Comparator
                .comparingDouble((String id) -> Math.abs(after.getOrDefault(id, 0d)
                        - before.getOrDefault(id, 0d))).reversed()
                .thenComparing(String::compareTo));
        JsonArray out = new JsonArray();
        for (String id : ordered.stream().limit(40).toList()) {
            double base = before.getOrDefault(id, 0d);
            double next = after.getOrDefault(id, 0d);
            JsonObject row = new JsonObject();
            row.addProperty("source_id", id);
            row.addProperty("baseline_own_pct", base);
            row.addProperty("target_own_pct", next);
            row.addProperty("delta_own_pct", next - base);
            out.add(row);
        }
        return out;
    }

    private static Map<String, Double> sparkSourceShares(JsonObject profile) {
        JsonArray rows = profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()
                ? profile.getAsJsonArray("source_rollups")
                : profile.has("mod_rollups") && profile.get("mod_rollups").isJsonArray()
                ? profile.getAsJsonArray("mod_rollups") : new JsonArray();
        Map<String, Double> out = new HashMap<>();
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String id = stringValue(row, "source_id", stringValue(row, "mod_id", "unknown"));
            double pct = row.has("own_pct") ? numberValue(row, "own_pct") : numberValue(row, "pct");
            out.merge(id, pct, Double::sum);
        }
        return out;
    }

    private static JsonArray compareSparkConfigs(JsonObject baseline, JsonObject target) {
        JsonObject before = sparkServerProperties(baseline);
        JsonObject after = sparkServerProperties(target);
        JsonArray out = new JsonArray();
        for (String key : List.of(
                "view-distance",
                "simulation-distance",
                "max-tick-time",
                "sync-chunk-writes",
                "entity-broadcast-range-percentage")) {
            JsonElement left = before.get(key);
            JsonElement right = after.get(key);
            if (left == null && right == null) {
                continue;
            }
            String leftText = left == null || left.isJsonNull() ? null : left.getAsString();
            String rightText = right == null || right.isJsonNull() ? null : right.getAsString();
            if (java.util.Objects.equals(leftText, rightText)) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("key", key);
            if (leftText != null) {
                row.addProperty("baseline", leftText);
            }
            if (rightText != null) {
                row.addProperty("target", rightText);
            }
            out.add(row);
        }
        return out;
    }

    private static JsonObject sparkServerProperties(JsonObject profile) {
        JsonObject capture = objectValue(profile, "capture");
        JsonObject configs = objectValue(capture, "server_configurations");
        String raw = stringValue(configs, "server.properties", null);
        if (raw == null || raw.isBlank()) {
            return new JsonObject();
        }
        try {
            JsonObject parsed = GSON.fromJson(raw, JsonObject.class);
            return parsed != null ? parsed : new JsonObject();
        } catch (Exception ignored) {
            return new JsonObject();
        }
    }

    private static JsonElement fullSparkTree(DashboardHttpServer host, String sourcePath, JsonObject profile) {
        JsonObject cached = host == null ? null : host.cachedSparkFullTree(sourcePath);
        if (cached != null) {
            return cached;
        }
        return findSparkTree(profile);
    }

    private static JsonElement findSparkTree(JsonObject profile) {
        if (profile.has("call_tree")) {
            return profile.get("call_tree");
        }
        JsonObject analysis = objectValue(profile, "analysis");
        if (analysis != null && analysis.has("call_tree")) {
            return analysis.get("call_tree");
        }
        if (profile.has("threads")) {
            return profile.get("threads");
        }
        return null;
    }

    private static JsonObject boundedSparkTree(JsonObject sourceTree, Map<String, String> query, int maxNodes) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : sourceTree.entrySet()) {
            if (!"threads".equals(entry.getKey())
                    && !"nodes_emitted".equals(entry.getKey())
                    && !"truncated".equals(entry.getKey())) {
                out.add(entry.getKey(), entry.getValue().deepCopy());
            }
        }

        String requestedThread = query.get("thread");
        String searchParam = query.get("search");
        String sourceParam = query.get("source");
        String search = searchParam != null ? searchParam.strip().toLowerCase(Locale.ROOT) : "";
        String source = sourceParam != null ? sourceParam.strip().toLowerCase(Locale.ROOT) : "";
        double minShare = Math.max(0d, doubleValue(query.get("min_share"), 0d));
        int[] windowIndexes = selectedWindowIndexes(sourceTree, query.get("window"));

        JsonArray sourceThreads = sourceTree.has("threads") && sourceTree.get("threads").isJsonArray()
                ? sourceTree.getAsJsonArray("threads") : new JsonArray();
        ApiTreeBudget budget = new ApiTreeBudget(maxNodes);
        JsonArray threads = new JsonArray();
        for (JsonElement element : sourceThreads) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject thread = element.getAsJsonObject();
            String name = stringValue(thread, "name", "");
            if (requestedThread != null && !requestedThread.isBlank()
                    && !name.equalsIgnoreCase(requestedThread)
                    && !stringValue(thread, "id", "").equalsIgnoreCase(requestedThread)) {
                continue;
            }
            double denominator = selectedWeight(thread, "inclusive_by_window",
                    numberValue(thread, "inclusive_weight"), windowIndexes);
            if (denominator <= 0) {
                denominator = 1d;
            }
            JsonObject filtered = copyTreeNode(thread, search, source, minShare,
                    windowIndexes, denominator, budget, true);
            if (filtered != null) {
                threads.add(filtered);
            }
            if (budget.remaining <= 0) {
                break;
            }
        }
        out.add("threads", threads);
        out.addProperty("nodes_emitted", budget.emitted);
        out.addProperty("truncated",
                budget.truncated || booleanValue(sourceTree, "truncated", false));
        if (windowIndexes.length > 0) {
            JsonArray selected = new JsonArray();
            for (int index : windowIndexes) {
                selected.add(index);
            }
            out.add("selected_window_indexes", selected);
        }
        out.addProperty("query_applied",
                !search.isBlank() || !source.isBlank() || minShare > 0 || windowIndexes.length > 0
                        || (requestedThread != null && !requestedThread.isBlank()));
        return out;
    }

    private static JsonObject copyTreeNode(
            JsonObject node,
            String search,
            String source,
            double minShare,
            int[] windowIndexes,
            double denominator,
            ApiTreeBudget budget,
            boolean threadRoot) {
        if (!threadRoot && budget.remaining <= 0) {
            budget.truncated = true;
            return null;
        }
        JsonArray originalChildren = node.has("children") && node.get("children").isJsonArray()
                ? node.getAsJsonArray("children") : new JsonArray();
        JsonArray children = new JsonArray();
        for (JsonElement childElement : originalChildren) {
            if (!childElement.isJsonObject()) {
                continue;
            }
            JsonObject child = copyTreeNode(childElement.getAsJsonObject(), search, source,
                    minShare, windowIndexes, denominator, budget, false);
            if (child != null) {
                children.add(child);
            }
            if (budget.remaining <= 0) {
                if (children.size() < originalChildren.size()) {
                    budget.truncated = true;
                }
                break;
            }
        }

        double inclusive = selectedWeight(node, "inclusive_by_window",
                numberValue(node, "inclusive_weight"), windowIndexes);
        double self = selectedWeight(node, "self_by_window",
                numberValue(node, "self_weight"), windowIndexes);
        double involvementPct = denominator > 0 ? inclusive * 100d / denominator : 0d;
        double ownPct = denominator > 0 ? self * 100d / denominator : 0d;
        String haystack = (stringValue(node, "class", "") + " "
                + stringValue(node, "method", "") + " "
                + stringValue(node, "name", "") + " "
                + stringValue(node, "mod_id", "") + " "
                + stringValue(node, "source", "")).toLowerCase(Locale.ROOT);
        boolean searchMatch = search.isBlank() || haystack.contains(search);
        boolean sourceMatch = source.isBlank()
                || stringValue(node, "mod_id", "").equalsIgnoreCase(source)
                || stringValue(node, "source", "").toLowerCase(Locale.ROOT).contains(source);
        boolean shareMatch = minShare <= 0 || ownPct >= minShare || involvementPct >= minShare;
        boolean directMatch = searchMatch && sourceMatch && shareMatch;
        if (!threadRoot && !directMatch && children.isEmpty()) {
            return null;
        }

        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : node.entrySet()) {
            String key = entry.getKey();
            if (!"children".equals(key)
                    && !"inclusive_weight".equals(key)
                    && !"self_weight".equals(key)
                    && !"involvement_pct".equals(key)
                    && !"own_pct".equals(key)) {
                out.add(key, entry.getValue().deepCopy());
            }
        }
        out.addProperty("inclusive_weight", inclusive);
        out.addProperty("self_weight", self);
        out.addProperty("involvement_pct", Math.round(involvementPct * 100d) / 100d);
        out.addProperty("own_pct", Math.round(ownPct * 100d) / 100d);
        out.add("children", children);
        if (!threadRoot) {
            budget.remaining--;
            budget.emitted++;
        }
        return out;
    }

    private static double selectedWeight(
            JsonObject node, String arrayKey, double fallback, int[] windowIndexes) {
        if (windowIndexes.length == 0 || !node.has(arrayKey) || !node.get(arrayKey).isJsonArray()) {
            return fallback;
        }
        JsonArray values = node.getAsJsonArray(arrayKey);
        double total = 0d;
        for (int index : windowIndexes) {
            if (index >= 0 && index < values.size() && !values.get(index).isJsonNull()) {
                total += values.get(index).getAsDouble();
            }
        }
        return total;
    }

    private static int[] selectedWindowIndexes(JsonObject tree, String requestedWindow) {
        if (requestedWindow == null || requestedWindow.isBlank()) {
            return new int[0];
        }
        JsonArray windows = tree.has("time_windows") && tree.get("time_windows").isJsonArray()
                ? tree.getAsJsonArray("time_windows") : new JsonArray();
        List<Integer> indexes = new ArrayList<>();
        for (String token : requestedWindow.split(",")) {
            String value = token.strip();
            if (value.isEmpty()) {
                continue;
            }
            int dash = value.indexOf('-');
            if (dash > 0) {
                int start = parseInt(value.substring(0, dash), -1);
                int end = parseInt(value.substring(dash + 1), -1);
                if (start >= 0 && end >= start && end - start <= 1_000) {
                    for (int i = start; i <= end; i++) {
                        addWindowIndex(indexes, windows, i);
                    }
                    continue;
                }
            }
            addWindowIndex(indexes, windows, parseInt(value, -1));
        }
        return indexes.stream().distinct().mapToInt(Integer::intValue).toArray();
    }

    private static void addWindowIndex(List<Integer> indexes, JsonArray windows, int requested) {
        if (requested < 0) {
            return;
        }
        for (int i = 0; i < windows.size(); i++) {
            if (!windows.get(i).isJsonNull() && windows.get(i).getAsLong() == requested) {
                indexes.add(i);
                return;
            }
        }
        if (requested < windows.size()) {
            indexes.add(requested);
        }
    }

    private static final class ApiTreeBudget {
        private int remaining;
        private int emitted;
        private boolean truncated;

        private ApiTreeBudget(int remaining) {
            this.remaining = remaining;
        }
    }

    private static JsonArray boundedMethodNodes(JsonObject profile, Map<String, String> query, int maxNodes) {
        JsonArray out = new JsonArray();
        if (!profile.has("top_methods") || !profile.get("top_methods").isJsonArray()) {
            return out;
        }
        String searchParam = query.get("search");
        String sourceParam = query.get("source");
        String search = searchParam != null ? searchParam.toLowerCase(Locale.ROOT) : "";
        String source = sourceParam != null ? sourceParam.toLowerCase(Locale.ROOT) : "";
        double minShare = doubleValue(query.get("min_share"), 0);
        int count = 0;
        for (JsonElement el : profile.getAsJsonArray("top_methods")) {
            if (!el.isJsonObject() || count >= maxNodes) {
                break;
            }
            JsonObject row = el.getAsJsonObject();
            String haystack = row.toString().toLowerCase(Locale.ROOT);
            if (!search.isBlank() && !haystack.contains(search)) {
                continue;
            }
            if (!source.isBlank() && !haystack.contains(source)) {
                continue;
            }
            double pct = row.has("own_pct") ? numberValue(row, "own_pct") : numberValue(row, "pct");
            if (pct < minShare) {
                continue;
            }
            out.add(row.deepCopy());
            count++;
        }
        return out;
    }

    private static String sparkMode(JsonObject profile) {
        String mode = stringValue(profile, "mode", null);
        if (mode == null) {
            JsonObject config = objectValue(profile, "profile_config");
            mode = stringValue(config, "mode", "execution");
        }
        return mode;
    }

    private static String sparkThreadScope(JsonObject profile) {
        JsonObject thread = objectValue(profile, "server_thread");
        String scope = stringValue(thread, "name", null);
        if (scope == null) {
            JsonObject tree = objectValue(profile, "call_tree");
            if (tree != null && tree.has("threads") && tree.get("threads").isJsonArray()) {
                for (JsonElement element : tree.getAsJsonArray("threads")) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject candidate = element.getAsJsonObject();
                    if (booleanValue(candidate, "selected", false)) {
                        scope = stringValue(candidate, "name", null);
                        break;
                    }
                }
            }
        }
        if (scope == null) {
            scope = stringValue(profile, "thread_scope", "Server thread");
        }
        return scope;
    }

    private static void addDelta(JsonObject out, String key, double baseline, double target) {
        JsonObject value = new JsonObject();
        value.addProperty("baseline", baseline);
        value.addProperty("target", target);
        value.addProperty("delta", target - baseline);
        out.add(key, value);
    }

    private static JsonObject objectValue(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonObject()
                ? object.getAsJsonObject(key) : null;
    }

    private static double numberValue(JsonObject object, String key) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsDouble() : 0d;
    }

    private static String stringValue(JsonObject object, String key, String fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsString() : fallback;
    }

    private static int intValue(JsonObject object, String key, int fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsInt() : fallback;
    }

    private static boolean booleanValue(JsonObject object, String key, boolean fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsBoolean() : fallback;
    }

    private static double doubleValue(String value, double fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void sendSparkError(HttpExchange ex, int status, String code, String message)
            throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("error", code);
        err.addProperty("message", message);
        DashboardHttpServer.sendJson(ex, status, err);
    }

}
