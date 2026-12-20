package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonElement;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.InitialDiscoveryRunner;
import dev.mcstatus.watchtower.SetupWizardStore;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class OnboardingRoutes {
    private OnboardingRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/onboarding/audit", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OnboardingRoutes::handleOnboardingAudit),
                new Route("/api/onboarding/discovery/start", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OnboardingRoutes::handleDiscoveryStart),
                new Route("/api/onboarding/discovery/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, OnboardingRoutes::handleDiscoveryStatus),
                new Route("/api/onboarding/wizard", Set.of("GET", "POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.JSON,
                        false, false, true, true, OnboardingRoutes::handleWizard));
    }

    private static void handleOnboardingAudit(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        // Alias: kick Initial discovery (wizard uses /discovery/* for progress).
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginDiscovery()) {
            JsonObject busy = new JsonObject();
            busy.addProperty("phase", "discovery");
            busy.addProperty("status", "already_running");
            busy.addProperty("running", true);
            DashboardHttpServer.sendJson(ex, 409, busy);
            return;
        }
        if (!state.handOff(InitialDiscoveryRunner.JOB, () -> InitialDiscoveryRunner.continueAfterBegin(
                        server, state, msg -> ModRuntime.logger().info("[Watchtower] {}", msg)),
                () -> state.finishDiscovery(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject out = new JsonObject();
        out.addProperty("phase", "discovery");
        out.addProperty("status", "started");
        out.addProperty("running", true);
        out.addProperty("message",
                "Initial deep audit started — poll GET /api/onboarding/discovery/status");
        DashboardHttpServer.sendJson(ex, 202, out);
    }

    private static void handleDiscoveryStart(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        WatchtowerRuntimeState state = ModRuntime.requireState();
        if (!state.tryBeginDiscovery()) {
            JsonObject busy = new JsonObject();
            busy.addProperty("status", "already_running");
            busy.addProperty("running", true);
            DashboardHttpServer.sendJson(ex, 409, busy);
            return;
        }
        if (!state.handOff(InitialDiscoveryRunner.JOB, () -> InitialDiscoveryRunner.continueAfterBegin(
                        server, state, msg -> ModRuntime.logger().info("[Watchtower] {}", msg)),
                () -> state.finishDiscovery(false, WatchtowerRuntimeState.STOPPED_MESSAGE, null))) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("status", "started");
        ok.addProperty("running", true);
        ok.addProperty("message",
                "Initial deep audit started — building baseline facts for the dashboard.");
        DashboardHttpServer.sendJson(ex, 202, ok);
    }

    private static void handleDiscoveryStatus(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        WatchtowerRuntimeState state = ModRuntime.requireState();
        ServerContext server = req.server();
        Path statusFile = server != null
                ? WatchtowerPaths.watchtowerRoot(server).resolve(InitialDiscoveryRunner.STATUS_FILENAME)
                : null;
        DashboardHttpServer.sendJson(ex, 200, InitialDiscoveryRunner.buildLiveStatus(state, statusFile));
    }

    /** GET: where the setup wizard left off ({@code saved} is false and {@code state} is missing before the first save). POST {@code {state}}: save it, or null to start over. */
    private static void handleWizard(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext server = req.server();
        if (server == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        SetupWizardStore wizardStore = new SetupWizardStore(WatchtowerPaths.watchtowerRoot(server));
        if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
            JsonObject out = new JsonObject();
            JsonObject saved = wizardStore.read();
            out.addProperty("saved", saved != null);
            if (saved != null) {
                out.add("state", saved);
            } else if (wizardStore.damaged()) {
                out.addProperty("damaged", true);
                out.addProperty("message", RulebookText.say("text.common.setup_state_damaged", RulebookText.values()));
            }
            DashboardHttpServer.sendJson(ex, 200, out);
            return;
        }
        JsonObject body = req.json();
        JsonElement state = body.get("state");
        try {
            if (state == null || !(state.isJsonNull() || state.isJsonObject())) {
                throw new IllegalArgumentException(RulebookText.say("text.common.setup_state_bad_shape",
                        RulebookText.values()));
            }
            if (state.isJsonNull()) {
                wizardStore.clear();
            } else {
                wizardStore.write(state.getAsJsonObject());
            }
        } catch (IllegalArgumentException e) {
            ErrorBody.send(ex, 400, "bad_request", e.getMessage());
            return;
        }
        JsonObject ok = new JsonObject();
        ok.addProperty("ok", true);
        DashboardHttpServer.sendJson(ex, 200, ok);
    }
}
