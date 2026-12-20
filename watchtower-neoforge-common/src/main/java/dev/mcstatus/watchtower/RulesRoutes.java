package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rules.CrashRuleModels;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import dev.mcstatus.watchtower.runtime.ModRuntime;

/** The JSON behind {@code /api/rules} and {@code /api/rules/get}. */
final class RulesRoutes {

    private RulesRoutes() {
    }

    /** Every pack and rule. */
    static JsonObject listJson(Path serverDir, boolean loadBuiltin) {
        CrashRuleRegistry reg = RulebookRuntime.crashRegistry(serverDir, loadBuiltin);
        JsonObject out = new JsonObject();
        JsonArray packs = new JsonArray();
        for (CrashRuleModels.CrashRulePack pack : reg.packs()) {
            JsonObject p = new JsonObject();
            p.addProperty("id", pack.id());
            p.addProperty("name", pack.name());
            p.addProperty("priority", pack.priority());
            p.addProperty("builtin", pack.builtin());
            p.addProperty("source", pack.sourcePath() != null ? pack.sourcePath() : "");
            JsonArray rules = new JsonArray();
            for (CrashRuleModels.CrashRule rule : pack.rules()) {
                JsonObject r = new JsonObject();
                r.addProperty("id", rule.id());
                r.addProperty("priority", rule.priority());
                if (rule.description() != null) {
                    r.addProperty("description", rule.description());
                }
                rules.add(r);
            }
            p.add("rules", rules);
            packs.add(p);
        }
        out.add("packs", packs);
        JsonArray warnings = new JsonArray();
        for (String w : reg.warnings()) {
            warnings.add(w);
        }
        out.add("warnings", warnings);
        return out;
    }

    /** One rule's detail, or null when no rule has that id. */
    static JsonObject getJson(Path serverDir, boolean loadBuiltin, String id) {
        CrashRuleRegistry reg = RulebookRuntime.crashRegistry(serverDir, loadBuiltin);
        String packId = null;
        String ruleId = id.trim();
        if (ruleId.contains("/")) {
            int slash = ruleId.indexOf('/');
            packId = ruleId.substring(0, slash);
            ruleId = ruleId.substring(slash + 1);
        }
        CrashRuleRegistry.ResolvedRule rr = reg.findRule(packId, ruleId);
        if (rr == null) {
            return null;
        }
        JsonObject out = new JsonObject();
        out.addProperty("pack_id", rr.pack().id());
        out.addProperty("pack_name", rr.pack().name());
        out.addProperty("builtin", rr.pack().builtin());
        out.addProperty("rule_id", rr.rule().id());
        out.addProperty("priority", rr.rule().priority());
        if (rr.rule().description() != null) {
            out.addProperty("description", rr.rule().description());
        }
        if (rr.rule().emit() != null) {
            JsonObject emit = new JsonObject();
            CrashRuleModels.EmitSpec e = rr.rule().emit();
            if (e.failureKind() != null) {
                emit.addProperty("failure_kind", e.failureKind());
            }
            if (e.primaryModId() != null) {
                emit.addProperty("primary_mod_id", e.primaryModId());
            }
            if (e.confidence() != null) {
                emit.addProperty("confidence", e.confidence());
            }
            if (e.issueId() != null) {
                emit.addProperty("issue_id", e.issueId());
            }
            emit.addProperty("override", e.override());
            JsonArray hints = new JsonArray();
            for (String h : e.fixHints()) {
                hints.add(h);
            }
            emit.add("fix_hints", hints);
            out.add("emit", emit);
        }
        return out;
    }

    static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/rules", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, RulesRoutes::handleList),
                new Route("/api/rules/get", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, RulesRoutes::handleGet));
    }

    private static void handleList(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        ServerContext serverContext = req.server();
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject out = listJson(serverContext.serverDirectory().toAbsolutePath(),
                    config.crashRuleBuiltin());
            DashboardHttpServer.sendJson(req.exchange(), 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Rules list failed: {}", e.toString());
            ErrorBody.send(req.exchange(), 500, "rules_load_failed", RulebookText.say("text.common.rules_load_failed", RulebookText.values()));
        }
    }

    private static void handleGet(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        ServerContext serverContext = req.server();
        String id = req.query().get("id");
        if (id == null || id.isBlank()) {
            DashboardHttpServer.send(req.exchange(), 400, "text/plain", "id required (rule id or packId/ruleId)");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject out = getJson(serverContext.serverDirectory().toAbsolutePath(),
                    config.crashRuleBuiltin(), id);
            if (out == null) {
                DashboardHttpServer.send(req.exchange(), 404, "text/plain", "Rule not found");
                return;
            }
            DashboardHttpServer.sendJson(req.exchange(), 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Rule read failed: {}", e.toString());
            ErrorBody.send(req.exchange(), 500, "rules_get_failed", RulebookText.say("text.common.rules_get_failed", RulebookText.values()));
        }
    }
}
