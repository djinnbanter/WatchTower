package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** R42 review I1: a pressed Scan button answers with the scan it just ran, not the one before. */
class CrashScanRouteTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        CrashScanCache.resetForTests();
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route scan = CrashRoutes.routes(deps).stream()
                .filter(route -> "/api/crashes/scan".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/crashes/scan", RequestPolicy.wrap(scan, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
        CrashScanCache.resetForTests();
    }

    private JsonObject scan(String cookie) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/crashes/scan"))
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return GSON.fromJson(response.body(), JsonObject.class);
    }

    @Test
    void secondScanSeesTheCrashThatLandedBetween() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        JsonObject first = scan(cookie);
        assertEquals(0, first.getAsJsonArray("crashes").size());
        assertFalse(first.get("refreshing").getAsBoolean());

        Path reports = Files.createDirectories(server.resolve("crash-reports"));
        Files.writeString(reports.resolve("crash-2026-01-01_00.00.00-server.txt"),
                "---- Minecraft Crash Report ----\nDescription: Ticking entity\n", StandardCharsets.UTF_8);

        JsonObject second = scan(cookie);
        assertEquals(1, second.getAsJsonArray("crashes").size(), "the Scan button answers with this scan");
        assertFalse(second.get("refreshing").getAsBoolean());
    }
}
