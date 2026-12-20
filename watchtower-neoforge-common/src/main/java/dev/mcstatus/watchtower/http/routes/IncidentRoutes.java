package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.incident.IncidentReader;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;

public final class IncidentRoutes {
    private static final Gson GSON = new GsonBuilder().create();

    private IncidentRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/incidents", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IncidentRoutes::handleIncidents),
                new Route("/api/incidents/get", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, IncidentRoutes::handleIncidentGet),
                new Route("/api/incidents/pin", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.NONE,
                        false, false, true, false, IncidentRoutes::handleIncidentPin));
    }

    private static void handleIncidents(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject out = new JsonObject();
        out.add("incidents", IncidentReader.toJsonArray(
                StorageHandles.incidentStore(WatchtowerPaths.incidentsDir(server)).listSummaries(50)));
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    private static void handleIncidentGet(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String id = req.query().get("id");
        JsonObject incident = StorageHandles.incidentStore(WatchtowerPaths.incidentsDir(server)).load(id);
        if (incident == null) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Incident not found");
            return;
        }
        DashboardHttpServer.sendJson(ex, 200, incident);
    }

    private static void handleIncidentPin(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        String note = null;
        try {
            byte[] raw = req.body();
            String body = raw == null ? "" : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            if (!body.isBlank()) {
                JsonObject json = GSON.fromJson(body, JsonObject.class);
                if (json.has("note") && !json.get("note").isJsonNull()) {
                    note = json.get("note").getAsString();
                }
            }
        } catch (Exception ignored) {
        }
        OpsScanService.IncidentInputs inputs;
        try {
            inputs = OpsScanService.captureIncidentInputsOnServerThread(server, java.time.Duration.ofSeconds(2));
        } catch (java.util.concurrent.TimeoutException busy) {
            ErrorBody.send(ex, 503, "server_busy",
                    RulebookText.say("text.common.pin_server_busy", RulebookText.values()));
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            ErrorBody.send(ex, 503, "server_busy",
                    RulebookText.say("text.common.pin_server_busy", RulebookText.values()));
            return;
        }
        JsonObject incident = OpsScanService.buildManualIncident(server, note, "manual", inputs);
        OpsScanService.writeIncident(server, incident);
        JsonObject out = new JsonObject();
        out.addProperty("id", incident.get("id").getAsString());
        out.add("incident", incident);
        DashboardHttpServer.sendJson(ex, 200, out);
    }
}
