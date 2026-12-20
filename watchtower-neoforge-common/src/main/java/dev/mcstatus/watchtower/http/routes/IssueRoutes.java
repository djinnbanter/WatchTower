package dev.mcstatus.watchtower.http.routes;

import java.util.Locale;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardAudit;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice;
import dev.mcstatus.watchtower.core.ops.IssueListBuilder;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.IssueAckState;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.CrashReviewState;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.update.ReleaseVersionChecker;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class IssueRoutes {
    private static final System.Logger LOG = System.getLogger(IssueRoutes.class.getName());

    private static final Gson GSON = new GsonBuilder().create();
    /** The inbox id of the one-time Internet use notice. */
    static final String INTERNET_USE_NOTICE_ID = "internet-use";

    private IssueRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/issues/peek", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IssueRoutes::handleIssuesPeek),
                new Route("/api/issues/acks", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IssueRoutes::handleIssueAcks),
                new Route("/api/issues/ack", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, IssueRoutes::handleIssueAck),
                new Route("/api/issues/acknowledge-all", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, IssueRoutes::handleIssueAckAll),
                new Route("/api/issues/suppressions", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IssueRoutes::handleIssueSuppressions),
                new Route("/api/issues/suppress", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.NONE,
                        true, true, true, false, IssueRoutes::handleIssueSuppress),
                new Route("/api/issues/unsuppress", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.NONE,
                        true, true, true, false, IssueRoutes::handleIssueUnsuppress),
                new Route("/api/inbox", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IssueRoutes::handleInboxGet),
                new Route("/api/inbox/dismiss", Set.of("POST"), Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, IssueRoutes::handleInboxDismiss));
    }

    private static void handleIssuesPeek(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject opsCache = StorageHandles.opsStoreForServer(serverContext.serverDirectory()).readDocument();
        boolean staleReport = ModRuntime.requireState().getLastReportFinished().isEmpty();
        DashboardHttpServer.sendJson(ex, 200,
                issuesPeekBody(opsCache, staleReport, StatusLimits.of(RulebookRuntime.limits()), Instant.now()));
    }

    /** The /api/issues/peek answer. The status block is the stored one, or one worked out now for an old cache (R46). */
    static JsonObject issuesPeekBody(JsonObject opsCache, boolean staleReport, StatusLimits limits, Instant now) {
        JsonObject out = new JsonObject();
        out.addProperty("source", "ops_cache");
        out.add("lag_issues", blockEntries(opsCache, OpsCacheSchema.LAG_ISSUES, OpsCacheSchema.LAG_ISSUES_ENTRIES));
        out.add("mod_issues", blockEntries(opsCache, OpsCacheSchema.MOD_ISSUES, OpsCacheSchema.MOD_ISSUES_ENTRIES));
        try {
            if (opsCache.has(OpsCacheSchema.LOG_STALE)) {
                JsonObject ls = opsCache.getAsJsonObject(OpsCacheSchema.LOG_STALE);
                if (ls.has("active") && ls.get("active").getAsBoolean()
                        && !dev.mcstatus.watchtower.core.ops.LogStaleEvaluator.emptyServer(ls)) {
                    JsonObject entry = ls.deepCopy();
                    entry.addProperty("id", "issue.log.stale");
                    entry.addProperty("title",
                            RulebookText.say("text.issue.list.log_stale_title", RulebookText.values()));
                    entry.addProperty("severity", "warning");
                    if (ls.has("gap_minutes")) {
                        double gap = ls.get("gap_minutes").getAsDouble();
                        entry.addProperty("narrative", RulebookText.say("text.issue.list.log_stale_gap",
                                RulebookText.values("minutes", Math.round(gap))));
                    }
                    out.add("log_stale", entry);
                }
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "ops cache block {0} is malformed and was skipped: {1}", OpsCacheSchema.LOG_STALE, e.toString());
        }
        out.addProperty("stale_report", staleReport);
        out.add("status", StatusStamp.readOrCompute(opsCache, null, limits, now));
        return out;
    }

    /** The entries of one ops-cache block. A block that is not the expected shape is skipped and logged. */
    private static JsonArray blockEntries(JsonObject opsCache, String blockName, String entriesName) {
        JsonArray out = new JsonArray();
        try {
            if (opsCache.has(blockName)) {
                JsonObject block = opsCache.getAsJsonObject(blockName);
                if (block.has(entriesName)) {
                    for (JsonElement el : block.getAsJsonArray(entriesName)) {
                        out.add(el.deepCopy());
                    }
                }
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "ops cache block {0} is malformed and was skipped: {1}", blockName, e.toString());
            return new JsonArray();
        }
        return out;
    }

    private static void handleIssueAcks(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject acks = StateManager.getAcknowledgedIssues(WatchtowerPaths.statePath(serverContext));
        JsonObject out = new JsonObject();
        out.add("acknowledged_issues", acks);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleIssueAck(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        String id = json.has("id") && !json.get("id").isJsonNull()
                ? json.get("id").getAsString() : null;
        if (id == null || id.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing id");
            return;
        }
        boolean reviewed = !json.has("reviewed") || json.get("reviewed").getAsBoolean();
        Path statePath = WatchtowerPaths.statePath(serverContext);
        IssueAckState.AckMeta meta = null;
        if (reviewed) {
            JsonObject opsCache = readOpsQuietly(serverContext);
            JsonArray issuesList = issuesListFor(opsCache);
            meta = resolveAckMeta(opsCache, issuesList, id, json);
            StateManager.acknowledgeIssue(
                    statePath, id, Instant.now(), DashboardAuthHttp.actorOf(ex),
                    meta.title(), meta.severity(), meta.evidence());
        } else {
            StateManager.unacknowledgeIssue(statePath, id);
        }
        DashboardAudit.record(reviewed ? "issue_acked" : "issue_unacked",
                req.session(), id, null, DashboardAuthHttp.clientIp(ex));
        syncIssuesLiveAck(serverContext, id, reviewed, meta);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("acknowledged_issues", StateManager.getAcknowledgedIssues(statePath));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void syncIssuesLiveAck(
            ServerContext serverContext, String id, boolean reviewed, IssueAckState.AckMeta meta) {
        if (serverContext == null || id == null || id.isBlank()) {
            return;
        }
        try {
            var store = StorageHandles.opsStoreForServer(serverContext.serverDirectory());
            if (meta != null && (meta.title() != null || meta.severity() != null || meta.evidence() != null)) {
                OpsCacheWriter.applyIssueReview(
                        store, id, reviewed, meta.title(), meta.severity(), meta.evidence());
            } else {
                OpsCacheWriter.applyIssueReview(store, id, reviewed);
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("issues_live ack sync failed: {}", e.toString());
        }
    }

    private static void handleIssueAckAll(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        List<String> ids = new ArrayList<>();
        if (json.has("ids") && json.get("ids").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("ids")) {
                if (el != null && el.isJsonPrimitive()) {
                    String id = el.getAsString();
                    if (id != null && !id.isBlank()) {
                        ids.add(id.trim());
                    }
                }
            }
        }
        Map<String, JsonObject> requestItems = new LinkedHashMap<>();
        if (json.has("items") && json.get("items").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("items")) {
                if (el != null && el.isJsonObject()) {
                    JsonObject item = el.getAsJsonObject();
                    String itemId = nonBlankStr(item, "id");
                    if (itemId != null) {
                        requestItems.put(itemId, item);
                    }
                }
            }
        }
        JsonObject opsCache = readOpsQuietly(serverContext);
        JsonArray issuesList = issuesListFor(opsCache);
        Map<String, IssueAckState.AckMeta> metaById = new LinkedHashMap<>();
        for (String id : ids) {
            metaById.put(id, resolveAckMeta(opsCache, issuesList, id, requestItems.get(id)));
        }
        Path statePath = WatchtowerPaths.statePath(serverContext);
        int acknowledged = StateManager.acknowledgeAllIssues(
                statePath, ids, Instant.now(), DashboardAuthHttp.actorOf(ex), metaById);
        DashboardAudit.record("issue_acked", req.session(),
                null, acknowledged + " issues", DashboardAuthHttp.clientIp(ex));
        for (String id : ids) {
            syncIssuesLiveAck(serverContext, id, true, metaById.get(id));
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("acknowledged", acknowledged);
        out.add("acknowledged_issues", StateManager.getAcknowledgedIssues(statePath));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleIssueSuppressions(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            IssueSuppressionStore store = IssueSuppressionStore.load(
                    WatchtowerPaths.statePath(serverContext),
                    config.issueSuppressions(),
                    config.issueSuppressionRegex());
            DashboardHttpServer.sendJson(ex, 200, store.snapshot());
        } catch (Exception e) {
            ModRuntime.logger().warn("Issue suppressions read failed: {}", e.toString());
            ErrorBody.send(ex, 500, "suppressions_read_failed",
                    RulebookText.say("text.common.suppressions_read_failed", RulebookText.values()));
        }
    }

    private static void handleIssueSuppress(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        byte[] raw = req.body();
        String body = new String(raw, StandardCharsets.UTF_8);
        JsonObject json = body != null && !body.isBlank()
                ? GSON.fromJson(body, JsonObject.class) : new JsonObject();
        String issueId = json.has("issue_id") && !json.get("issue_id").isJsonNull()
                ? json.get("issue_id").getAsString() : null;
        if (issueId == null || issueId.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "issue_id required");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            Path statePath = WatchtowerPaths.statePath(serverContext);
            ConditionSuppress.suppress(
                    StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                    statePath,
                    config.issueSuppressions(),
                    config.issueSuppressionRegex(),
                    issueId.trim(),
                    DashboardAuthHttp.actorOf(ex));
            DashboardAudit.record("issue_suppressed", req.session(),
                    issueId.trim(), null, DashboardAuthHttp.clientIp(ex));
            IssueSuppressionStore store = IssueSuppressionStore.load(
                    statePath, config.issueSuppressions(), config.issueSuppressionRegex());
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("suppressions", store.snapshot());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Issue suppress failed: {}", e.toString());
            ErrorBody.send(ex, 500, "suppress_failed",
                    RulebookText.say("text.common.suppress_failed", RulebookText.values()));
        }
    }

    private static void handleIssueUnsuppress(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        byte[] raw = req.body();
        String body = new String(raw, StandardCharsets.UTF_8);
        JsonObject json = body != null && !body.isBlank()
                ? GSON.fromJson(body, JsonObject.class) : new JsonObject();
        String issueId = json.has("issue_id") && !json.get("issue_id").isJsonNull()
                ? json.get("issue_id").getAsString() : null;
        if (issueId == null || issueId.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "issue_id required");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            Path statePath = WatchtowerPaths.statePath(serverContext);
            boolean removed = ConditionSuppress.unsuppress(
                    StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                    statePath,
                    config.issueSuppressions(),
                    config.issueSuppressionRegex(),
                    issueId.trim());
            DashboardAudit.record("issue_unsuppressed", req.session(),
                    issueId.trim(), null, DashboardAuthHttp.clientIp(ex));
            IssueSuppressionStore store = IssueSuppressionStore.load(
                    statePath, config.issueSuppressions(), config.issueSuppressionRegex());
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("removed", removed);
            out.add("suppressions", store.snapshot());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Issue unsuppress failed: {}", e.toString());
            ErrorBody.send(ex, 500, "unsuppress_failed",
                    RulebookText.say("text.common.unsuppress_failed", RulebookText.values()));
        }
    }

    private static void handleInboxGet(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path statePath = WatchtowerPaths.statePath(serverContext);
        JsonObject dismissals = StateManager.getInboxDismissals(statePath);
        JsonObject grouped = DashboardHttpServer.buildGroupedCrashesResponse(serverContext);
        JsonArray items = new JsonArray();

        if (grouped.has("groups") && grouped.get("groups").isJsonArray()) {
            for (JsonElement gel : grouped.getAsJsonArray("groups")) {
                JsonObject group = gel.getAsJsonObject();
                int unreviewed = group.has("unreviewed") ? group.get("unreviewed").getAsInt() : 0;
                if (unreviewed <= 0) {
                    continue;
                }
                String fp = group.has("fingerprint") ? group.get("fingerprint").getAsString() : "";
                String id = "crash:" + fp;
                String label = group.has("label") ? group.get("label").getAsString() : fp;
                int count = group.has("count") ? group.get("count").getAsInt() : unreviewed;
                String body = inboxBodyFromGroup(group);
                String title = label + " (" + count + "×)";
                if (inboxDismissed(statePath, dismissals, id, title, body, "")) {
                    continue;
                }
                String failureKind = group.has("failure_kind") ? group.get("failure_kind").getAsString() : "";
                String severity = failureKind != null && failureKind.startsWith("watchdog")
                        ? "critical" : "warning";
                JsonObject item = new JsonObject();
                item.addProperty("id", id);
                item.addProperty("kind", "crash_group");
                item.addProperty("title", title);
                item.addProperty("body", body);
                item.addProperty("severity", severity);
                item.addProperty("href", "?tab=crashes&group=" + URLEncoder.encode(fp, StandardCharsets.UTF_8));
                if (group.has("last_at") && !group.get("last_at").isJsonNull()) {
                    item.addProperty("created_at", group.get("last_at").getAsString());
                }
                JsonObject meta = new JsonObject();
                meta.addProperty("fingerprint", fp);
                meta.addProperty("count", count);
                meta.addProperty("unreviewed", unreviewed);
                item.add("meta", meta);
                items.add(item);
            }
        }

        // R52 T7a: the once-only notice that three internet calls are now off. Dismissing it clears the flag.
        try {
            List<String> offCalls = OutboundUpgradeNotice.pending(statePath);
            if (!offCalls.isEmpty()) {
                JsonObject item = new JsonObject();
                item.addProperty("id", INTERNET_USE_NOTICE_ID);
                item.addProperty("kind", "internet_use");
                item.addProperty("title", OutboundUpgradeNotice.title());
                item.addProperty("body", OutboundUpgradeNotice.body(offCalls));
                item.addProperty("severity", "info");
                item.addProperty("href", "?tab=settings&panel=internet");
                JsonObject meta = new JsonObject();
                JsonArray names = new JsonArray();
                offCalls.forEach(names::add);
                meta.add("calls", names);
                item.add("meta", meta);
                items.add(item);
            }
        } catch (Exception ignored) {
        }

        try {
            boolean enabled = WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).currentFresh()
                    .bool(ConfKeys.UPDATE_CHECK);
            String version = serverContext.modVersion();
            JsonObject check = ReleaseVersionChecker.check(version, enabled);
            if (check.has("update_available") && check.get("update_available").getAsBoolean()) {
                String latest = check.has("latest_version")
                        ? check.get("latest_version").getAsString() : "newer";
                String title = "WatchTower update available";
                String body = "Version " + latest + " is newer than " + version + ".";
                if (!inboxDismissed(statePath, dismissals, "update", title, body, latest)) {
                    JsonObject item = new JsonObject();
                    item.addProperty("id", "update");
                    item.addProperty("kind", "update_check");
                    item.addProperty("title", title);
                    item.addProperty("body", body);
                    item.addProperty("severity", "warning");
                    String href = check.has("modrinth_url")
                            ? check.get("modrinth_url").getAsString()
                            : "?tab=settings";
                    item.addProperty("href", href);
                    if (check.has("published_at") && !check.get("published_at").isJsonNull()) {
                        item.addProperty("created_at", check.get("published_at").getAsString());
                    }
                    JsonObject meta = new JsonObject();
                    meta.addProperty("current", version);
                    meta.addProperty("latest_version", latest);
                    item.add("meta", meta);
                    items.add(item);
                }
            }
        } catch (Exception ignored) {
        }

        // Modrinth compatible-update nudges from live ops-cache (modrinth_scan.updates)
        if (items.size() < 20) {
            try {
                JsonArray updates = liveModrinthUpdates(serverContext);
                if (updates != null) {
                    int added = 0;
                    for (JsonElement el : updates) {
                        if (added >= 5 || !el.isJsonObject()) {
                            break;
                        }
                        JsonObject upd = el.getAsJsonObject();
                        String modId = upd.has("mod_id") ? upd.get("mod_id").getAsString() : null;
                        if (modId == null || modId.isBlank()) {
                            continue;
                        }
                        String id = "mod_update:" + modId;
                        InboxText text = modUpdateInboxText(upd, modId);
                        if (inboxDismissed(statePath, dismissals, id, text.title(), text.body(), text.latestVersion())) {
                            continue;
                        }
                        JsonObject item = new JsonObject();
                        item.addProperty("id", id);
                        item.addProperty("kind", "mod_update");
                        item.addProperty("title", text.title());
                        item.addProperty("body", text.body());
                        item.addProperty("severity", "info");
                        String href = upd.has("modrinth_compatible_url")
                                ? upd.get("modrinth_compatible_url").getAsString()
                                : ("?tab=mods&mod=" + URLEncoder.encode(modId, StandardCharsets.UTF_8));
                        item.addProperty("href", href);
                        JsonObject meta = new JsonObject();
                        meta.addProperty("mod_id", modId);
                        if (!text.latestVersion().isEmpty()) {
                            meta.addProperty("latest_compatible", text.latestVersion());
                        }
                        if (upd.has("related_pair") && !upd.get("related_pair").isJsonNull()) {
                            meta.addProperty("related_pair", upd.get("related_pair").getAsString());
                        }
                        item.add("meta", meta);
                        items.add(item);
                        added++;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        JsonObject out = new JsonObject();
        out.add("items", items);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleInboxDismiss(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        String id = json.has("id") && !json.get("id").isJsonNull()
                ? json.get("id").getAsString() : null;
        if (id == null || id.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing id");
            return;
        }
        if (INTERNET_USE_NOTICE_ID.equals(id)) {
            OutboundUpgradeNotice.markShown(WatchtowerPaths.statePath(serverContext));
        }
        InboxText snapshot = inboxText(serverContext, id);
        StateManager.dismissInboxItem(
                WatchtowerPaths.statePath(serverContext),
                id,
                Instant.now(),
                DashboardAuthHttp.actorOf(ex),
                snapshot.title(),
                snapshot.body(),
                snapshot.latestVersion());
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private record InboxText(String title, String body, String latestVersion) {
    }

    private static boolean inboxDismissed(
            Path statePath, JsonObject dismissals, String id, String title, String body, String latestVersion)
            throws IOException {
        if (!dismissals.has(id) || !dismissals.get(id).isJsonObject()) {
            return false;
        }
        JsonObject record = dismissals.getAsJsonObject(id);
        if (CrashReviewState.dismissalHolds(record, Instant.now(), title, body, latestVersion)) {
            return true;
        }
        StateManager.clearInboxItem(statePath, id);
        dismissals.remove(id);
        return false;
    }

    private static InboxText inboxText(ServerContext server, String id) {
        if (INTERNET_USE_NOTICE_ID.equals(id)) {
            return new InboxText(OutboundUpgradeNotice.title(), "", "");
        }
        if ("update".equals(id)) {
            boolean enabled = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh()
                    .bool(ConfKeys.UPDATE_CHECK);
            JsonObject check = ReleaseVersionChecker.check(server.modVersion(), enabled);
            String latest = check.has("latest_version") ? check.get("latest_version").getAsString() : "newer";
            return new InboxText(
                    "WatchTower update available",
                    "Version " + latest + " is newer than " + server.modVersion() + ".",
                    latest);
        }
        if (id.startsWith("mod_update:")) {
            String modId = id.substring("mod_update:".length());
            try {
                JsonArray updates = liveModrinthUpdates(server);
                if (updates != null) {
                    for (JsonElement el : updates) {
                        if (!el.isJsonObject()) {
                            continue;
                        }
                        JsonObject upd = el.getAsJsonObject();
                        String rowId = upd.has("mod_id") ? upd.get("mod_id").getAsString() : "";
                        if (!modId.equals(rowId)) {
                            continue;
                        }
                        return modUpdateInboxText(upd, modId);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        if (id.startsWith("crash:")) {
            String fp = id.substring("crash:".length());
            try {
                JsonObject grouped = DashboardHttpServer.buildGroupedCrashesResponse(server);
                if (grouped.has("groups") && grouped.get("groups").isJsonArray()) {
                    for (JsonElement gel : grouped.getAsJsonArray("groups")) {
                        JsonObject group = gel.getAsJsonObject();
                        String groupFp = group.has("fingerprint") ? group.get("fingerprint").getAsString() : "";
                        if (!fp.equals(groupFp)) {
                            continue;
                        }
                        String label = group.has("label") ? group.get("label").getAsString() : fp;
                        int unreviewed = group.has("unreviewed") ? group.get("unreviewed").getAsInt() : 0;
                        int count = group.has("count") ? group.get("count").getAsInt() : unreviewed;
                        return new InboxText(label + " (" + count + "×)", inboxBodyFromGroup(group), "");
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return new InboxText("", "", "");
    }

    private static String inboxBodyFromGroup(JsonObject group) {
        if (group.has("members") && group.get("members").isJsonArray()
                && group.getAsJsonArray("members").size() > 0) {
            JsonObject member = group.getAsJsonArray("members").get(0).getAsJsonObject();
            for (String key : List.of("plain_english", "display_label", "summary")) {
                if (member.has(key) && !member.get(key).isJsonNull()) {
                    String v = member.get(key).getAsString();
                    if (v != null && !v.isBlank()) {
                        return v.length() > 200 ? v.substring(0, 197) + "…" : v;
                    }
                }
            }
        }
        if (group.has("label") && !group.get("label").isJsonNull()) {
            return group.get("label").getAsString();
        }
        return "Unreviewed crash group";
    }

    static JsonArray liveModrinthUpdates(ServerContext server) throws IOException {
        if (server == null) {
            return null;
        }
        JsonObject opsCache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
        if (opsCache == null || !opsCache.has(OpsCacheSchema.MODRINTH_SCAN)
                || !opsCache.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            return null;
        }
        JsonObject scan = opsCache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
        return scan.has("updates") && scan.get("updates").isJsonArray()
                ? scan.getAsJsonArray("updates") : null;
    }

    private static InboxText modUpdateInboxText(JsonObject upd, String modId) {
        String titleName = upd.has("title") && !upd.get("title").isJsonNull()
                ? upd.get("title").getAsString() : modId;
        String latest = upd.has("latest_compatible") && !upd.get("latest_compatible").isJsonNull()
                ? upd.get("latest_compatible").getAsString() : "";
        String body = latest.isEmpty()
                ? "A newer loader-compatible build is on Modrinth."
                : "NeoForge-compatible build " + latest + " is newer than the installed jar.";
        return new InboxText(titleName + " update available", body, latest);
    }

    private static JsonObject readOpsQuietly(ServerContext server) {
        if (server == null) {
            return new JsonObject();
        }
        try {
            JsonObject doc = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            return doc != null ? doc : new JsonObject();
        } catch (IOException | RuntimeException e) {
            return new JsonObject();
        }
    }

    static JsonArray issuesListFor(JsonObject opsCache) {
        if (opsCache == null) {
            return new JsonArray();
        }
        if (opsCache.has("issues_list") && opsCache.get("issues_list").isJsonArray()) {
            return opsCache.getAsJsonArray("issues_list");
        }
        List<Rule> issueRules = RulebookHolder.current().current().rules().stream()
                .filter(r -> "issues".equals(r.showsOn()))
                .toList();
        JsonObject peek = issuesPeekBody(opsCache, true, StatusLimits.of(RulebookRuntime.limits()), Instant.now());
        return IssueListBuilder.build(opsCache, peek, issueRules);
    }

    static IssueAckState.AckMeta resolveAckMeta(
            JsonObject opsCache,
            JsonArray issuesList,
            String id,
            JsonObject requestOverrides) {
        String title = nonBlankStr(requestOverrides, "title");
        String severity = nonBlankStr(requestOverrides, "severity");
        String evidence = nonBlankStr(requestOverrides, "evidence");
        if (title != null && severity != null && evidence != null) {
            return new IssueAckState.AckMeta(title, severity, evidence);
        }
        String canonical = IssuesLiveStore.canonicalIssueKey(id);
        JsonObject listRow = findIssueListRow(issuesList, id, canonical);
        if (listRow != null) {
            title = coalesce(title, nonBlankStr(listRow, "title"), nonBlankStr(listRow, "summary"));
            severity = coalesce(severity, nonBlankStr(listRow, "severity"));
            evidence = coalesce(evidence, firstStringElement(listRow.get("evidence_refs")),
                    nonBlankStr(listRow, "sample"), nonBlankStr(listRow, "detail"), nonBlankStr(listRow, "summary"));
        }
        if (opsCache != null) {
            for (IssuesLiveRecord r : IssuesLiveStore.readAll(opsCache)) {
                if (r.id().equalsIgnoreCase(canonical) || r.key().equalsIgnoreCase(canonical)) {
                    title = coalesce(title, blankToNull(r.message()));
                    severity = coalesce(severity, blankToNull(r.severity()));
                    if (evidence == null && !r.evidenceRefs().isEmpty()) {
                        evidence = blankToNull(r.evidenceRefs().get(0));
                    }
                    break;
                }
            }
            if (id.startsWith("mod:")) {
                String modId = id.substring(4);
                for (JsonElement el : blockEntries(opsCache, OpsCacheSchema.MOD_ISSUES, OpsCacheSchema.MOD_ISSUES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject m = el.getAsJsonObject();
                    String rowMod = coalesce(nonBlankStr(m, "mod_id"), nonBlankStr(m, "id"));
                    if (modId.equals(rowMod)) {
                        title = coalesce(title, nonBlankStr(m, "title"));
                        severity = coalesce(severity, nonBlankStr(m, "severity"));
                        evidence = coalesce(evidence, nonBlankStr(m, "sample_line"), nonBlankStr(m, "narrative"));
                        break;
                    }
                }
            } else if (id.startsWith("lag:")) {
                String lagId = id.substring(4);
                for (JsonElement el : blockEntries(opsCache, OpsCacheSchema.LAG_ISSUES, OpsCacheSchema.LAG_ISSUES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject l = el.getAsJsonObject();
                    String rowId = coalesce(nonBlankStr(l, "incident_id"), nonBlankStr(l, "id"));
                    if (lagId.equals(rowId)) {
                        title = coalesce(title, nonBlankStr(l, "title"));
                        severity = coalesce(severity, nonBlankStr(l, "severity"));
                        evidence = coalesce(evidence, nonBlankStr(l, "narrative"), firstStringElement(l.get("hints")));
                        break;
                    }
                }
            } else if (id.startsWith("crash:") && opsCache.has(OpsCacheSchema.CRASHES)
                    && opsCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
                JsonObject crashes = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
                JsonObject latest = crashes.has("latest_unreviewed") && crashes.get("latest_unreviewed").isJsonObject()
                        ? crashes.getAsJsonObject("latest_unreviewed")
                        : crashes.has(OpsCacheSchema.CRASHES_LATEST) && crashes.get(OpsCacheSchema.CRASHES_LATEST).isJsonObject()
                        ? crashes.getAsJsonObject(OpsCacheSchema.CRASHES_LATEST) : null;
                if (latest != null) {
                    title = coalesce(title, nonBlankStr(latest, OpsCacheSchema.ENTRY_DISPLAY_LABEL));
                    severity = coalesce(severity, "critical");
                    evidence = coalesce(evidence, nonBlankStr(latest, "plain_english"),
                            nonBlankStr(latest, "exception"), nonBlankStr(latest, OpsCacheSchema.ENTRY_FILE));
                }
            }
        }
        return new IssueAckState.AckMeta(title, severity, evidence);
    }

    private static JsonObject findIssueListRow(JsonArray issuesList, String id, String canonical) {
        if (issuesList == null) {
            return null;
        }
        for (JsonElement el : issuesList) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String key = nonBlankStr(row, "key");
            String issueId = nonBlankStr(row, "issue_id");
            if ((key != null && (key.equals(id) || key.equalsIgnoreCase(canonical)))
                    || (issueId != null && issueId.equalsIgnoreCase(canonical))) {
                return row;
            }
        }
        return null;
    }

    private static String nonBlankStr(JsonObject obj, String key) {
        if (obj == null || key == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return null;
        }
        return blankToNull(obj.get(key).getAsString());
    }

    private static String firstStringElement(JsonElement el) {
        if (el == null || !el.isJsonArray()) {
            return null;
        }
        for (JsonElement item : el.getAsJsonArray()) {
            if (item != null && item.isJsonPrimitive()) {
                String v = blankToNull(item.getAsString());
                if (v != null) {
                    return v;
                }
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String coalesce(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
