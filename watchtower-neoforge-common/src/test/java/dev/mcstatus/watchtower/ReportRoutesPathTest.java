package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.ReportRoutes;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Report answers carry server-relative paths. An absolute path would show the host's folder layout. */
class ReportRoutesPathTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private WatchtowerRuntimeState state;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        for (Route route : ReportRoutes.routes(deps)) {
            if ("/api/reports/latest".equals(route.path()) || "/api/reports/status".equals(route.path())) {
                http.createContext(route.path(), RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
            }
        }
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        state = new WatchtowerRuntimeState();
        dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(state, new WatchtowerScheduler());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
        FactsCache.resetForTests();
    }

    private JsonObject get(String path) throws Exception {
        return get(path, kit.ownerSession().cookie());
    }

    private JsonObject get(String path, String cookie) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + path))
                .header("Cookie", cookie)
                .GET()
                .build();
        HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode(), reply.body());
        return GSON.fromJson(reply.body(), JsonObject.class);
    }

    private static void assertRelative(JsonObject body, String key) {
        assertTrue(body.has(key), key + " is present: " + body);
        String value = body.get(key).getAsString();
        assertFalse(Path.of(value).isAbsolute(), key + " must not be absolute: " + value);
    }

    @Test
    void reportPathsAreNeverAbsolute() throws Exception {
        kit.makeOwnerReady();
        seedReport();
        assertPathsRelative(kit.ownerSession().cookie());
    }

    @Test
    void reportPathsAreNeverAbsoluteForAdmin() throws Exception {
        kit.makeOwnerReady();
        seedReport();
        assertPathsRelative(kit.roleSession("ada", AccountRole.ADMIN).cookie());
    }

    @Test
    void reportPathsAreNeverAbsoluteForViewer() throws Exception {
        kit.makeOwnerReady();
        seedReport();
        assertPathsRelative(kit.roleSession("vera", AccountRole.VIEWER).cookie());
    }

    private void assertPathsRelative(String cookie) throws Exception {
        JsonObject latest = get("/api/reports/latest", cookie);
        assertRelative(latest, "facts_path");
        assertRelative(latest, "brief_path");

        JsonObject status = get("/api/reports/status", cookie);
        assertRelative(status, "facts_path");
        assertRelative(status, "zip_path");
    }

    private void seedReport() throws Exception {
        FactsCache.resetForTests();
        Path reportDir = WatchtowerFiles.reportDir(server);
        Files.createDirectories(reportDir);
        Path facts = reportDir.resolve(ReportNames.factsName("path-pin"));
        Path brief = reportDir.resolve(ReportNames.briefName("path-pin"));
        Path zip = reportDir.resolve("watchtower-support-path-pin.zip");
        Files.writeString(facts, "{\"meta\":{\"hostname\":\"path-pin\"}}\n", StandardCharsets.UTF_8);
        Files.writeString(brief, "All quiet.\n", StandardCharsets.UTF_8);
        Files.writeString(zip, "zip", StandardCharsets.UTF_8);
        state.finishReport(true, "done", brief.toString(), facts.toString(), zip.toString(), null);

    }
}
