package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.ReportRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Beta.6: a report saved before beta.6 holds each mod's page text; GET /api/reports/get and /latest leave it out. */
class ReportPageTextDroppedTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(server));
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        for (Route route : ReportRoutes.routes(deps)) {
            if (route.path().equals("/api/reports/get") || route.path().equals("/api/reports/latest")) {
                http.createContext(route.path(), RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
            }
        }
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        kit.makeOwnerReady();
        String facts = "{\"optional\":{\"mods\":[{\"id\":\"create\",\"modrinth_description\":\"Contraptions\","
                + "\"modrinth_body\":\"A very long page of text\"}]}}";
        ReportStores.at(WatchtowerPaths.reportDir(server)).save(ReportKind.REPORT, "2026-12-01_10-00-00", facts, null);
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private JsonObject firstMod(String target) throws Exception {
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + target)).header("Cookie", viewer).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return GSON.fromJson(r.body(), JsonObject.class).getAsJsonObject("facts").getAsJsonObject("optional")
                .getAsJsonArray("mods").get(0).getAsJsonObject();
    }

    @Test
    void aSavedReportIsSentWithoutThePageText() throws Exception {
        JsonObject mod = firstMod("/api/reports/get?facts=" + ReportNames.factsName("2026-12-01_10-00-00"));
        assertFalse(mod.has("modrinth_body"));
        assertEquals("Contraptions", mod.get("modrinth_description").getAsString());
    }

    @Test
    void theLatestReportIsSentWithoutThePageText() throws Exception {
        JsonObject mod = firstMod("/api/reports/latest");
        assertFalse(mod.has("modrinth_body"));
        assertEquals("Contraptions", mod.get("modrinth_description").getAsString());
    }
}
