package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.http.RouteTable;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.OnboardingRoutes;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R47 T4b: GET and POST /api/onboarding/wizard, owner only. */
class OnboardingWizardRouteTest {

    private final HttpClient client = HttpClient.newHttpClient();
    private Path dir;
    private FakeServerContext context;
    private String owner;
    private String viewer;
    private String admin;
    private HttpServer http;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("wt-wizard");
        context = new FakeServerContext(dir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        owner = cookie(o, AccountRole.OWNER);
        DashboardAuthServices.store().createAccount("viewer", AccountRole.VIEWER, o.id);
        viewer = cookie(DashboardAuthServices.store().findByUsername("viewer"), AccountRole.VIEWER);
        DashboardAuthServices.store().createAccount("adm", AccountRole.ADMIN, o.id);
        admin = cookie(DashboardAuthServices.store().findByUsername("adm"), AccountRole.ADMIN);
        Deps deps = new Deps(Set.of("localhost", "127.0.0.1", "[::1]"), () -> context, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        new RouteTable(OnboardingRoutes.routes(deps)).bind(http, deps);
        http.start();
        port = http.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        http.stop(0);
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private static String cookie(DashboardAuthRecord who, AccountRole role) {
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                who.id, who.username, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);
    }

    private HttpResponse<String> send(String method, String body, String cookie) throws Exception {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/onboarding/wizard"))
                .header("Content-Type", "application/json");
        if (cookie != null) {
            r.header("Cookie", cookie);
        }
        r.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> r) {
        return JsonParser.parseString(r.body()).getAsJsonObject();
    }

    @Test
    void getReturnsDefaults() throws Exception {
        HttpResponse<String> r = send("GET", null, owner);
        assertEquals(200, r.statusCode());
        assertEquals(false, json(r).get("saved").getAsBoolean(), r.body());
        assertTrue(!json(r).has("state"), r.body());
    }

    @Test
    void ownerSavesWizard() throws Exception {
        HttpResponse<String> saved = send("POST", "{\"state\":{\"completed\":false,\"stepId\":\"backups\"}}", owner);
        assertEquals(200, saved.statusCode(), saved.body());
        assertEquals("backups", json(send("GET", null, owner)).getAsJsonObject("state").get("stepId").getAsString());
        assertTrue(Files.isRegularFile(dir.resolve("watchtower").resolve("setup-wizard.json")));
        assertEquals(200, send("POST", "{\"state\":null}", owner).statusCode());
        assertTrue(!json(send("GET", null, owner)).get("saved").getAsBoolean());
    }

    @Test
    void unknownStepIdKept() throws Exception {
        send("POST", "{\"state\":{\"stepId\":\"from-a-later-version\"}}", owner);
        assertEquals("from-a-later-version",
                json(send("GET", null, owner)).getAsJsonObject("state").get("stepId").getAsString());
    }

    @Test
    void viewerCannotWriteWizard() throws Exception {
        assertEquals(403, send("POST", "{\"state\":{\"completed\":true}}", viewer).statusCode());
        assertEquals(403, send("GET", null, viewer).statusCode());
        assertEquals(403, send("POST", "{\"state\":{\"completed\":true}}", admin).statusCode());
        assertEquals(401, send("GET", null, null).statusCode());
        assertTrue(!json(send("GET", null, owner)).get("saved").getAsBoolean());
    }

    @Test
    void bodyCapped() throws Exception {
        HttpResponse<String> huge = send("POST", "{\"state\":{\"note\":\"" + "a".repeat(70_000) + "\"}}", owner);
        assertEquals(413, huge.statusCode());
        HttpResponse<String> big = send("POST", "{\"state\":{\"note\":\"" + "a".repeat(20_000) + "\"}}", owner);
        assertEquals(400, big.statusCode());
        assertTrue(json(big).get("message").getAsString().contains("setup"), big.body());
        assertTrue(!json(send("GET", null, owner)).get("saved").getAsBoolean());
    }

    @Test
    void badShapeRefused() throws Exception {
        assertEquals(400, send("POST", "{\"state\":[1]}", owner).statusCode());
        assertEquals(400, send("POST", "{}", owner).statusCode());
    }

    @Test
    void damagedFileReportedThenKeptOnNextSave() throws Exception {
        Path wt = dir.resolve("watchtower");
        Files.createDirectories(wt);
        Path file = wt.resolve("setup-wizard.json");
        Files.writeString(file, "{broken");
        HttpResponse<String> r = send("GET", null, owner);
        assertEquals(200, r.statusCode());
        assertEquals(false, json(r).get("saved").getAsBoolean(), r.body());
        assertEquals(true, json(r).get("damaged").getAsBoolean(), r.body());
        assertTrue(json(r).get("message").getAsString().contains("damaged"), r.body());
        assertEquals("{broken", Files.readString(file));
        assertEquals(200, send("POST", "{\"state\":{\"stepId\":\"backups\"}}", owner).statusCode());
        HttpResponse<String> after = send("GET", null, owner);
        assertEquals(true, json(after).get("saved").getAsBoolean(), after.body());
        assertTrue(!json(after).has("damaged"), after.body());
        try (var files = Files.list(wt)) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("setup-wizard.json.damaged-")).count());
        }
    }
}
