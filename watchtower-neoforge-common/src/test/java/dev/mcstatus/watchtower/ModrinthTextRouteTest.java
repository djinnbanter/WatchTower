package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.ModRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Beta.6: GET /api/mods/modrinth-text serves one mod's Modrinth page text from the cache. That it never asks Modrinth is
 * pinned in ModrinthLookupServiceTest (cachedText with a transport that fails on any call).
 */
class ModrinthTextRouteTest {

    private static final Gson GSON = new Gson();
    private static final String PATH = "/api/mods/modrinth-text";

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
        Route route = ModRoutes.routes(deps).stream().filter(r -> PATH.equals(r.path())).findFirst().orElseThrow();
        assertEquals(Access.FULL_SESSION, route.access());
        http.createContext(PATH, RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        kit.makeOwnerReady();
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> get(String query, String cookie) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                + PATH + query)).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private void lookup(boolean on) throws Exception {
        Files.writeString(WatchtowerFiles.conf(server), "MODRINTH_LOOKUP=" + on + System.lineSeparator());
    }

    private void cacheHit(String body) throws Exception {
        Path jar = Files.createDirectories(server.resolve("mods")).resolve("textmod-1.0.jar");
        Files.write(jar, "text-payload".getBytes(StandardCharsets.UTF_8));
        JsonObject entry = new JsonObject();
        entry.addProperty("project_id", "abc");
        entry.addProperty("slug", "textmod");
        entry.addProperty("client_side", "required");
        entry.addProperty("server_side", "required");
        entry.addProperty("fetched_at", Instant.now().toString());
        entry.addProperty("body", body);
        JsonObject entries = new JsonObject();
        entries.add(ModrinthLookupService.sha512Hex(jar), entry);
        JsonObject root = new JsonObject();
        root.addProperty("schema", 3);
        root.add("entries", entries);
        Files.writeString(WatchtowerFiles.modrinthCache(server), root.toString(), StandardCharsets.UTF_8);
    }

    @Test
    void aCacheHitGivesTheBodyAndLinkToAViewer() throws Exception {
        lookup(true);
        cacheHit("# Text Mod\nAdds text.");
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        HttpResponse<String> r = get("?mod=textmod", viewer);
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertEquals("textmod", body.get("mod").getAsString());
        assertEquals("# Text Mod\nAdds text.", body.get("body").getAsString());
        assertEquals("https://modrinth.com/mod/textmod", body.get("url").getAsString());
    }

    @Test
    void lookupOffAnswersNullBodyAndUrl() throws Exception {
        lookup(false);
        cacheHit("Adds text.");
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        HttpResponse<String> r = get("?mod=textmod", viewer);
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertEquals("textmod", body.get("mod").getAsString());
        assertTrue(body.has("body") && body.get("body").isJsonNull(), r.body());
        assertTrue(body.has("url") && body.get("url").isJsonNull(), r.body());
    }

    @Test
    void nothingCachedAnswersNullBody() throws Exception {
        lookup(true);
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        HttpResponse<String> r = get("?mod=othermod", admin);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(GSON.fromJson(r.body(), JsonObject.class).get("body").isJsonNull(), r.body());
    }

    @Test
    void badModIdIsRefused() throws Exception {
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        assertEquals(400, get("?mod=..%2Fetc", admin).statusCode());
        assertEquals(400, get("", admin).statusCode());
    }
}
