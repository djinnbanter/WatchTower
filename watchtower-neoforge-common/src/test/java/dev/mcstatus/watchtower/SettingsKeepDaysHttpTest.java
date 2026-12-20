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
 * R44 final fix round: the closed-issue keep setting, saved over real HTTP through the settings route. A value
 * the setting does not allow (JSON null, a sign, a leading zero) answers a plain 400, leaves watchtower.conf as it
 * was and writes no audit row; an allowed value saves and is audited.
 */
class SettingsKeepDaysHttpTest {

    private static final Gson GSON = new Gson();
    private static final String REFUSAL = "Closed issues can be kept for 0 to 3650 days (0 keeps them until the list is full).";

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

    @Test
    void refusedValueAnswers400AndLeavesTheConfAndAuditAlone() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "# kept as written\nISSUE_KEEP_RESOLVED_DAYS=90\nLOOKBACK_HOURS=12\n",
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(conf);

        for (String bad : new String[] {"null", "\"+7\"", "\"07\"", "\"4000\"", "7.0"}) {
            HttpResponse<String> reply = post(cookie,
                    "{\"issueKeepResolvedDays\":" + bad + "}");
            assertEquals(400, reply.statusCode(), "value " + bad + ": " + reply.body());
            JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
            assertEquals(REFUSAL, json.get("error").getAsString(), "value " + bad);
            assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)),
                    "value " + bad + " changed the conf");
        }
        assertEquals(List.of(), settingsRows(), "a refused save is not audited as a change");

        HttpResponse<String> ok = post(cookie, "{\"issueKeepResolvedDays\":7}");
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(Files.readString(conf).contains("ISSUE_KEEP_RESOLVED_DAYS=7"));
        List<AuditEvent> rows = settingsRows();
        assertEquals(1, rows.size());
        assertTrue(String.valueOf(rows.get(0).detail()).contains("issue_keep_resolved_days 90 -> 7"),
                "audit: " + rows.get(0));
    }
}
