package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.core.fs.BrowseRoots;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.runtime.ModRuntime;

public final class FsRoutes {
    private FsRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/fs/roots", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, FsRoutes::handleFsRoots),
                new Route("/api/fs/list", Set.of("GET"), Access.ROLE_ADMIN, null, 0, Upload.NONE,
                        false, false, true, false, FsRoutes::handleFsList));
    }

    private static void handleFsRoots(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        if (req.server() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            DashboardHttpServer.sendJson(ex, 200, browseRoots(req, ex).rootsPayload());
        } catch (Exception e) {
            ModRuntime.logger().warn("Folder browse failed: {}", e.toString());
            ErrorBody.send(ex, 500, "browse_failed", RulebookText.say("text.common.browse_failed", RulebookText.values()));
        }
    }

    private static void handleFsList(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        if (req.server() == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String path = req.query().get("path");
        if (path == null || path.isBlank()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing path parameter");
            return;
        }
        try {
            DashboardHttpServer.sendJson(ex, 200, browseRoots(req, ex).list(path));
        } catch (IOException e) {
            JsonObject err = new JsonObject();
            err.addProperty("error", e.getMessage() != null ? e.getMessage() : "list failed");
            DashboardHttpServer.sendJson(ex, 400, err);
        }
    }

    private static BrowseRoots browseRoots(Request req, HttpExchange ex) {
        DashboardHttpServer host = DashboardHttpServer.hosting(ex);
        if (host == null) {
            return BrowseRoots.serverFolderOnly(req.server().serverDirectory().toAbsolutePath().toString());
        }
        return host.browseRootsFor(req.server());
    }
}
