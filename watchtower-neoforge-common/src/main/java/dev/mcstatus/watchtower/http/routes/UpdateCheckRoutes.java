package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.UpdateCheckCache;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.update.ReleaseVersionChecker;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;

public final class UpdateCheckRoutes {
    private UpdateCheckRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/update/check", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, UpdateCheckRoutes::handleUpdateCheck));
    }

    private static void handleUpdateCheck(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        boolean enabled = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh()
                .bool(ConfKeys.UPDATE_CHECK);
        String version = server.modVersion();
        if (!enabled) {
            JsonObject body = ReleaseVersionChecker.check(version, false);
            body.addProperty("refreshing", false);
            DashboardHttpServer.sendJson(ex, 200, body);
            return;
        }
        try {
            UpdateCheckCache.Answer answer = UpdateCheckCache.get(
                    server.serverDirectory().toString(),
                    version,
                    () -> ReleaseVersionChecker.check(version, true));
            JsonObject body = answer.body();
            body.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, body);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
