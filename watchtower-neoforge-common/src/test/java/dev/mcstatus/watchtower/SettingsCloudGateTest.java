package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.backup.source.BackupCloudCover;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import dev.mcstatus.watchtower.runtime.ModRuntime;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cloud backup cover follows the Internet use switch: a boot with a fresh ok result is covered at once, and
 * turning the gate off in Settings drops the cover and stops the timer.
 */
class SettingsCloudGateTest {

    @TempDir
    Path server;
    private HttpServer http;
    private String owner;
    private ModMutateRunnerTest.FakeServer ctx;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        BackupCloudCover.clear();
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        ctx = new ModMutateRunnerTest.FakeServer(server);
        ModRuntime.set(ctx, null);
        DashboardAuthServices.init(ctx);
        ModRuntime.bindServices(null, new WatchtowerScheduler());
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                o.id, o.username, AccountRole.OWNER, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        owner = SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route settings = SettingsRoutes.routes(deps).stream()
                .filter(route -> "/api/settings".equals(route.path())).findFirst().orElseThrow();
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/settings", RequestPolicy.wrap(settings, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
    }

    @AfterEach
    void stop() {
        BackupSourcePoller.get().unbind();
        http.stop(0);
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
        BackupCloudCover.clear();
    }

    private void seed(boolean gate) throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_CLOUD_CHECK_ENABLED=" + gate + "\nBACKUP_S3_ENABLED=true\n"
                + "BACKUP_S3_ENDPOINT=s3.example.net\nBACKUP_S3_BUCKET=bk\nBACKUP_S3_ACCESS_KEY=AKID\n"
                + "BACKUP_S3_SECRET_KEY=secret\n", StandardCharsets.UTF_8);
        String now = Instant.now().toString().replaceAll("\\.\\d+Z$", "Z");
        new BackupSourceStore(WatchtowerPaths.statePath(server)).record(new SourceResult("s3", "Cloud storage",
                SourceResult.OK, 3, now, 10L, now, null));
    }

    @Test
    void aBootWithAFreshOkResultIsCoveredAtOnce() throws Exception {
        seed(true);
        assertFalse(BackupCloudCover.isOk(Instant.now()));
        BackupSourcePoller.get().bind(ctx);
        assertTrue(BackupCloudCover.isOk(Instant.now()), "no two minute gap of 'no cloud copy' after a restart");
    }

    @Test
    void turningTheGateOffInSettingsDropsTheCoverAndStopsTheTimer() throws Exception {
        seed(true);
        BackupSourcePoller.get().bind(ctx);
        assertTrue(BackupCloudCover.isOk(Instant.now()));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/settings"))
                .header("Content-Type", "application/json").header("Cookie", owner)
                .POST(HttpRequest.BodyPublishers.ofString("{\"internetUse\":{\"BACKUP_CLOUD_CHECK_ENABLED\":false}}"))
                .build();
        HttpResponse<String> reply = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode(), reply.body());
        assertFalse(BackupCloudCover.isOk(Instant.now()));
        assertFalse(BackupSourcePoller.get().isActive());
    }
}
