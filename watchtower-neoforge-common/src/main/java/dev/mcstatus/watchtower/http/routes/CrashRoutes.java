package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageFiles;
import dev.mcstatus.watchtower.CrashScanCache;
import dev.mcstatus.watchtower.DashboardAudit;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.ModMutateHttp;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.QueryParams;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.analyze.LegacyKindMap;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.report.SupportSafePaths;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CrashRoutes {
    private static final int MAX_CRASH_REPORT_BYTES = 512 * 1024;

    private CrashRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/crashes/acks", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, CrashRoutes::handleCrashAcks),
                new Route("/api/crashes/ack", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, CrashRoutes::handleCrashAck),
                new Route("/api/crashes/acknowledge-all", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, CrashRoutes::handleCrashAckAll),
                new Route("/api/crashes/context", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, CrashRoutes::handleCrashContext),
                new Route("/api/crashes/page", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, CrashRoutes::handleCrashPage),
                new Route("/api/crashes/report", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, CrashRoutes::handleCrashReport),
                new Route("/api/crashes/scan", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, true, true, false, CrashRoutes::handleCrashScan),
                new Route("/api/crashes", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, CrashRoutes::handleCrashesGrouped));
    }

    private static void handleCrashAcks(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, acksBody(WatchtowerPaths.statePath(serverContext)));
    }

    /** The acks answer: reviewed crash files, and reviewed crash groups with who and when. */
    public static JsonObject acksBody(Path statePath) throws IOException {
        JsonObject out = new JsonObject();
        out.add("acknowledged_crashes", StateManager.getAcknowledgedCrashes(statePath));
        out.add("acknowledged_groups", StateManager.getAcknowledgedGroups(statePath));
        return out;
    }

    private static void handleCrashAck(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        String file = json.has("file") && !json.get("file").isJsonNull()
                ? json.get("file").getAsString() : null;
        if (file == null || file.isBlank()) {
            refuseMissingFile(ex);
            return;
        }
        boolean reviewed = !json.has("reviewed") || json.get("reviewed").getAsBoolean();
        Path statePath = WatchtowerPaths.statePath(serverContext);
        if (reviewed) {
            String category = json.has("category") && !json.get("category").isJsonNull()
                    ? json.get("category").getAsString() : null;
            String plainEnglish = json.has("plain_english") && !json.get("plain_english").isJsonNull()
                    ? json.get("plain_english").getAsString() : null;
            StateManager.acknowledgeCrash(statePath, file, Instant.now(),
                    DashboardAuthHttp.actorOf(ex), ruleIdFor(serverContext, file), category, plainEnglish);
        } else {
            StateManager.unacknowledgeCrash(statePath, file);
        }
        DashboardAudit.record(reviewed ? "crash_acked" : "crash_unacked",
                DashboardAuthHttp.sessionOf(ex), file, null, DashboardAuthHttp.clientIp(ex));
        try {
            OpsCacheWriter.applyCrashAcks(
                    StorageHandles.opsStoreForServer(serverContext.serverDirectory()), statePath);
        } catch (Exception e) {
            ModRuntime.logger().debug("crash ack ops-cache sync failed: {}", e.toString());
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("acknowledged_crashes", StateManager.getAcknowledgedCrashes(statePath));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    /**
     * The id of the rule that matched this crash file, from live {@code ops.crashes.entries}, or null when the row is
     * unknown or no rule matched. Saved with the review so a later rule rename can move the review along.
     */
    private static String ruleIdFor(ServerContext serverContext, String file) {
        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            return ruleId(opsCache, file);
        } catch (IOException | RuntimeException e) {
            ModRuntime.logger().debug("crash ack rule id lookup failed: {}", e.toString());
            return null;
        }
    }

    /**
     * The {@code rule_id} saved for this crash file in live {@code crashes.entries} (or legacy
     * {@code optional.crash_summaries}), or null when the document, the crash or the id are missing or blank.
     * Rows saved before R10 hold the id under {@code matched_rule_id}; that key is still read.
     */
    public static String ruleId(JsonObject source, String file) {
        if (source == null || file == null) {
            return null;
        }
        String bare = bareCrashFile(file);
        if (source.has(OpsCacheSchema.CRASHES) && source.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject crashes = source.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (crashes.has(OpsCacheSchema.CRASHES_ENTRIES)
                    && crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                String found = findRuleIdInArray(crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES), bare);
                if (found != null) {
                    return found;
                }
            }
        }
        if (source.has("optional") && source.get("optional").isJsonObject()) {
            JsonObject optional = source.getAsJsonObject("optional");
            if (optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()) {
                return findRuleIdInArray(optional.getAsJsonArray("crash_summaries"), bare);
            }
        }
        return null;
    }

    private static String findRuleIdInArray(JsonArray rows, String bare) {
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (row.has("file") && !row.get("file").isJsonNull()
                    && bare.equals(bareCrashFile(row.get("file").getAsString()))
                    && ruleIdKey(row) != null) {
                String id = row.get(ruleIdKey(row)).getAsString();
                return id.isBlank() ? null : id;
            }
        }
        return null;
    }

    /** The key that holds this row's rule id: {@code rule_id}, else the pre-R10 {@code matched_rule_id}, else null. */
    private static String ruleIdKey(JsonObject row) {
        for (String key : new String[] {"rule_id", "matched_rule_id"}) {
            if (row.has(key) && !row.get(key).isJsonNull()) {
                return key;
            }
        }
        return null;
    }

    private static void handleCrashesGrouped(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, buildGroupedCrashesResponse(serverContext));
    }

    private static void handleCrashAckAll(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        String fingerprint = json.has("fingerprint") && !json.get("fingerprint").isJsonNull()
                ? json.get("fingerprint").getAsString() : null;
        String scope = json.has("scope") && !json.get("scope").isJsonNull()
                ? json.get("scope").getAsString() : "unreviewed";

        Path statePath = WatchtowerPaths.statePath(serverContext);
        JsonObject grouped = buildGroupedCrashesResponse(serverContext);
        List<String> toAck = new ArrayList<>();
        Map<String, Integer> groupMemberCounts = new HashMap<>();
        if (grouped.has("groups") && grouped.get("groups").isJsonArray()) {
            for (JsonElement gel : grouped.getAsJsonArray("groups")) {
                JsonObject group = gel.getAsJsonObject();
                String fp = group.has("fingerprint") ? group.get("fingerprint").getAsString() : "";
                if (fingerprint != null && !fingerprint.isBlank() && !fingerprint.equals(fp)) {
                    continue;
                }
                if (fingerprint == null && scope != null && !"unreviewed".equalsIgnoreCase(scope)
                        && !"all".equalsIgnoreCase(scope)) {
                    continue;
                }
                int memberAcked = 0;
                if (group.has("members") && group.get("members").isJsonArray()) {
                    for (JsonElement mel : group.getAsJsonArray("members")) {
                        JsonObject member = mel.getAsJsonObject();
                        boolean acknowledged = member.has("acknowledged")
                                && member.get("acknowledged").getAsBoolean();
                        if (acknowledged && (fingerprint == null || !"all".equalsIgnoreCase(scope))) {
                            continue;
                        }
                        String file = member.has("file") ? member.get("file").getAsString() : null;
                        if (file != null && !file.isBlank()) {
                            toAck.add(file);
                            memberAcked++;
                        }
                    }
                }
                if (memberAcked > 0 && fp != null && !fp.isBlank()) {
                    groupMemberCounts.put(fp, memberAcked);
                }
            }
        }

        Instant now = Instant.now();
        int acknowledged = StateManager.acknowledgeAllCrashes(
                statePath, toAck, now, DashboardAuthHttp.actorOf(ex));
        for (Map.Entry<String, Integer> e : groupMemberCounts.entrySet()) {
            StateManager.recordAcknowledgedGroup(
                    statePath, e.getKey(), now, DashboardAuthHttp.actorOf(ex), e.getValue());
        }
        DashboardAudit.record("crash_acked", DashboardAuthHttp.sessionOf(ex),
                null, acknowledged + " crash reports", DashboardAuthHttp.clientIp(ex));
        try {
            OpsCacheWriter.applyCrashAcks(
                    StorageHandles.opsStoreForServer(serverContext.serverDirectory()), statePath);
        } catch (Exception e) {
            ModRuntime.logger().debug("crash ack-all ops-cache sync failed: {}", e.toString());
        }

        JsonObject out = buildGroupedCrashesResponse(serverContext);
        out.addProperty("ok", true);
        out.addProperty("acknowledged", acknowledged);
        out.add("acknowledged_crashes", StateManager.getAcknowledgedCrashes(statePath));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleCrashContext(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String file = null;
        int minutes = 10;
        Map<String, String> query = req.query();
        file = query.get("file");
        minutes = QueryParams.intParam(query, "minutes", minutes);
        if (file == null || file.isBlank()) {
            refuseMissingFile(ex);
            return;
        }
        minutes = Math.max(1, Math.min(60, minutes));
        String bareFile = bareCrashFile(file);

        long crashEpoch = 0;
        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
            crashEpoch = crashEpochFromOps(opsCache, bareFile);
        } catch (IOException | RuntimeException ignored) {
        }
        if (crashEpoch <= 0) {
            crashEpoch = crashEpochFor(serverContext.serverDirectory().resolve("crash-reports"), bareFile);
        }
        if (crashEpoch <= 0) {
            ErrorBody.send(ex, 404, "not_found", RulebookText.say("text.common.crash_not_found", RulebookText.values()));
            return;
        }

        Path logPath = serverContext.serverDirectory().resolve("logs").resolve("latest.log");
        JsonObject preCrash = PreCrashContextBuilder.buildWithMetrics(
                crashEpoch,
                minutes,
                LiveMetricsService.get().metrics(),
                logPath,
                new JsonObject(),
                new JsonArray());

        JsonObject out = new JsonObject();
        out.addProperty("file", bareFile);
        out.addProperty("minutes", minutes);
        out.add("pre_crash", preCrash);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    /** Resolves a crash's epoch seconds from live {@code ops.crashes.entries} ({@code time} then {@code mtime}). */
    public static long crashEpochFromOps(JsonObject opsCache, String bareFile) {
        if (opsCache == null || bareFile == null || bareFile.isBlank()
                || !opsCache.has(OpsCacheSchema.CRASHES) || !opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            return 0L;
        }
        JsonObject crashes = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
        if (!crashes.has(OpsCacheSchema.CRASHES_ENTRIES)
                || !crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
            return 0L;
        }
        String target = bareCrashFile(bareFile);
        for (JsonElement el : crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String rowFile = row.has("file") && !row.get("file").isJsonNull() ? row.get("file").getAsString() : "";
            if (!target.equals(bareCrashFile(rowFile))) {
                continue;
            }
            if (row.has("time") && row.get("time").isJsonPrimitive()) {
                Instant t = TimeParse.parseTime(row.get("time").getAsString());
                if (t != null && t.getEpochSecond() > 0) {
                    return t.getEpochSecond();
                }
            }
            if (row.has("mtime") && row.get("mtime").isJsonPrimitive()
                    && row.get("mtime").getAsJsonPrimitive().isNumber()) {
                long m = row.get("mtime").getAsLong();
                if (m > TimeParse.MILLIS_FLOOR) {
                    m /= 1000L;
                }
                if (m > 0) {
                    return m;
                }
            }
        }
        return 0L;
    }

    private static final String EXTERNAL_KILL_PREFIX = "external-kill-";

    /**
     * Time (epoch seconds) of the crash an id names, or 0 when it names nothing real. An external-kill id carries
     * its kill time (it has no crash file). Any other id is a file name inside the crash folder. An id that is
     * not a valid path on this OS, or that points outside the folder, is the same "nothing" as a missing file.
     */
    public static long crashEpochFor(Path crashDirRaw, String bareFile) throws IOException {
        if (bareFile == null || bareFile.isBlank()) {
            return 0;
        }
        if (bareFile.startsWith(EXTERNAL_KILL_PREFIX)) {
            try {
                return java.time.OffsetDateTime.parse(bareFile.substring(EXTERNAL_KILL_PREFIX.length()))
                        .toInstant().getEpochSecond();
            } catch (RuntimeException e) {
                return 0;
            }
        }
        Path crashPath = SupportSafePaths.resolveBasename(crashDirRaw, bareFile);
        if (crashPath != null && Files.isRegularFile(crashPath)) {
            return Files.getLastModifiedTime(crashPath).toInstant().getEpochSecond();
        }
        return 0;
    }

    private static void handleCrashReport(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String file = req.query().get("file");
        if (file == null || file.isBlank()) {
            refuseMissingFile(ex);
            return;
        }
        String bareFile = file.startsWith("crash-reports/") ? file.substring("crash-reports/".length()) : file;
        Path crashPath = SupportSafePaths.resolveBasename(serverContext.serverDirectory().resolve("crash-reports"), bareFile);
        if (crashPath == null) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file");
            return;
        }
        if (!Files.isRegularFile(crashPath)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Crash report not found");
            return;
        }
        long size = Files.size(crashPath);
        boolean truncated = size > MAX_CRASH_REPORT_BYTES;
        byte[] bytes = Files.readAllBytes(crashPath);
        int limit = truncated ? MAX_CRASH_REPORT_BYTES : bytes.length;
        String content = new String(bytes, 0, limit, StandardCharsets.UTF_8);
        JsonObject out = new JsonObject();
        out.addProperty("file", bareFile);
        out.addProperty("content", content);
        out.addProperty("truncated", truncated);
        out.addProperty("size", size);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    static final long MAX_CRASH_PAGE_BYTES = 2L * 1024 * 1024;

    /** Serves the HTML page beside a crash text as a download, bytes as they are on disk. */
    private static void handleCrashPage(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String file = req.query().get("file");
        if (file == null || file.isBlank()) {
            refuseMissingFile(ex);
            return;
        }
        String bareFile = file.startsWith("crash-reports/") ? file.substring("crash-reports/".length()) : file;
        if (!bareFile.endsWith(".txt")) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file");
            return;
        }
        Path txt = SupportSafePaths.resolveBasename(serverContext.serverDirectory().resolve("crash-reports"), bareFile);
        if (txt == null) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Invalid file");
            return;
        }
        Path page = CrashPageFiles.pagePathFor(txt);
        // A symlink could point outside crash-reports, so it counts as not found.
        if (!Files.isRegularFile(page, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Crash report page not found");
            return;
        }
        if (Files.size(page) > MAX_CRASH_PAGE_BYTES) {
            DashboardHttpServer.send(ex, 413, "text/plain", "Crash report page too large");
            return;
        }
        byte[] bytes = Files.readAllBytes(page);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "text/html; charset=utf-8");
        h.set("Content-Disposition", "attachment; filename=\"" + page.getFileName() + "\"");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'");
        ex.sendResponseHeaders(200, bytes.length);
        try (java.io.OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void handleCrashScan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            String serverDir = serverContext.serverDirectory().toAbsolutePath().toString();
            CrashScanCache.Answer answer = CrashScanCache.scanAnswer(serverDir, () -> {
                Path statePath = WatchtowerPaths.statePath(serverContext);
                Path rollupsPath = WatchtowerPaths.performanceRollupsPath(serverContext);
                ReportConfig crashCfg = ModReportConfig.forServer(serverContext);
                // Manual Scan always force-reenriches so jar upgrades refresh Unknown labels.
                CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(
                        serverDir, statePath, crashCfg.crashEnrichOnMtime(), true);
                OpsCacheWriter.applyScanResult(
                        StorageHandles.opsStoreForServer(serverContext.serverDirectory()), statePath, rollupsPath, scan, OpsCacheSchema.SOURCE_SCAN);
                List<CrashScanCache.Row> rows = new ArrayList<>();
                for (CrashMtimeScanner.CrashEntry entry : scan.entries()) {
                    rows.add(new CrashScanCache.Row(
                            entry.file(), entry.mtime(), entry.size(), entry.displayLabel()));
                }
                return new CrashScanCache.Snapshot(
                        scan.scannedAt(), scan.newCount(), scan.unreviewed(), rows);
            });
            CrashScanCache.Snapshot snap = answer.snapshot();
            JsonObject out = new JsonObject();
            out.addProperty("scanned_at", snap.scannedAt().toString());
            out.addProperty("new_count", snap.newCount());
            out.addProperty("unreviewed", snap.unreviewed());
            JsonArray crashes = new JsonArray();
            for (CrashScanCache.Row row : snap.rows()) {
                JsonObject crash = new JsonObject();
                crash.addProperty("file", row.file());
                crash.addProperty("mtime", row.mtime());
                crash.addProperty("size", row.size());
                if (row.displayLabel() != null && !row.displayLabel().isBlank()) {
                    crash.addProperty("display_label", row.displayLabel());
                }
                crashes.add(crash);
            }
            out.add("crashes", crashes);
            out.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Crash scan failed: {}", e.toString());
            ErrorBody.send(ex, 500, "scan_failed", RulebookText.say("text.common.crash_scan_failed", RulebookText.values()));
        }
    }

    private static JsonObject buildGroupedCrashesResponse(ServerContext server) throws IOException {
        return DashboardHttpServer.buildGroupedCrashesResponse(server);
    }

    /**
     * Append synthetic crash rows from the ops-cache {@code external_kill} block (and its recent history).
     * Built per request so they survive ops polls that rebuild {@code crashes.entries} from files.
     */
    public static void appendExternalKillRows(JsonObject opsCache, JsonArray entries) {
        if (opsCache == null || entries == null) {
            return;
        }
        if (!opsCache.has(OpsCacheSchema.EXTERNAL_KILL)
                || !opsCache.get(OpsCacheSchema.EXTERNAL_KILL).isJsonObject()) {
            return;
        }
        JsonObject ek = opsCache.getAsJsonObject(OpsCacheSchema.EXTERNAL_KILL);
        JsonObject row = externalKillToCrashRow(ek);
        if (row != null) {
            entries.add(row);
        }
        if (ek.has(OpsCacheSchema.EXTERNAL_KILL_RECENT)
                && ek.get(OpsCacheSchema.EXTERNAL_KILL_RECENT).isJsonArray()) {
            for (JsonElement el : ek.getAsJsonArray(OpsCacheSchema.EXTERNAL_KILL_RECENT)) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject recentRow = externalKillToCrashRow(el.getAsJsonObject());
                if (recentRow != null) {
                    entries.add(recentRow);
                }
            }
        }
    }

    private static JsonObject externalKillToCrashRow(JsonObject ek) {
        if (ek == null || ek.size() == 0) {
            return null;
        }
        String subtype = ek.has("subtype") && !ek.get("subtype").isJsonNull()
                ? ek.get("subtype").getAsString() : "";
        String killedAt = ek.has("killed_at") && !ek.get("killed_at").isJsonNull()
                ? ek.get("killed_at").getAsString() : "";
        if (killedAt.isBlank() && ek.has("detected_at") && !ek.get("detected_at").isJsonNull()) {
            killedAt = ek.get("detected_at").getAsString();
        }
        if (killedAt.isBlank()) {
            return null;
        }
        JsonObject row = new JsonObject();
        row.addProperty("file", "external-kill-" + killedAt);
        long mtime = 0L;
        try {
            // Any offset is fine (+02:00, Z); the row's time is the same instant in UTC.
            Instant killed = java.time.OffsetDateTime.parse(killedAt).toInstant();
            mtime = killed.getEpochSecond();
            row.addProperty("time", Instant.ofEpochSecond(mtime).toString());
        } catch (Exception ignored) {
            // An unparseable killed_at leaves the row without a time, never a made-up one.
        }
        row.addProperty("mtime", mtime);
        row.addProperty("size", 0);
        row.addProperty("source", "external_kill");
        row.addProperty("failure_kind", "external_kill");
        row.addProperty("rule_id", "crash.external.kill");
        if (ek.has("display_label") && !ek.get("display_label").isJsonNull()) {
            row.add("display_label", ek.get("display_label"));
        }
        if (ek.has("plain_english") && !ek.get("plain_english").isJsonNull()) {
            row.add("plain_english", ek.get("plain_english"));
        }
        if (ek.has("likely_cause") && !ek.get("likely_cause").isJsonNull()) {
            row.add("likely_cause", ek.get("likely_cause"));
        }
        if (ek.has("confidence") && !ek.get("confidence").isJsonNull()) {
            row.add("confidence", ek.get("confidence"));
        }
        if (ek.has("fix_hints") && ek.get("fix_hints").isJsonArray()) {
            row.add("fix_hints", ek.get("fix_hints").deepCopy());
        }
        JsonObject details = new JsonObject();
        if (!subtype.isBlank()) {
            details.addProperty("external_kill_subtype", subtype);
            row.addProperty("subtype", subtype);
        }
        if (ek.has("kernel_log_readable") && !ek.get("kernel_log_readable").isJsonNull()) {
            details.add("kernel_log_readable", ek.get("kernel_log_readable"));
        }
        row.add("details", details);
        return row;
    }

    /**
     * Gives the server's crash words to every merged row that has none: external-kill rows, ops-only
     * entries, and facts written before this jar. Rows that already carry a title keep their words.
     * Every row ends with a fix plan.
     */
    public static void fillMissingCrashWords(JsonArray rows) {
        fillMissingCrashWords(rows, null, null);
    }

    /**
     * As above. A row that gets new words gets a fresh fix plan; a row that keeps its words gets one only when
     * it has none (facts written before the plan moved to the server). {@code mods} is the facts mod list or
     * null; {@code familyByKind} may be null (the chip then comes from the kind checks).
     */
    public static void fillMissingCrashWords(JsonArray rows, JsonArray mods,
                                             Map<String, String> familyByKind) {
        fillMissingCrashWords(rows, mods, familyByKind, null);
    }

    /**
     * Same, and {@code hostMemorySteps} (from {@code HostMemorySteps} for the current setup) end the fix plan of every
     * heap or native memory crash (an empty list takes an old setup's lines off). A memory row that already holds a plan gets it built again, so a change of setup shows at once.
     * Null changes nothing.
     */
    public static void fillMissingCrashWords(JsonArray rows, JsonArray mods,
                                             Map<String, String> familyByKind, java.util.List<String> hostMemorySteps) {
        if (rows == null) {
            return;
        }
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            JsonElement title = row.get("title");
            boolean hasTitle = title != null && title.isJsonPrimitive() && !title.getAsString().isBlank();
            if (!hasTitle) {
                dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(row);
                dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(row);
            }
            boolean memoryAgain = hostMemorySteps != null
                    && dev.mcstatus.watchtower.core.analyze.CrashFixPlan.memoryCategory(row);
            if (!hasTitle || !row.has("fix_plan") || memoryAgain) {
                dev.mcstatus.watchtower.core.analyze.CrashFixPlan.fill(row, mods,
                        familyByKind == null ? Map.of() : familyByKind, hostMemorySteps);
            }
        }
    }

    public static JsonArray mergeCrashRows(JsonArray summaries, JsonArray entries) {
        Map<String, JsonObject> entryByBare = new HashMap<>();
        if (entries != null) {
            for (JsonElement el : entries) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String file = row.has("file") ? row.get("file").getAsString() : "";
                if (!file.isBlank()) {
                    entryByBare.put(bareCrashFile(file), LegacyKindMap.mapRow(row));
                }
            }
        }

        JsonArray out = new JsonArray();
        if (summaries != null && summaries.size() > 0) {
            Set<String> seen = new HashSet<>();
            for (JsonElement el : summaries) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = LegacyKindMap.mapRow(el.getAsJsonObject()).deepCopy();
                String file = row.has("file") ? row.get("file").getAsString() : "";
                String bare = bareCrashFile(file);
                seen.add(bare);
                JsonObject entry = entryByBare.get(bare);
                if (entry != null) {
                    if (entry.has("mtime") && !row.has("mtime")) {
                        row.add("mtime", entry.get("mtime"));
                    }
                    if (entry.has("size") && !row.has("size")) {
                        row.add("size", entry.get("size"));
                    }
                    if (entry.has("display_label") && !row.has("display_label")) {
                        row.add("display_label", entry.get("display_label"));
                    }
                    // The live scan's sentence and ticking object fill a facts row that has none.
                    for (String key : new String[] {"rule_summary", "ticking"}) {
                        if (entry.has(key) && !entry.get(key).isJsonNull() && !row.has(key)) {
                            row.add(key, entry.get(key));
                        }
                    }
                    // Ops Scan enrich wins over weak/missing facts labels (e.g. stuck Unknown).
                    if (isWeakFailureKind(row) && !isWeakFailureKind(entry)) {
                        overlayCrashEnrich(row, entry);
                        // The overlay changed the kind, so the words and plan made for the old kind are stale.
                        dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(row);
                        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(row);
                        row.remove("fix_plan");
                    } else if (isWeakDisplayLabel(row) && entry.has("display_label")
                            && !entry.get("display_label").isJsonNull()
                            && !entry.get("display_label").getAsString().isBlank()) {
                        row.add("display_label", entry.get("display_label"));
                    }
                }
                out.add(row);
            }
            // Include ops-only crashes not present in facts (continuous enrich of newer files).
            for (Map.Entry<String, JsonObject> e : entryByBare.entrySet()) {
                if (!seen.contains(e.getKey())) {
                    out.add(e.getValue().deepCopy());
                }
            }
            return timeFromMtime(ruleIdOnly(out));
        }

        if (entries != null) {
            for (JsonElement el : entries) {
                if (el.isJsonObject()) {
                    out.add(LegacyKindMap.mapRow(el.getAsJsonObject()).deepCopy());
                }
            }
        }
        return timeFromMtime(ruleIdOnly(out));
    }

    /**
     * A crash row from the ops scan has the file's mtime and no {@code time}. The page and the group's
     * {@code last_at} read {@code time}, so a row with only an mtime gets it as ISO-8601 UTC. A time the row
     * already has (the report header time) is kept. The rows are copies.
     */
    private static JsonArray timeFromMtime(JsonArray rows) {
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            boolean hasTime = row.has("time") && !row.get("time").isJsonNull()
                    && !row.get("time").getAsString().isBlank();
            if (hasTime || !row.has("mtime") || row.get("mtime").isJsonNull()) {
                continue;
            }
            try {
                long mtime = row.get("mtime").getAsLong();
                if (mtime > dev.mcstatus.watchtower.core.util.TimeParse.MILLIS_FLOOR) {
                    mtime /= 1000L; // a millisecond value, not seconds
                }
                if (mtime > 0) {
                    row.addProperty("time", Instant.ofEpochSecond(mtime).toString());
                }
            } catch (RuntimeException ignored) {
                // A bad mtime leaves the row without a time.
            }
        }
        return rows;
    }

    /**
     * Rows saved before R10 hold the rule id under {@code matched_rule_id}. The route sends one key only: the
     * old id moves to {@code rule_id} when the row has none, and the old key is dropped. The rows are copies,
     * so the saved input is not changed.
     */
    private static JsonArray ruleIdOnly(JsonArray rows) {
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (!row.has("matched_rule_id")) {
                continue;
            }
            JsonElement old = row.remove("matched_rule_id");
            boolean hasRuleId = row.has("rule_id") && !row.get("rule_id").isJsonNull()
                    && !row.get("rule_id").getAsString().isBlank();
            if (!hasRuleId && old != null && !old.isJsonNull() && !old.getAsString().isBlank()) {
                row.add("rule_id", old);
            }
        }
        return rows;
    }

    private static boolean isWeakFailureKind(JsonObject row) {
        if (row == null || !row.has("failure_kind") || row.get("failure_kind").isJsonNull()) {
            return true;
        }
        String kind = row.get("failure_kind").getAsString();
        return kind == null || kind.isBlank() || "unknown".equalsIgnoreCase(kind);
    }

    private static boolean isWeakDisplayLabel(JsonObject row) {
        if (row == null || !row.has("display_label") || row.get("display_label").isJsonNull()) {
            return true;
        }
        String label = row.get("display_label").getAsString();
        if (label == null || label.isBlank()) {
            return true;
        }
        String lower = label.trim().toLowerCase(Locale.ROOT);
        return "unknown".equals(lower) || "watching server".equals(lower);
    }

    private static void overlayCrashEnrich(JsonObject target, JsonObject entry) {
        for (String key : List.of(
                "failure_kind", "primary_mod_id", "stall_mod_id", "suspect_mod_id",
                "exception", "plain_english", "likely_cause", "confidence", "category",
                "display_label", "fix_hints", "manual_review")) {
            if (entry.has(key) && !entry.get(key).isJsonNull()) {
                if (key.equals("fix_hints") && entry.get(key).isJsonArray()
                        && entry.getAsJsonArray(key).size() == 0) {
                    continue;
                }
                if (entry.get(key).isJsonPrimitive() && entry.get(key).getAsString().isBlank()) {
                    continue;
                }
                target.add(key, entry.get(key));
            }
        }
    }

    public static String bareCrashFile(String crashFile) {
        if (crashFile == null) {
            return "";
        }
        if (crashFile.startsWith("crash-reports/")) {
            return crashFile.substring("crash-reports/".length());
        }
        return crashFile;
    }

    /** The 400 for a crash route called without a file: the same JSON error body the other routes send. */
    static void refuseMissingFile(HttpExchange ex) throws IOException {
        ErrorBody.send(ex, 400, "bad_request", RulebookText.say("text.common.crash_file_missing", RulebookText.values()));
    }
}
