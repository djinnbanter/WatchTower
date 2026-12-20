package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.OverviewRoutes;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The overview-meta route lays the stored status over the cached answer, even when the rebuild fails. */
class OverviewMetaRouteTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicBoolean invalidated = new AtomicBoolean();
    private final AtomicBoolean rebuildThrows = new AtomicBoolean();
    private final AtomicInteger rebuilds = new AtomicInteger();

    private static JsonObject meta(String marker, String grade, String word, int unreviewed) {
        JsonObject status = new JsonObject();
        status.addProperty("grade", grade);
        status.addProperty("grade_word", word);
        status.addProperty("unreviewed_crashes", unreviewed);
        JsonObject m = new JsonObject();
        m.addProperty("marker", marker);
        m.add("status", status);
        return m;
    }

    private void storeStatus(String grade, String word, int unreviewed) throws Exception {
        JsonObject status = meta("x", grade, word, unreviewed).getAsJsonObject("status");
        OpsStores.jsonForServer(server).save(save -> save.document().add("status", status));
    }

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Supplier<JsonObject> answer = () -> {
            if (invalidated.get()) {
                rebuilds.incrementAndGet();
                if (rebuildThrows.get()) {
                    throw new IllegalStateException("rebuild failed");
                }
                return meta("fresh", "C", "Needs attention", 1);
            }
            return meta("old", "A", "Healthy", 0);
        };
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> invalidated.set(true),
                DashboardAudit::record, answer);
        Route route = OverviewRoutes.routes(deps).stream()
                .filter(r -> "/api/overview/meta".equals(r.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/overview/meta", RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private JsonObject get() throws Exception {
        kit.makeOwnerReady();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/overview/meta"))
                .header("Cookie", kit.ownerSession().cookie())
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return GSON.fromJson(response.body(), JsonObject.class);
    }

    @Test
    void unmovedStatusServesTheCachedAnswerWithTheStoredBlock() throws Exception {
        storeStatus("A", "Stored word", 0);
        JsonObject out = get();
        assertEquals(0, rebuilds.get());
        assertEquals("old", out.get("marker").getAsString());
        assertEquals("A", out.getAsJsonObject("status").get("grade").getAsString());
        assertEquals("Stored word", out.getAsJsonObject("status").get("grade_word").getAsString());
    }

    @Test
    void movedStatusRebuildsAndServesTheFreshAnswer() throws Exception {
        storeStatus("C", "Stored word", 1);
        JsonObject out = get();
        assertEquals(1, rebuilds.get());
        assertEquals("fresh", out.get("marker").getAsString());
        assertEquals("C", out.getAsJsonObject("status").get("grade").getAsString());
        assertEquals("Stored word", out.getAsJsonObject("status").get("grade_word").getAsString());
    }

    @Test
    void failedRebuildKeepsTheCachedAnswerWithTheStoredGrade() throws Exception {
        storeStatus("C", "Stored word", 1);
        rebuildThrows.set(true);
        JsonObject out = get();
        assertEquals(1, rebuilds.get());
        assertEquals("old", out.get("marker").getAsString());
        assertEquals("C", out.getAsJsonObject("status").get("grade").getAsString());
        assertEquals("Stored word", out.getAsJsonObject("status").get("grade_word").getAsString());
    }
}
