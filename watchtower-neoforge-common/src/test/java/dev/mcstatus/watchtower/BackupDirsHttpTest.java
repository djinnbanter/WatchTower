package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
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

/**
 * The backup-folders save, run over real HTTP on a local server. A folder name with a double quote must be
 * refused with a plain 400 and leave watchtower.conf exactly as it was.
 */
class BackupDirsHttpTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private ModMutateRunnerTest.FakeServer ctx;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        this.ctx = ctx;
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route dirs = BackupRoutes.routes(deps).stream()
                .filter(route -> "/api/backups/dirs".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/backups/dirs", RequestPolicy.wrap(dirs, deps)).getFilters().add(new AnswerAlwaysFilter());
        for (String path : new String[] {"/api/backups/verify"}) {
            Route row = BackupRoutes.routes(deps).stream()
                    .filter(route -> path.equals(route.path()))
                    .findFirst()
                    .orElseThrow();
            http.createContext(path, RequestPolicy.wrap(row, deps)).getFilters().add(new AnswerAlwaysFilter());
        }
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        BackupVerifyScheduler.get().unbind();
        // A queued verify runs as a world job and writes its verdict into watchtower/ under the temp folder. Stop and
        // wait for it, and drain the disk writer, before JUnit deletes the folder (R54 flake, seen again 12 Dec).
        dev.mcstatus.watchtower.runtime.Jobs shared = CurrentJobs.get();
        boolean clean = shared.stopWorld(java.time.Duration.ofSeconds(15)).clean();
        shared.start();
        org.junit.jupiter.api.Assertions.assertTrue(clean, "a verify job still runs after 15 s");
        org.junit.jupiter.api.Assertions.assertTrue(WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10)),
                "the disk writer did not drain in 10 s");
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> save(String cookie, String... dirs) throws Exception {
        JsonObject body = new JsonObject();
        JsonArray arr = new JsonArray();
        for (String d : dirs) {
            arr.add(d);
        }
        body.add("dirs", arr);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/backups/dirs"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void doubleQuoteInAFolderNameAnswers400AndLeavesTheConfAlone() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "# kept as written\nBACKUP_DIRS=/old/one\nLOOKBACK_HOURS=12\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(conf);
        Path good = Files.createDirectory(server.resolve("backups"));

        HttpResponse<String> reply = save(cookie, good.toString(), "bad\"name");

        assertEquals(400, reply.statusCode());
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertEquals("A folder name cannot contain a double quote.", json.get("error").getAsString());
        assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)));
    }

    @Test
    void backupDirsPostKeepsEveryFolder() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path a = Files.createDirectory(server.resolve("keep-one"));
        Path b = Files.createDirectory(server.resolve("keep-two"));
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "LOOKBACK_HOURS=12\n", StandardCharsets.UTF_8);

        HttpResponse<String> reply = save(cookie, a.toString(), b.toString());

        assertEquals(200, reply.statusCode(), reply.body());
        String stored = dev.mcstatus.watchtower.core.config.WatchtowerConf.read(conf).present().get("BACKUP_DIRS");
        int first = stored.indexOf(a.getFileName().toString());
        int second = stored.indexOf(b.getFileName().toString());
        assertEquals(true, first >= 0 && second > first, "both folders kept, in order: " + stored);
    }

    @Test
    void aRelativeFolderResolvesUnderTheServerDirectory() throws Exception {
        Path backups = Files.createDirectory(server.resolve("backups"));
        assertEquals(backups.toRealPath(), BackupRoutes.resolveBackupChoice(server, "backups").toRealPath());
        assertEquals(server.toRealPath(), BackupRoutes.resolveBackupChoice(server, ".").toRealPath());
        Path missing = server.resolve("missing-folder").toAbsolutePath().normalize();
        assertEquals(missing, BackupRoutes.resolveBackupChoice(server, missing.toString()));
    }

    @Test
    void aPlainFolderListIsStillNotRefusedForQuotes() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        HttpResponse<String> reply = save(cookie, server.resolve("missing-folder").toString());
        // Not a quote refusal: it fails the folder check instead, so the quote guard is not catching everything.
        assertEquals(400, reply.statusCode());
        assertEquals(true, reply.body().contains("Not a directory"));
    }

    /** R42 review M9: a relative path the picker sent resolves under the server folder, not the JVM's folder. */
    @Test
    void verifyResolvesARelativePathUnderTheServerDirectory() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path backups = Files.createDirectory(server.resolve("backups"));
        Files.writeString(backups.resolve("world.zip"), "not a real zip", StandardCharsets.UTF_8);
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_DIRS=" + backups.toString().replace((char) 92, '/') + (char) 10,
                StandardCharsets.UTF_8);
        // Checks are running: the scheduler is bound to this server.
        BackupVerifyScheduler.get().bind(ctx);
        // test-restore shares the same one-line resolve but starts a background job that holds the temp folder.
        for (String path : new String[] {"/api/backups/verify"}) {
            JsonObject body = new JsonObject();
            body.addProperty("path", "backups/world.zip");
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                            + path))
                    .header("Content-Type", "application/json")
                    .header("Cookie", cookie)
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                    .build();
            HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
            String error = json != null && json.has("error") ? json.get("error").getAsString() : "";
            org.junit.jupiter.api.Assertions.assertNotEquals("path_not_allowed", error, path + " " + reply.body());
            org.junit.jupiter.api.Assertions.assertNotEquals("not_found", error, path + " " + reply.body());
            // R29-T4: the click is queued, not run on the HTTP thread, so the answer is pending at once.
            assertEquals(200, reply.statusCode(), reply.body());
            assertEquals("pending", json.getAsJsonObject("verify").get("status").getAsString());
        }
    }

    /** R29-T4 review I1: with no scheduler bound the click is refused, not answered "pending" for a check that never runs. */
    @Test
    void verifyIsRefusedWhenChecksAreNotRunning() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        Path backups = Files.createDirectory(server.resolve("backups"));
        Files.writeString(backups.resolve("world.zip"), "not a real zip", StandardCharsets.UTF_8);
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_DIRS=" + backups.toString().replace((char) 92, '/') + (char) 10,
                StandardCharsets.UTF_8);
        BackupVerifyScheduler.get().unbind();
        JsonObject body = new JsonObject();
        body.addProperty("path", "backups/world.zip");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/backups/verify"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build();
        HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(503, reply.statusCode(), reply.body());
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertEquals("verify_unavailable", json.get("error").getAsString());
        assertEquals(false, json.get("ok").getAsBoolean());
        assertEquals(true, json.get("message").getAsString().startsWith("Backup checks are not running"));
    }
}
