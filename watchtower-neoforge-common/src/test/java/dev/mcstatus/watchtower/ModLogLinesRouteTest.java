package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.LogsRoutes;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Beta.5 task 1.2: GET /api/mods/log-lines serves every line of this start that counts for one mod. */
class ModLogLinesRouteTest {

    private static final Gson GSON = new Gson();
    private static final String PATH = "/api/mods/log-lines";
    /** Today, as a NeoForge log writes the day: the live tail reads only lines with a full time, in the kept days. */
    private static final String DAY = java.time.format.DateTimeFormatter.ofPattern("ddMMMyyyy", java.util.Locale.ENGLISH)
            .format(java.time.LocalDate.now());

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        Route route = LogsRoutes.routes(deps).stream().filter(r -> PATH.equals(r.path())).findFirst().orElseThrow();
        assertEquals(Access.ROLE_ADMIN, route.access());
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

    private void writeLog(int matching) throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            lines.add(String.format("[" + DAY + " 12:00:%02d] [Server thread/ERROR] [create_things_and_misc/]: Odd thing %d",
                    i % 60, i));
        }
        Path logs = Files.createDirectories(server.resolve("logs"));
        Files.write(logs.resolve("latest.log"), lines, StandardCharsets.UTF_8);
    }

    @Test
    void viewerIsRefused() throws Exception {
        writeLog(3);
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        assertEquals(403, get("?mod=create_things_and_misc", viewer).statusCode());
    }

    @Test
    void adminGetsEveryLine() throws Exception {
        writeLog(14);
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        HttpResponse<String> r = get("?mod=create_things_and_misc", admin);
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertEquals("create_things_and_misc", body.get("mod").getAsString());
        assertEquals(14, body.get("total").getAsInt());
        assertEquals(14, body.getAsJsonArray("lines").size());
        assertFalse(body.get("truncated").getAsBoolean());
        assertFalse(body.get("log_missing").getAsBoolean());
        JsonObject first = body.getAsJsonArray("lines").get(0).getAsJsonObject();
        assertEquals("12:00:00", first.get("time").getAsString());
        assertEquals("ERROR", first.get("level").getAsString());
    }

    @Test
    void goneLogIsSaidPlainly() throws Exception {
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        HttpResponse<String> r = get("?mod=create_things_and_misc", admin);
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertTrue(body.get("log_missing").getAsBoolean());
        assertEquals(0, body.getAsJsonArray("lines").size());
    }

    @Test
    void badModIdIsRefused() throws Exception {
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        assertEquals(400, get("?mod=..%2Fetc", admin).statusCode());
    }

    // Beta.5 (lead, approved by the maintainer): ?points_at= keeps the lines of one "Recipes point at" row.
    private void writePointingLog() throws Exception {
        List<String> lines = new ArrayList<>();
        int n = 0;
        for (String id : List.of("create:a", "create:b", "create:c", "createdeco:d", "createdeco:e", "minecraft:x")) {
            lines.add(String.format("[" + DAY + " 13:00:%02d] [Worker-Main-3/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                    + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:railways:blocks/track_%d - "
                    + "Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: %s", n, n, id));
            n++;
        }
        Path logs = Files.createDirectories(server.resolve("logs"));
        Files.write(logs.resolve("latest.log"), lines, StandardCharsets.UTF_8);
    }

    @Test
    void pointsAtKeepsOneRowsLines() throws Exception {
        writePointingLog();
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        HttpResponse<String> r = get("?mod=railways&points_at=createdeco", admin);
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertEquals("createdeco", body.get("points_at").getAsString());
        assertEquals(2, body.get("total").getAsInt());
        JsonObject first = body.getAsJsonArray("lines").get(0).getAsJsonObject();
        assertEquals("railways:blocks/track_3", first.get("file").getAsString());
        assertEquals("createdeco:d", first.get("missing").getAsString());
        JsonObject all = GSON.fromJson(get("?mod=railways", admin).body(), JsonObject.class);
        assertFalse(all.has("points_at"));
        assertEquals(6, all.get("total").getAsInt());
    }

    @Test
    void badPointsAtIsRefused() throws Exception {
        writePointingLog();
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        assertEquals(400, get("?mod=railways&points_at=..%2Fetc", admin).statusCode());
        assertEquals(400, get("?mod=railways&points_at=Bad%20Name", admin).statusCode());
    }
}
