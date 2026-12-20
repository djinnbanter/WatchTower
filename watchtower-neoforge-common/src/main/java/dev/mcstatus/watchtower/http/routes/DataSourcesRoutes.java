package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.core.live.LiveHistoryFiles;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

public final class DataSourcesRoutes {
    private DataSourcesRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/data-sources", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, DataSourcesRoutes::handleDataSources));
    }

    private static void handleDataSources(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject out = new JsonObject();

        String liveAt = resolveLiveAt(server);
        if (liveAt != null) {
            out.addProperty("live_at", liveAt);
        }

        try {
            JsonObject opsCache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            if (opsCache.has(OpsCacheSchema.UPDATED_AT)) {
                out.addProperty("ops_scan_at", opsCache.get(OpsCacheSchema.UPDATED_AT).getAsString());
            }
            if (opsCache.has(IssuesLiveSchema.ISSUES_LIVE_UPDATED_AT)) {
                out.addProperty("issues_live_at",
                        opsCache.get(IssuesLiveSchema.ISSUES_LIVE_UPDATED_AT).getAsString());
            } else if (opsCache.has(IssuesLiveSchema.ISSUES_LIVE)) {
                out.addProperty("issues_live_at",
                        opsCache.has(OpsCacheSchema.UPDATED_AT)
                                ? opsCache.get(OpsCacheSchema.UPDATED_AT).getAsString() : "");
            }
            if (opsCache.has(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT)) {
                out.addProperty("support_compose_at",
                        opsCache.get(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT).getAsString());
            }
        } catch (IOException ignored) {
        }

        try {
            Path reportDir = WatchtowerPaths.reportDir(server);
            ReportRef latest = DashboardHttpServer.latestReportRef(reportDir);
            if (latest != null) {
                out.addProperty("full_report_at",
                        Instant.ofEpochMilli(latest.modifiedAtMs()).toString());
            }
        } catch (IOException ignored) {
        }

        WatchtowerScheduler scheduler = ModRuntime.requireScheduler();
        out.addProperty("next_scheduled_minutes", scheduler.minutesUntilNextReport());

        ReportConfig config = ModReportConfig.forServer(server);
        out.addProperty("ops_log_scan_sec", config.opsLogScanSec());
        out.addProperty("ops_poll_sec", config.opsPollSec());

        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static String resolveLiveAt(ServerContext server) {
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            if (live.has("latest") && live.get("latest").isJsonObject()) {
                JsonObject latest = live.getAsJsonObject("latest");
                if (latest.has("polled_at") && !latest.get("polled_at").isJsonNull()) {
                    return latest.get("polled_at").getAsString();
                }
                if (latest.has("time") && !latest.get("time").isJsonNull()) {
                    return latest.get("time").getAsString();
                }
            }
        } catch (Exception ignored) {
        }
        if (server == null) {
            return null;
        }
        try {
            Path livePath = WatchtowerPaths.liveHistoryPath(server);
            if (LiveHistoryFiles.exists(livePath)) {
                return java.time.Instant.ofEpochMilli(LiveHistoryFiles.newestModifiedMillis(livePath)).toString();
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }
}
