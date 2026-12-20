package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.BackupRoutes;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The backup heartbeat webhook over real HTTP. A body that is not a JSON object answers a plain 400 instead of
 * escaping the handler; good and blank bodies still answer 200.
 */
class BackupHeartbeatHttpTest {

    private static final Gson GSON = new Gson();
    private static final String TOKEN = "hb-test-token";

    @TempDir
    Path server;
    private HttpServer http;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_WEBHOOK_TOKEN=" + TOKEN + "\n", StandardCharsets.UTF_8);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route heartbeat = BackupRoutes.routes(deps).stream()
                .filter(route -> "/api/backups/heartbeat".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/backups/heartbeat", RequestPolicy.wrap(heartbeat, deps))
                .getFilters().add(new AnswerAlwaysFilter());
        http.start();
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    private HttpResponse<String> post(String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/backups/heartbeat"))
                .header("X-Watchtower-Backup-Token", TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void heartbeatBadJsonIs400() throws Exception {
        HttpResponse<String> reply = post("{oops");
        assertEquals(400, reply.statusCode(), reply.body());
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertEquals("bad_request", json.get("error").getAsString(), reply.body());
    }

    @Test
    void heartbeatNonObjectIs400() throws Exception {
        assertEquals(400, post("[1]").statusCode());
        assertEquals(400, post("null").statusCode());
        assertEquals(400, post("\"text\"").statusCode());
    }

    @Test
    void heartbeatGoodJsonStillWorks() throws Exception {
        HttpResponse<String> reply = post("{\"provider\":\"panel\"}");
        assertEquals(200, reply.statusCode(), reply.body());
        assertTrue(GSON.fromJson(reply.body(), JsonObject.class).get("ok").getAsBoolean());
    }

    @Test
    void heartbeatBlankBodyStillWorks() throws Exception {
        HttpResponse<String> reply = post("");
        assertEquals(200, reply.statusCode(), reply.body());
    }
}
