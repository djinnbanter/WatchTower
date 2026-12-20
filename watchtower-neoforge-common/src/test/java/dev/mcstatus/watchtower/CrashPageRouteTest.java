package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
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
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GET /api/crashes/page serves the HTML beside a crash text as a download, and members carry page_file. */
class CrashPageRouteTest {

    private static final Gson GSON = new Gson();
    private static final String TXT = "crash-2026-01-01_00.00.00-server.txt";
    private static final String TXT2 = "crash-2026-01-02_00.00.00-server.txt";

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
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        Set<String> wanted = new HashSet<>(Set.of("/api/crashes/page", "/api/crashes"));
        for (Route route : CrashRoutes.routes(deps)) {
            if (wanted.contains(route.path())) {
                http.createContext(route.path(), RequestPolicy.wrap(route, deps)).getFilters().add(new AnswerAlwaysFilter());
            }
        }
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        kit.makeOwnerReady();
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
        CrashScanCache.resetForTests();
    }

    private HttpResponse<String> get(String pathAndQuery, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                + pathAndQuery)).GET();
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String admin() throws Exception {
        return kit.roleSession("ada", AccountRole.ADMIN).cookie();
    }

    private void crash(String name) throws Exception {
        Path reports = Files.createDirectories(server.resolve("crash-reports"));
        Files.writeString(reports.resolve(name),
                "---- Minecraft Crash Report ----\nDescription: Ticking entity\n", StandardCharsets.UTF_8);
    }

    @Test
    void pageNeedsAdmin() throws Exception {
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        assertEquals(403, get("/api/crashes/page?file=" + TXT, viewer).statusCode());
    }

    @Test
    void pageRejectsTraversal() throws Exception {
        assertEquals(400, get("/api/crashes/page?file=..%2Fx.txt", admin()).statusCode());
    }

    @Test
    void pageRejectsNonTxt() throws Exception {
        assertEquals(400, get("/api/crashes/page?file=a.html", admin()).statusCode());
    }

    @Test
    void pageMissing() throws Exception {
        crash(TXT);
        assertEquals(404, get("/api/crashes/page?file=" + TXT, admin()).statusCode());
    }

    @Test
    void pageServed() throws Exception {
        crash("crash-x.txt");
        Files.writeString(server.resolve("crash-reports/crash-x.html"), "<html>page</html>", StandardCharsets.UTF_8);
        HttpResponse<String> r = get("/api/crashes/page?file=crash-x.txt", admin());
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertEquals("attachment; filename=\"crash-x.html\"", r.headers().firstValue("Content-Disposition").orElse(""));
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals("default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'",
                r.headers().firstValue("Content-Security-Policy").orElse(""));
        assertEquals("<html>page</html>", r.body());
    }

    @Test
    void pageOverTwoMegabytesIsRefused() throws Exception {
        crash("crash-big.txt");
        Files.write(server.resolve("crash-reports/crash-big.html"), new byte[2 * 1024 * 1024 + 1]);
        assertEquals(413, get("/api/crashes/page?file=crash-big.txt", admin()).statusCode());
    }

    @Test
    void symlinkedPageIsNotServed() throws Exception {
        crash("crash-link.txt");
        Path outside = Files.writeString(server.resolve("secret.html"), "<html>secret</html>", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(server.resolve("crash-reports/crash-link.html"), outside);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "cannot create a symlink here: " + e);
        }
        assertEquals(404, get("/api/crashes/page?file=crash-link.txt", admin()).statusCode());
    }

    @Test
    void membersCarryPageFile() throws Exception {
        crash(TXT);
        crash(TXT2);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        OpsScanService.scanCrashes(ctx);
        Files.delete(server.resolve("crash-reports/" + TXT2.replace(".txt", ".html")));
        HttpResponse<String> r = get("/api/crashes", kit.ownerSession().cookie());
        assertEquals(200, r.statusCode(), r.body());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        int with = 0;
        int without = 0;
        for (JsonElement g : body.getAsJsonArray("groups")) {
            for (JsonElement m : g.getAsJsonObject().getAsJsonArray("members")) {
                JsonObject member = m.getAsJsonObject();
                String file = member.get("file").getAsString();
                if (file.endsWith(TXT)) {
                    assertEquals(TXT.replace(".txt", ".html"), member.get("page_file").getAsString());
                    with++;
                } else if (file.endsWith(TXT2)) {
                    assertFalse(member.has("page_file"));
                    without++;
                }
            }
        }
        assertEquals(1, with);
        assertEquals(1, without);
    }
}
