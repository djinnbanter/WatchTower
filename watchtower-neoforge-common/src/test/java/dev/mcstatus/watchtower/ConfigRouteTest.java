package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RouteTable;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigRouteTest {

    /** Before the server boots the dashboard has no server context; the route still answers. */
    @Test
    void answersBeforeBoot() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        bindConfig(http);
        http.start();
        try {
            HttpResponse<String> r = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/api/config")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
            JsonObject body = JsonParser.parseString(r.body()).getAsJsonObject();
            assertTrue(body.has("mod_version"), r.body());
            assertTrue(body.get("mod_version").isJsonNull(), r.body());
        } finally {
            http.stop(0);
        }
    }

    /** Before sign-in the answer carries only what the login page needs. */
    @Test
    void configBeforeSignInHasOnlyLoginFields() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        bindConfig(http);
        http.start();
        try {
            HttpResponse<String> r = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/api/config")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
            JsonObject body = JsonParser.parseString(r.body()).getAsJsonObject();
            assertEquals(Set.of("mod_version", "auth_required", "brand"), body.keySet(), r.body());
            assertEquals("WatchTower", body.get("brand").getAsString());
            assertTrue(body.get("auth_required").getAsBoolean());
            assertTrue(body.get("mod_version").isJsonNull(), r.body());
            assertFalse(r.body().contains("hostname"), r.body());
            assertFalse(r.body().contains("bind"), r.body());
        } finally {
            http.stop(0);
        }
    }

    /** With a valid session the answer is the full one it always was. */
    @Test
    void configAfterSignInKeepsTheFullBody(@TempDir Path server) throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin);
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword);
        bindConfig(http);
        http.start();
        AuthRoutesKit kit = new AuthRoutesKit(server, http.getAddress().getPort());
        try {
            kit.makeOwnerReady();
            AuthRoutesKit.Reply session = kit.ownerSession();
            HttpResponse<String> r = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/api/config"))
                            .header("Cookie", session.cookie()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
            JsonObject body = JsonParser.parseString(r.body()).getAsJsonObject();
            for (String key : List.of("hostname", "dashboard_bind_host", "bind_exposed", "auth_required",
                    "mod_version", "embedded", "live_sample_interval_sec", "report_timeout_minutes")) {
                assertTrue(body.has(key), "missing " + key + ": " + r.body());
            }
        } finally {
            http.stop(0);
            kit.close();
        }
    }

    private static void bindConfig(HttpServer http) {
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> null, () -> {},
                (event, session, target, detail, ip) -> {}, () -> null);
        new RouteTable(SettingsRoutes.routes(deps).stream()
                .filter(route -> "/api/config".equals(route.path()))
                .toList()).bind(http, deps);
    }
}
