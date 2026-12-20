package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The panel or host choice, saved over real HTTP through the settings route. A value the list does not hold answers a
 * plain 400, leaves watchtower.conf as it was and writes no audit row; an allowed value saves and is audited with
 * host_choice only (the worked-out host and host_choices are not settings).
 */
class SettingsHostChoiceHttpTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route settings = SettingsRoutes.routes(deps).stream()
                .filter(route -> "/api/settings".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/settings", RequestPolicy.wrap(settings, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(null, new WatchtowerScheduler());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> post(String cookie, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/settings"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private List<AuditEvent> settingsRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500).stream()
                .filter(e -> "settings_changed".equals(e.event()))
                .toList();
    }

    private JsonObject get(String cookie) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/settings"))
                .header("Cookie", cookie)
                .GET()
                .build();
        HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode(), reply.body());
        return GSON.fromJson(reply.body(), JsonObject.class);
    }

    @Test
    void getCarriesTheChoiceTheListAndTheResolvedHost() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        JsonObject first = get(cookie);
        assertEquals("auto", first.get("host_choice").getAsString());
        com.google.gson.JsonArray list = first.getAsJsonArray("host_choices");
        assertEquals(dev.mcstatus.watchtower.core.panel.HostChoices.all().size(), list.size());
        assertEquals("amp", list.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("other-host", list.get(list.size() - 1).getAsJsonObject().get("id").getAsString());
        JsonObject auto = first.getAsJsonObject("host");
        assertEquals("self", auto.get("id").getAsString());
        assertEquals("detected", auto.get("source").getAsString());

        assertEquals(200, post(cookie, "{\"hostChoice\":\"pterodactyl\"}").statusCode());
        JsonObject chosen = get(cookie);
        assertEquals("pterodactyl", chosen.get("host_choice").getAsString());
        JsonObject host = chosen.getAsJsonObject("host");
        assertEquals("pterodactyl", host.get("id").getAsString());
        assertEquals("panel", host.get("kind").getAsString());
        assertEquals("Pterodactyl", host.get("name").getAsString());
        assertEquals("owner", host.get("source").getAsString());
        // Detection and the PANEL keys are not touched by the choice.
        assertEquals(first.get("panel"), chosen.get("panel"));
    }

    @Test
    void postRoundTripsAndIsAudited() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "# kept\nLOOKBACK_HOURS=12\n", StandardCharsets.UTF_8);
        HttpResponse<String> ok = post(cookie, "{\"hostChoice\":\"shockbyte\"}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(Files.readString(conf).contains("HOST_CHOICE=shockbyte"));
        assertEquals("shockbyte", GSON.fromJson(ok.body(), JsonObject.class)
                .getAsJsonObject("settings").get("host_choice").getAsString());
        List<AuditEvent> rows = settingsRows();
        assertEquals(1, rows.size());
        String detail = String.valueOf(rows.get(0).detail());
        assertTrue(detail.contains("host_choice auto -> shockbyte"), "audit: " + rows.get(0));
        // The worked-out host object and the list are not settings, so the audit does not log them.
        assertTrue(!detail.contains("host {") && !detail.contains("host_choices"), "audit: " + detail);
        // Back to auto, in any case and with spaces.
        assertEquals(200, post(cookie, "{\"hostChoice\":\" Auto \"}").statusCode());
        assertTrue(Files.readString(conf).contains("HOST_CHOICE=auto"));
    }

    @Test
    void anAdminMayChangeItToo() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.roleSession("ella", dev.mcstatus.watchtower.core.auth.AccountRole.ADMIN).cookie();
        HttpResponse<String> ok = post(cookie, "{\"hostChoice\":\"docker\"}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertEquals("docker", get(cookie).get("host_choice").getAsString());
    }

    @Test
    void anUnknownValueIsRefusedInPlainWordsAndNothingIsWritten() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "# kept as written\nLOOKBACK_HOURS=12\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(conf);
        for (String bad : new String[] {"\"atlantis\"", "\"\"", "[\"amp\"]", "7"}) {
            HttpResponse<String> reply = post(cookie, "{\"hostChoice\":" + bad + "}");
            assertEquals(400, reply.statusCode(), "value " + bad + ": " + reply.body());
            assertTrue(GSON.fromJson(reply.body(), JsonObject.class).get("error").getAsString().length() > 10);
            assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)),
                    "value " + bad + " changed the conf");
        }
        assertEquals("That is not a setup WatchTower knows. Pick one from the list, or choose auto.",
                GSON.fromJson(post(cookie, "{\"hostChoice\":\"atlantis\"}").body(), JsonObject.class)
                        .get("error").getAsString());
        assertEquals(List.of(), settingsRows());
    }
}
