package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.ServerFactsRoutes;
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
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GET /api/server-facts: versions of the server, loader, Java, Spark and panel, for any signed-in role. */
class ServerFactsRoutesTest {

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicReference<ServerContext> context = new AtomicReference<>();

    /** A server with NeoForge 21.1.233 and, when {@code spark} is not null, a Spark mod of that version. */
    private final class Facts extends FakeServerContext {
        private final String spark;

        Facts(Path dir, String spark) {
            super(dir);
            this.spark = spark;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return spark != null && "spark".equals(modId);
        }

        @Override
        public String modVersionOf(String modId) {
            return spark != null && "spark".equals(modId) ? spark : null;
        }

        @Override
        public String loaderVersion() {
            return "21.1.233";
        }
    }

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        context.set(new Facts(server, null));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), context::get, () -> {},
                DashboardAudit::record, () -> null);
        Route route = ServerFactsRoutes.routes(deps).stream()
                .filter(r -> "/api/server-facts".equals(r.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/server-facts", RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> get(String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + "/api/server-facts")).GET();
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
    void signedInGetsEveryKeyAndSparkAbsentSaysSo() throws Exception {
        kit.makeOwnerReady();
        HttpResponse<String> response = get(kit.ownerSession().cookie());
        assertEquals(200, response.statusCode(), response.body());
        JsonObject body = new Gson().fromJson(response.body(), JsonObject.class);
        assertTrue(body.keySet().containsAll(Set.of("minecraft", "loader", "loader_version", "java", "watchtower",
                "spark", "panel")), response.body());
        assertTrue(Set.of("minecraft", "loader", "loader_version", "java", "java_vendor", "watchtower", "spark",
                "panel").containsAll(body.keySet()), response.body());
        assertEquals("1.21.1", body.get("minecraft").getAsString());
        assertEquals("NeoForge", body.get("loader").getAsString());
        assertEquals("21.1.233", body.get("loader_version").getAsString());
        assertEquals(System.getProperty("java.version"), body.get("java").getAsString());
        assertEquals(FakeServerContext.MOD_VERSION, body.get("watchtower").getAsString());
        JsonObject spark = body.getAsJsonObject("spark");
        assertFalse(spark.get("loaded").getAsBoolean());
        assertFalse(spark.has("version"), response.body());
        JsonObject panel = body.getAsJsonObject("panel");
        assertFalse(panel.has("version"), response.body());
        assertFalse(response.body().contains("null"), response.body());
    }

    @Test
    void whatTheServerCannotNameIsLeftOut() throws Exception {
        context.set(new FakeServerContext(server));
        kit.makeOwnerReady();
        JsonObject body = new Gson().fromJson(get(kit.ownerSession().cookie()).body(), JsonObject.class);
        assertFalse(body.has("loader_version"), body.toString());
        assertFalse(body.getAsJsonObject("spark").get("loaded").getAsBoolean());
        assertFalse(body.getAsJsonObject("panel").has("name"), body.toString());
    }

    @Test
    void sparkLoadedShowsItsVersion() throws Exception {
        context.set(new Facts(server, "1.10.119"));
        kit.makeOwnerReady();
        JsonObject body = new Gson().fromJson(get(kit.ownerSession().cookie()).body(), JsonObject.class);
        assertTrue(body.getAsJsonObject("spark").get("loaded").getAsBoolean());
        assertEquals("1.10.119", body.getAsJsonObject("spark").get("version").getAsString());
    }

    @Test
    void anyRoleMaySeeItAndNoPathOrHostnameIsInTheBody() throws Exception {
        kit.makeOwnerReady();
        var store = kit.store();
        String ownerId = store.findByUsername(AuthRoutesKit.OWNER_NAME).id;
        store.createAccount("vera", dev.mcstatus.watchtower.core.auth.AccountRole.VIEWER, ownerId);
        store.setPassword(store.findByUsername("vera").id, "viewer-pass-12345".toCharArray());
        String cookie = kit.login("vera", "viewer-pass-12345").cookie();
        HttpResponse<String> response = get(cookie);
        assertEquals(200, response.statusCode(), response.body());
        String text = response.body();
        assertFalse(text.contains(server.toString()), text);
        assertFalse(text.contains(server.getFileName().toString()), text);
        assertFalse(text.contains("\\\\") || text.contains("/tmp") || text.contains("/home") || text.contains("C:"), text);
        String host = DashboardHttpServer.resolveHostname(context.get());
        if (host != null && host.length() > 3) {
            assertFalse(text.contains(host), text);
        }
    }

    @Test
    void theAnswerIsBuiltOnceForTheSameServer() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        String first = get(cookie).body();
        String second = get(cookie).body();
        assertEquals(first, second);
        assertTrue(ServerFactsRoutes.buildCountForTest() >= 1);
        int before = ServerFactsRoutes.buildCountForTest();
        get(cookie);
        assertEquals(before, ServerFactsRoutes.buildCountForTest());
    }
}
