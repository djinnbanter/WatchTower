package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.BackupRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R41 Task 5 fix round 1: I-1, I-3, I-4, M-1 and the invalid trackingMode answer. */
class ConfFixRound1Test {

    @TempDir
    Path server;

    @org.junit.jupiter.api.AfterEach
    void unbind() {
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
    }

    private JsonObject settings(String confText) throws Exception {
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, confText, StandardCharsets.UTF_8);
        WatchtowerConfStore.forServerDir(server).currentFresh();
        dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(null, new WatchtowerScheduler());
        DashboardHttpServer dashboard = new DashboardHttpServer();
        dashboard.bindServerContextForTest(ctx);
        return dashboard.buildSettingsJson();
    }

    @Test
    void staleHoursShowsTheRawValueNotTheClamp() throws Exception {
        assertEquals(0, settings("BACKUP_STALE_HOURS=0\n").get("backup_stale_hours").getAsInt());
        assertEquals(9999, settings("BACKUP_STALE_HOURS=9999\n").get("backup_stale_hours").getAsInt());
        assertEquals(24, settings("LOOKBACK_HOURS=6\n").get("backup_stale_hours").getAsInt());
    }

    @Test
    void markerRelFallsBackToTheConfiguredMarkerWhenTheKeyIsAbsent() throws Exception {
        JsonObject absent = settings("LOOKBACK_HOURS=6\n");
        String expected = ModReportConfig.forServer(new ModMutateRunnerTest.FakeServer(server)).backupExternalMarker();
        if (expected == null || expected.isBlank()) {
            assertFalse(absent.has("backup_external_marker_rel"), "nothing configured, nothing reported");
        } else {
            assertEquals(expected, absent.get("backup_external_marker_rel").getAsString());
        }
        JsonObject present = settings("BACKUP_EXTERNAL_MARKER=custom/marker.json\n");
        assertEquals("custom/marker.json", present.get("backup_external_marker_rel").getAsString());
    }

    @Test
    void updateRefusesAnUndecodableConfAndWritesNothing() throws Exception {
        Path conf = server.resolve("watchtower.conf");
        byte[] bad = {'A', '=', (byte) 0xC3, (byte) 0x28, '\n'};
        Files.write(conf, bad);
        WatchtowerConfStore store = WatchtowerConfStore.forConfFile(conf);
        assertThrows(IOException.class, () -> store.update(text -> text + "B=1\n"));
        assertTrue(Arrays.equals(bad, Files.readAllBytes(conf)));
    }

    @Test
    void storageRoutesReadTheConfBeforeTheLockNotInsideIt() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/StorageRoutes.java");
        String text = Files.readString(src).replace("\r\n", "\n");
        int lock = text.indexOf("synchronized (WatchtowerConfWriter.CONF_LOCK)");
        int end = text.indexOf("DashboardAuthHttp.sendJson(ex, 200, StorageApi.document(serverDir))", lock);
        assertTrue(lock > 0 && end > lock);
        String inside = text.substring(lock, end);
        assertFalse(inside.contains("current("), "no conf read inside the lock");
        assertFalse(inside.contains("currentFresh("), "no conf read inside the lock");
        assertFalse(text.contains("pending(serverDir)"), "steps take the conf the run method hands them");
        assertFalse(text.contains("recoveryPending(serverDir)"), "steps take the conf the run method hands them");
        int steps = text.indexOf("static void handleEngine(");
        int runAt = text.indexOf("private static void run(");
        assertFalse(text.substring(steps, runAt).contains("currentFresh("), "steps never read the conf themselves");
        assertTrue(inside.contains("WatchtowerConf.read("), "the steps read a plain parse taken under the lock");
    }

    @Test
    void aCommaInAQuotedBackupFolderReachesTheReportConfig() throws Exception {
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_DIRS=\"D:\\a, b\",E:\\c\n", StandardCharsets.UTF_8);
        assertEquals(java.util.List.of("D:\\a, b", "E:\\c"), ModReportConfig.forServer(ctx).backupDirs());
    }

    @Test
    void theEngineStepPassesItsConfToTheProbeAndTheProbeReadsNoStore() throws Exception {
        String routes = Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/StorageRoutes.java"));
        assertTrue(routes.contains("availability(conf)"), "the step hands the probe its conf");
        assertFalse(routes.contains("availability()"), "no probe that falls back to the store");
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), name -> null,
                new WatchtowerStorageTest.RecordingLogger());
        try {
            WatchtowerConfStore store = WatchtowerConfStore.forServerDir(server);
            int before = store.fileReads();
            WatchtowerStorage.resetAvailabilityForTest();
            synchronized (WatchtowerConfWriter.CONF_LOCK) {
                WatchtowerStorage.handle(server).facts().availability(
                        dev.mcstatus.watchtower.core.config.WatchtowerConf.read(WatchtowerPaths.confPath(server)));
            }
            assertEquals(before, store.fileReads(), "the probe did not touch the store");
        } finally {
            WatchtowerStorage.close();
            WatchtowerStorage.resetAvailabilityForTest();
        }
    }

    @Test
    void invalidTrackingModeAnswers400WithTheSameBodyAndWritesNothing() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AuthRoutesKit kit = null;
        try {
            ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
            Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                    DashboardAudit::record, () -> null);
            Route external = BackupRoutes.routes(deps).stream()
                    .filter(route -> "/api/backups/external".equals(route.path()))
                    .findFirst()
                    .orElseThrow();
            http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
            http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                    .getFilters().add(new AnswerAlwaysFilter());
            http.createContext("/api/backups/external", RequestPolicy.wrap(external, deps))
                    .getFilters().add(new AnswerAlwaysFilter());
            http.start();
            kit = new AuthRoutesKit(server, http.getAddress().getPort());
            kit.makeOwnerReady();
            Path conf = WatchtowerPaths.confPath(server);
            Files.createDirectories(conf.getParent());
            Files.writeString(conf, "# kept\nBACKUP_DIRS=/x\n", StandardCharsets.UTF_8);
            byte[] before = Files.readAllBytes(conf);
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                            + http.getAddress().getPort() + "/api/backups/external"))
                    .header("Content-Type", "application/json")
                    .header("Cookie", kit.ownerSession().cookie())
                    .POST(HttpRequest.BodyPublishers.ofString("{\"trackingMode\":\"bogus\"}"))
                    .build();
            HttpResponse<String> reply = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, reply.statusCode());
            assertEquals("Invalid trackingMode: bogus",
                    new Gson().fromJson(reply.body(), JsonObject.class).get("error").getAsString());
            assertTrue(Arrays.equals(before, Files.readAllBytes(conf)));
        } finally {
            if (kit != null) {
                kit.close();
            }
            http.stop(0);
            DashboardAuthServices.setAuditPathForTest(null);
        }
    }
}
