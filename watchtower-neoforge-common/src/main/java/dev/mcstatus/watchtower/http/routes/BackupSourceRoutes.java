package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.BackupSourcePoller;
import dev.mcstatus.watchtower.BackupSourceService;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Cloud backup sources (board data 9a). Owner only. The access key and secret key are accepted on PUT and never
 * come back: GET says {@code has_secret}. A check only lists what is stored; WatchTower never writes, copies or
 * restores anything in the bucket.
 */
public final class BackupSourceRoutes {

    private static final String BASE = "/api/backups/sources";

    private BackupSourceRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/backups/sources", Set.of("DELETE", "GET", "PUT"), Access.ROLE_OWNER, null,
                        RequestBodies.JSON, Upload.JSON, false, true, true, true, BackupSourceRoutes::handleSources),
                new Route("/api/backups/sources/check", Set.of("POST"), Access.ROLE_OWNER, null, 0, Upload.NONE,
                        false, true, true, true, BackupSourceRoutes::handleCheck));
    }

    private static void handleSources(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        String path = ex.getRequestURI().getPath();
        switch (ex.getRequestMethod().toUpperCase(java.util.Locale.ROOT)) {
            case "GET" -> {
                if (!BASE.equals(path)) {
                    ErrorBody.send(ex, 404, "not_found", "Not found");
                    return;
                }
                sendView(ex, server);
            }
            case "PUT" -> {
                if (!BASE.equals(path)) {
                    ErrorBody.send(ex, 404, "not_found", "Not found");
                    return;
                }
                put(req, server);
            }
            default -> delete(ex, server, path);
        }
    }

    private static void sendView(HttpExchange ex, ServerContext server) throws IOException {
        BackupSourceStore store = new BackupSourceStore(WatchtowerPaths.statePath(server));
        JsonObject view = BackupSourceService.view(
                WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh(), store.read());
        DashboardHttpServer.sendJson(ex, 200, view);
    }

    private static void put(Request req, ServerContext server) throws IOException {
        HttpExchange ex = req.exchange();
        JsonObject body = req.json();
        try {
            BackupSourceService.apply(WatchtowerPaths.confPath(server), body);
        } catch (BackupSourceService.Refused e) {
            ErrorBody.send(ex, 400, "bad_endpoint", e.getMessage());
            return;
        } catch (IllegalArgumentException e) {
            ErrorBody.send(ex, 400, "bad_value", e.getMessage());
            return;
        }
        BackupSourcePoller.get().refresh();
        sendView(ex, server);
    }

    private static void delete(HttpExchange ex, ServerContext server, String path) throws IOException {
        String id = path.length() > BASE.length() + 1 ? path.substring(BASE.length() + 1) : "";
        if (!BackupSourceService.ID.equals(id)) {
            ErrorBody.send(ex, 404, "not_found", "Not found");
            return;
        }
        BackupSourceService.remove(WatchtowerPaths.confPath(server), WatchtowerPaths.statePath(server));
        BackupSourcePoller.get().refresh();
        dev.mcstatus.watchtower.core.backup.source.BackupCloudCover.clear();
        sendView(ex, server);
    }

    private static void handleCheck(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        JsonObject out = new JsonObject();
        try {
            List<SourceResult> ran = BackupSourcePoller.get().checkNow();
            out.addProperty("ran", !ran.isEmpty());
            JsonArray results = new JsonArray();
            for (SourceResult r : ran) {
                results.add(BackupSourceService.resultJson(r));
            }
            out.add("results", results);
        } catch (IOException e) {
            ModRuntime.logger().warn("Cloud backup check could not save its result: {}", e.toString());
            ErrorBody.send(ex, 500, "check_failed", "The check could not be saved.");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, out);
    }
}
