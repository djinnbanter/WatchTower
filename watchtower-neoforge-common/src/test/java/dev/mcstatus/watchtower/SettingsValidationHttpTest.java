package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A settings value that is not the type its key wants answers 400 naming the key, over real HTTP. */
class SettingsValidationHttpTest {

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

    @Test
    void badNumberIs400() throws Exception {
        kit.makeOwnerReady();
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "LOOKBACK_HOURS=12\n");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/settings"))
                .header("Content-Type", "application/json")
                .header("Cookie", kit.ownerSession().cookie())
                .POST(HttpRequest.BodyPublishers.ofString("{\"diskWarnPct\":\"abc\"}"))
                .build();
        HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, reply.statusCode(), reply.body());
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertTrue(json.get("error").getAsString().contains("DISK_WARN_PCT"), reply.body());
    }
}
