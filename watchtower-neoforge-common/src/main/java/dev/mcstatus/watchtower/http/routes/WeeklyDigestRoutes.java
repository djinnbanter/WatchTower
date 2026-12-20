package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.WeeklyDigestCache;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

public final class WeeklyDigestRoutes {
    private static final Gson GSON = new GsonBuilder().create();

    private WeeklyDigestRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/weekly-digest", Set.of("GET", "POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.NONE,
                        false, false, true, false, WeeklyDigestRoutes::handleWeeklyDigest));
    }

    private static void handleWeeklyDigest(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String method = ex.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            try {
                JsonObject opsCache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
                if (opsCache.has(OpsCacheSchema.WEEKLY_DIGEST)
                        && opsCache.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()) {
                    DashboardHttpServer.sendJson(ex, 200, opsCache.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST).deepCopy());
                } else {
                    JsonObject empty = new JsonObject();
                    empty.add("history", new JsonArray());
                    DashboardHttpServer.sendJson(ex, 200, empty);
                }
            } catch (IOException e) {
                JsonObject empty = new JsonObject();
                empty.add("history", new JsonArray());
                DashboardHttpServer.sendJson(ex, 200, empty);
            }
            return;
        }
        try {
            byte[] raw = req.body();
            String body = raw == null ? "" : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            JsonObject json = body != null && !body.isBlank()
                    ? GSON.fromJson(body, JsonObject.class) : new JsonObject();
            String action = json != null && json.has("action") ? json.get("action").getAsString() : "";
            if (!"generate_now".equals(action)) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "unsupported action");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.weeklyDigestEnabled()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("reason", "disabled");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            WeeklyDigestCache.Answer answer = WeeklyDigestCache.generateAnswer(
                    server.serverDirectory().toString(),
                    () -> OpsScanService.buildWeeklyDigest(server, "manual"));
            if (answer.digest() == null) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("reason", "disabled");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("digest", answer.digest());
            out.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Weekly digest generate failed: {}", e.toString());
            ErrorBody.send(ex, 500, "digest_failed", RulebookText.say("text.common.digest_failed", RulebookText.values()));
        }
    }
}
