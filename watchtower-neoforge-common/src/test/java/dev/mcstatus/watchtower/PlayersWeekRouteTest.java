package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.OverviewRoutes;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GET /api/players/week: the last 7 days of the session ledger, for a full session only. */
class PlayersWeekRouteTest {

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicReference<ServerContext> context = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        context.set(new FakeServerContext(server));
        Path state = WatchtowerPaths.statePath(server);
        PlayerSessionStore store = new PlayerSessionStore(state, 90, System::currentTimeMillis);
        long now = Instant.now().getEpochSecond();
        store.record("Alex", now - 7_200, now - 3_600, "timed_out");
        store.record("Alex", now - 700_000, now - 699_000, "left");
        store.record("Dave", now - 600, now - 600, "turned_away");
        PlayerSessionService.get().installStoreForTest(state, store);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), context::get, () -> {},
                DashboardAudit::record, () -> null);
        Route route = OverviewRoutes.routes(deps).stream()
                .filter(r -> "/api/players/week".equals(r.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/players/week", RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        PlayerSessionService.restoreForTest();
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> get(String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + "/api/players/week")).GET();
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void signedOutIsRefused() throws Exception {
        assertEquals(401, get(null).statusCode());
    }

    @Test
    void theRouteNeedsAFullSession() {
        Deps deps = new Deps(Set.of("127.0.0.1"), context::get, () -> {}, DashboardAudit::record, () -> null);
        Route route = OverviewRoutes.routes(deps).stream()
                .filter(r -> "/api/players/week".equals(r.path())).findFirst().orElseThrow();
        assertEquals(dev.mcstatus.watchtower.http.Access.FULL_SESSION, route.access());
        assertEquals(Set.of("GET"), route.methods());
    }

    @Test
    void ownerGetsTheWeekAndTheKeptHistoryStaysOutOfIt() throws Exception {
        kit.makeOwnerReady();
        HttpResponse<String> response = get(kit.ownerSession().cookie());
        assertEquals(200, response.statusCode(), response.body());
        JsonObject body = new Gson().fromJson(response.body(), JsonObject.class);
        assertEquals(7, body.get("days").getAsInt());
        JsonObject week = body.getAsJsonObject("week");
        assertEquals(1, week.get("unique_players").getAsInt(), "Alex only; the old visit is outside the week");
        assertEquals(1, week.getAsJsonObject("ended").get("timed_out").getAsInt());
        assertEquals(1, week.getAsJsonObject("ended").get("turned_away").getAsInt());
        assertEquals(0, week.getAsJsonObject("ended").get("left").getAsInt());
        assertEquals(2, body.getAsJsonArray("players").size(), "Alex and Dave");
        assertFalse(response.body().contains("null"), response.body());
        assertTrue(response.body().contains("Alex"));
    }

    private HttpResponse<String> getWith(String query) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + "/api/players/week?" + query))
                .header("Cookie", kit.ownerSession().cookie()).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void beforeStepsTheWindowBackToOlderHistory() throws Exception {
        kit.makeOwnerReady();
        long threeDaysAgoMs = System.currentTimeMillis() - 3 * 86_400_000L;
        HttpResponse<String> response = getWith("before=" + threeDaysAgoMs);
        assertEquals(200, response.statusCode(), response.body());
        JsonObject body = new Gson().fromJson(response.body(), JsonObject.class);
        assertEquals(7, body.get("days").getAsInt());
        assertEquals(1, body.getAsJsonArray("players").size(), "only the old Alex visit");
        assertEquals(1, body.getAsJsonObject("week").getAsJsonObject("ended").get("left").getAsInt());
        assertEquals(0, body.getAsJsonObject("week").getAsJsonObject("ended").get("timed_out").getAsInt());
    }

    @Test
    void aWindowOlderThanTheKeptHistoryIsEmptyNotAnError() throws Exception {
        kit.makeOwnerReady();
        HttpResponse<String> response = getWith("before=86400000");
        assertEquals(200, response.statusCode(), response.body());
        JsonObject body = new Gson().fromJson(response.body(), JsonObject.class);
        assertEquals(0, body.getAsJsonArray("players").size());
        assertEquals(0, body.getAsJsonObject("week").get("unique_players").getAsInt());
    }

    @Test
    void aBoundInTheFutureGivesTheCurrentWeek() throws Exception {
        kit.makeOwnerReady();
        HttpResponse<String> response = getWith("before=" + (System.currentTimeMillis() + 5 * 86_400_000L));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(2, new Gson().fromJson(response.body(), JsonObject.class).getAsJsonArray("players").size());
    }

    @Test
    void badBeforeValuesAreRefused() throws Exception {
        kit.makeOwnerReady();
        for (String bad : new String[] {"before=", "before=abc", "before=-5", "before=1.5", "before=2026-12-01",
                "before=99999999999999999999", "before=0"}) {
            HttpResponse<String> response = getWith(bad);
            assertEquals(400, response.statusCode(), bad + " -> " + response.body());
        }
    }

    @Test
    void signedOutIsStillRefusedWithABound() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + "/api/players/week?before=1")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
    }
}
