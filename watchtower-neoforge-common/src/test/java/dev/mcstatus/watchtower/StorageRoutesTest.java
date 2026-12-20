package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageRoutesTest {

    private static final String[] WRITE_PATHS = {
        "/api/storage/engine", "/api/storage/cancel", "/api/storage/recovery", "/api/storage/full-detail"};
    private static final String[] WRITE_BODIES = {
        "{\"engine\":\"sqlite\"}", "{}", "{\"action\":\"new\"}", "{\"hours\":72}"};

    @TempDir
    Path server;

    private StorageRoutesKit kit;

    @BeforeEach
    void setUp() throws Exception {
        kit = new StorageRoutesKit(server);
    }

    @AfterEach
    void tearDown() {
        kit.close();
        ImportBootKit.reset(server);
        WatchtowerStorage.resetHealthForTest();
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        LiveMetricsService.runningRawHours = 24;
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private void jsonMode() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        ImportBootKit.writeJsonRecords(server);
        open();
    }

    private void sqliteMode() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
    }

    private String confText() throws Exception {
        return Files.readString(WatchtowerPaths.confPath(server));
    }

    private Map<String, String> conf() throws Exception {
        return ImportBootKit.readConf(server);
    }

    private void assertRefused(StorageRoutesKit.Reply reply, int code, String copy, String confBefore) throws Exception {
        assertEquals(code, reply.code());
        assertEquals(copy, reply.body().get("error").getAsString());
        assertEquals(confBefore, confText(), "a refused request must not touch the conf");
        assertEquals(0, kit.storageRows().size(), "a refused request must not add an audit row");
    }

    @Test
    void switchToDatabaseWritesBothKeysAndOneAuditRow() throws Exception {
        jsonMode();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}");

        assertEquals(200, reply.code());
        assertEquals("sqlite", conf().get("STORAGE_ENGINE"));
        assertEquals("pending", conf().get("STORAGE_IMPORT"));
        assertEquals("import", reply.body().get("pending").getAsString());
        List<AuditEvent> rows = kit.storageRows();
        assertEquals(1, rows.size());
        assertEquals("storage_switch", rows.get(0).event());
        assertEquals("Asked to switch storage to the database at the next restart.", rows.get(0).detail());
        assertEquals("owner-user", rows.get(0).actor());
    }

    @Test
    void switchToJsonWritesBothKeysAndOneAuditRow() throws Exception {
        sqliteMode();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"json\"}");

        assertEquals(200, reply.code());
        assertEquals("pending", conf().get("STORAGE_EXPORT"));
        // spec rev3 11.2 step 1: both keys; boot only exports when STORAGE_ENGINE is not sqlite
        assertEquals("json", conf().get("STORAGE_ENGINE"));
        assertEquals("export", reply.body().get("pending").getAsString());
        assertEquals("Asked to switch storage back to JSON files at the next restart.",
                kit.storageRows().get(0).detail());
    }

    @Test
    void switchToSameEngineIsRefused() throws Exception {
        jsonMode();
        String before = confText();
        assertRefused(kit.post("/api/storage/engine", "{\"engine\":\"json\"}"), 409,
                "This server already keeps its records in JSON files.", before);

        kit.close();
        kit = new StorageRoutesKit(server);
        WatchtowerStorage.close();
        sqliteMode();
        String sqliteBefore = confText();
        assertRefused(kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}"), 409,
                "This server already keeps its records in the database.", sqliteBefore);
    }

    @Test
    void secondSwitchWhilePendingIsRefused() throws Exception {
        jsonMode();
        assertEquals(200, kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}").code());
        String before = confText();
        int rowsBefore = kit.storageRows().size();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}");

        // the engine key already says sqlite in the conf, but the running server is still on JSON
        assertEquals(409, reply.code());
        assertEquals("A switch is already waiting for the next restart. Cancel it first.",
                reply.body().get("error").getAsString());
        assertEquals(before, confText());
        assertEquals(rowsBefore, kit.storageRows().size());
    }

    @Test
    void secondSwitchWhileExportPendingIsRefused() throws Exception {
        sqliteMode();
        assertEquals(200, kit.post("/api/storage/engine", "{\"engine\":\"json\"}").code());
        ImportBootKit.conf(server, confText());
        String before = confText();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"json\"}");

        assertEquals(409, reply.code());
        // a JSON request on the database passes the same-engine check, so the pending check refuses it
        assertEquals("A switch is already waiting for the next restart. Cancel it first.",
                reply.body().get("error").getAsString());
        assertEquals(before, confText());
    }

    @Test
    void switchToDatabaseWhenUnavailableIsRefused() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), name -> null,
                new WatchtowerStorageTest.RecordingLogger());
        String before = confText();
        String reason = WatchtowerStorage.handle(server).facts().availability(null).reason();

        assertRefused(kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}"), 409,
                "The database cannot run on this server. " + reason, before);
    }

    @Test
    void switchToJsonWhileUnhealthyIsRefused() throws Exception {
        String copy = "The database has a problem, so WatchTower cannot copy it back to JSON files."
                + " Use the recovery buttons instead.";
        for (StorageHealth.Cause cause : StorageHealth.Cause.values()) {
            sqliteMode();
            WatchtowerStorage.enterDegraded(cause, "forced for the test");
            String before = confText();

            assertRefused(kit.post("/api/storage/engine", "{\"engine\":\"json\"}"), 409, copy, before);

            WatchtowerStorage.close();
            WatchtowerStorage.resetHealthForTest();
            ImportBootKit.reset(server);
            Files.deleteIfExists(WatchtowerFiles.database(server));
        }
    }

    @Test
    void recoveryWritesKey() throws Exception {
        Map<String, String> expected = Map.of(
                "restore", "Asked to restore the database from the last backup at the next restart.",
                "new", "Asked to start a new database at the next restart.",
                "json", "Asked to go back to JSON files at the next restart.");
        Path backup = WatchtowerFiles.root(server).resolve("backups").resolve("latest-safe-backup.db");
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            sqliteMode();
            Files.createDirectories(backup.getParent());
            Files.write(backup, new byte[] {1});
            WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
            int rowsBefore = kit.storageRows().size();

            StorageRoutesKit.Reply reply = kit.post("/api/storage/recovery",
                    "{\"action\":\"" + entry.getKey() + "\"}");

            assertEquals(200, reply.code(), entry.getKey());
            assertEquals(entry.getKey(), conf().get("STORAGE_RECOVERY"));
            List<AuditEvent> rows = kit.storageRows();
            assertEquals(rowsBefore + 1, rows.size());
            assertEquals("storage_recovery", rows.get(rows.size() - 1).event());
            assertEquals(entry.getValue(), rows.get(rows.size() - 1).detail());

            WatchtowerStorage.close();
            WatchtowerStorage.resetHealthForTest();
            ImportBootKit.reset(server);
            Files.deleteIfExists(WatchtowerFiles.database(server));
        }
    }

    @Test
    void recoveryWhileHealthyIsRefused() throws Exception {
        sqliteMode();
        String before = confText();

        assertRefused(kit.post("/api/storage/recovery", "{\"action\":\"new\"}"), 409,
                "The database is working. Recovery is only for a database with a problem.", before);
    }

    @Test
    void restoreWithNoBackupIsRefused() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.DAMAGED, "forced for the test");
        String before = confText();

        assertRefused(kit.post("/api/storage/recovery", "{\"action\":\"restore\"}"), 409,
                "There is no backup to restore yet.", before);
    }

    @Test
    void fullDetailWritesHours() throws Exception {
        sqliteMode();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/full-detail", "{\"hours\":168}");

        assertEquals(200, reply.code());
        assertEquals("168", conf().get("LIVE_RAW_HOURS"));
        assertEquals(168, reply.body().get("fullDetailPendingHours").getAsInt());
        assertEquals("storage_full_detail", kit.storageRows().get(0).event());
        assertEquals("Set the full-detail window to 7 days, from the next restart.",
                kit.storageRows().get(0).detail());
    }

    @Test
    void fullDetailOneDayIsSingular() throws Exception {
        sqliteMode();
        ImportBootKit.conf(server, confText() + "LIVE_RAW_HOURS=72\n");

        assertEquals(200, kit.post("/api/storage/full-detail", "{\"hours\":24}").code());

        assertEquals("Set the full-detail window to 1 day, from the next restart.",
                kit.storageRows().get(0).detail());
    }

    @Test
    void fullDetailInJsonModeIsRefused() throws Exception {
        jsonMode();
        String before = confText();

        assertRefused(kit.post("/api/storage/full-detail", "{\"hours\":72}"), 409,
                "JSON files always keep 1 day of full detail. Switch to the database to keep more.", before);
    }

    @Test
    void fullDetailUnlistedValueIsRefused() throws Exception {
        sqliteMode();
        String before = confText();
        String copy = StorageRoutes.FOURTEEN_DAYS_OFFERED ? "Pick 1, 3, 7 or 14 days." : "Pick 1, 3 or 7 days.";

        assertRefused(kit.post("/api/storage/full-detail", "{\"hours\":100}"), 409, copy, before);
    }

    @Test
    void fourteenDaysFollowsTheSpeedFlag() throws Exception {
        sqliteMode();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/full-detail", "{\"hours\":336}");

        assertEquals(StorageRoutes.FOURTEEN_DAYS_OFFERED ? 200 : 409, reply.code());
    }

    @Test
    void badBodyIs400() throws Exception {
        jsonMode();
        String before = confText();
        String copy = "WatchTower could not read that request.";

        assertRefused(kit.post("/api/storage/engine", "{nope"), 400, copy, before);
        assertRefused(kit.post("/api/storage/engine", "{\"engine\":\"mongo\"}"), 400, copy, before);
        assertRefused(kit.post("/api/storage/engine", ""), 400, copy, before);
        assertRefused(kit.post("/api/storage/engine", "{\"engine\":7}"), 400, copy, before);
        assertRefused(kit.post("/api/storage/recovery", "{\"action\":\"wipe\"}"), 400, copy, before);
        assertRefused(kit.post("/api/storage/full-detail", "{\"hours\":\"72\"}"), 400, copy, before);
        assertRefused(kit.post("/api/storage/full-detail", "{\"hours\":72.5}"), 400, copy, before);
    }

    @Test
    void confWriteFailureChangesNothing() throws Exception {
        jsonMode();
        String before = confText();
        // the write seam, not file permissions: a read-only file does not stop a rename on Linux
        WatchtowerConfWriter.afterTempWrittenForTest = () -> {
            throw new java.io.IOException("conf not writable");
        };
        try {
            StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}");

            assertEquals(500, reply.code());
            assertEquals("WatchTower could not save watchtower.conf. Nothing was changed.",
                    reply.body().get("error").getAsString());
            assertEquals(before, confText());
            assertEquals(0, kit.storageRows().size());
        } finally {
            WatchtowerConfWriter.afterTempWrittenForTest = null;
        }
    }

    @Test
    void twoSwitchesAtOnceBookOneSwitchAndOneAuditRow() throws Exception {
        for (int round = 0; round < 15; round++) {
            kit.close();
            WatchtowerStorage.close();
            kit = new StorageRoutesKit(server);
            jsonMode();
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                List<java.util.concurrent.Future<Integer>> codes = new java.util.ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    codes.add(pool.submit(() -> {
                        go.await();
                        return kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}").code();
                    }));
                }
                go.countDown();
                List<Integer> got = new java.util.ArrayList<>();
                for (java.util.concurrent.Future<Integer> f : codes) {
                    got.add(f.get());
                }
                java.util.Collections.sort(got);
                assertEquals(List.of(200, 409), got, "round " + round);
                assertEquals(1, kit.storageRows().size(), "round " + round);
            } finally {
                pool.shutdownNow();
            }
            Files.deleteIfExists(WatchtowerFiles.auditLog(server));
        }
    }

    @Test
    void confWriteThatDiesHalfwayLeavesTheConfAsItWas() throws Exception {
        jsonMode();
        String before = confText();
        WatchtowerConfWriter.afterTempWrittenForTest = () -> {
            throw new java.io.IOException("disk full");
        };
        try {
            StorageRoutesKit.Reply reply = kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}");

            assertEquals(500, reply.code());
            assertEquals(before, confText());
            assertEquals(0, kit.storageRows().size());
            try (var files = Files.list(WatchtowerPaths.confPath(server).getParent())) {
                assertEquals(0, files.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(),
                        "the temporary file must be removed");
            }
        } finally {
            WatchtowerConfWriter.afterTempWrittenForTest = null;
        }
    }

    @Test
    void crossSiteAndNonJsonPostsGet403ForEachRoute() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        String before = confText();
        java.util.List<Map<String, String>> attacks = java.util.List.of(
                Map.of("Origin", "http://evil.test"),
                Map.of("Sec-Fetch-Site", "cross-site"),
                Map.of("Content-Type", "text/plain"));
        for (Map<String, String> headers : attacks) {
            for (int i = 0; i < WRITE_PATHS.length; i++) {
                StorageRoutesKit.Reply reply = kit.postWith(WRITE_PATHS[i], WRITE_BODIES[i], headers);
                assertEquals(403, reply.code(), headers + " " + WRITE_PATHS[i]);
                assertEquals(before, confText(), headers + " " + WRITE_PATHS[i]);
            }
        }
        assertEquals(0, kit.storageRows().size());
    }

    @Test
    void sameOriginBrowserPostIsAccepted() throws Exception {
        jsonMode();
        StorageRoutesKit.Reply reply = kit.postWith("/api/storage/engine", "{\"engine\":\"sqlite\"}",
                Map.of("Sec-Fetch-Site", "same-origin"));
        assertEquals(200, reply.code());
    }

    @Test
    void adminGets403AndViewerGets403() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        String before = confText();
        for (String role : new String[] {"admin", "viewer"}) {
            for (int i = 0; i < WRITE_PATHS.length; i++) {
                StorageRoutesKit.Reply reply = kit.post(WRITE_PATHS[i], WRITE_BODIES[i], role);
                assertEquals(403, reply.code(), role + " " + WRITE_PATHS[i]);
                assertEquals(before, confText(), role + " " + WRITE_PATHS[i]);
            }
        }
        assertEquals(0, kit.storageRows().size());
    }

    @Test
    void getOnAWriteRouteIs405() throws Exception {
        jsonMode();
        String before = confText();
        for (String path : WRITE_PATHS) {
            StorageRoutesKit.Reply reply = kit.send("GET", path, null, "owner");
            assertEquals(405, reply.code(), path);
            // R65 T1: the route policy answers the wrong method, with its JSON error.
            assertEquals("method_not_allowed", reply.body().get("error").getAsString(), path);
        }
        assertEquals(before, confText());
        assertEquals(0, kit.storageRows().size());
    }

    private Path latestBackupFile() {
        return WatchtowerFiles.root(server).resolve("backups").resolve("latest-safe-backup.db");
    }

    @Test
    void documentHasLatestBackupNullWhenMissing() throws Exception {
        sqliteMode();

        assertTrue(StorageApi.document(server).get("latestBackup").isJsonNull());
        assertTrue(StorageApi.document(server).get("recoveryPending").isJsonNull());
    }

    @Test
    void documentHasLatestBackupWhenPresent() throws Exception {
        sqliteMode();
        Files.createDirectories(latestBackupFile().getParent());
        Files.write(latestBackupFile(), new byte[] {1});
        Files.setLastModifiedTime(latestBackupFile(), java.nio.file.attribute.FileTime.from(
                java.time.Instant.parse("2026-10-20T08:30:00Z")));

        com.google.gson.JsonObject backup = StorageApi.document(server).getAsJsonObject("latestBackup");

        assertEquals("latest-safe-backup.db", backup.get("file").getAsString());
        assertEquals("2026-10-20T08:30:00Z", backup.get("at").getAsString());
    }

    @Test
    void recoveryPendingShownAfterRequest() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");

        StorageRoutesKit.Reply reply = kit.post("/api/storage/recovery", "{\"action\":\"new\"}");

        assertEquals(200, reply.code());
        assertEquals("new", reply.body().get("recoveryPending").getAsString());
        assertEquals("new", StorageApi.document(server).get("recoveryPending").getAsString());
    }

    @Test
    void secondRecoveryIs409() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        assertEquals(200, kit.post("/api/storage/recovery", "{\"action\":\"new\"}").code());
        String before = confText();
        int rowsBefore = kit.storageRows().size();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/recovery", "{\"action\":\"json\"}");

        assertEquals(409, reply.code());
        assertEquals("A recovery is already waiting for the next restart.", reply.body().get("error").getAsString());
        assertEquals(before, confText());
        assertEquals(rowsBefore, kit.storageRows().size());
    }

    @Test
    void nonOwnerGetsStorageCopy() throws Exception {
        sqliteMode();
        // R65 T1: the refusal comes from the route row, so the admin and the viewer hear different words.
        for (String[] case_ : new String[][] {{"admin", "owner_required"}, {"viewer", "read_only_account"}}) {
            StorageRoutesKit.Reply reply = kit.post("/api/storage/full-detail", "{\"hours\":72}", case_[0]);

            assertEquals(403, reply.code(), case_[0]);
            assertEquals(case_[1], reply.body().get("error").getAsString(), case_[0]);
        }
    }

    @Test
    void lastMoveMessageHasNoAbsolutePath() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
        String secret = WatchtowerFiles.root(server).resolve("incidents").toString();
        WatchtowerStorage.exportStopForTest = s -> {
            throw new IllegalStateException("cannot write " + secret);
        };
        try {
            open();
        } finally {
            WatchtowerStorage.exportStopForTest = null;
        }

        // the failed export stays on the database, so the document still shows the import; the export message
        // is what lastMove holds once the server is on JSON files
        String message = WatchtowerStorage.handle(server).facts().lastExport().message();

        assertFalse(message.contains(server.toString()), message);
        assertTrue(message.contains("watchtower/incidents"), message);
    }

    @Test
    void unavailableReasonHidesServerPaths() {
        String path = server.resolve("watchtower").resolve(".native").toString();

        String reason = WatchtowerStorage.reasonFor(server, dev.mcstatus.watchtower.core.storage.SqliteStartException
                .Reason.OTHER, "could not use " + path);

        assertFalse(reason.contains(server.toString()), reason);
        assertTrue(reason.contains("watchtower/.native"), reason);
    }

    @Test
    void hidePathsAlsoCoversABarePath() {
        String root = server.resolve("watchtower").toString();

        assertEquals("cannot open watchtower now", WatchtowerStorage.hidePaths(server, "cannot open " + root + " now"));
        assertEquals("in the server folder now", WatchtowerStorage.hidePaths(server, "in " + server + " now"));
    }

    @Test
    void recoveryPendingIgnoresValuesBootDoesNotRecognise() throws Exception {
        sqliteMode();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        ImportBootKit.conf(server, confText() + "STORAGE_RECOVERY=restore garbage\n");

        assertTrue(StorageApi.document(server).get("recoveryPending").isJsonNull());
        assertEquals(200, kit.post("/api/storage/recovery", "{\"action\":\"new\"}").code());

        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_RECOVERY=restore by alice\n");
        assertEquals("restore", StorageApi.document(server).get("recoveryPending").getAsString());
    }

    @Test
    void sameFullDetailWritesNoAudit() throws Exception {
        sqliteMode();
        String before = confText();

        StorageRoutesKit.Reply reply = kit.post("/api/storage/full-detail", "{\"hours\":24}");

        assertEquals(200, reply.code());
        assertEquals(24, reply.body().get("fullDetailHours").getAsInt());
        assertEquals(before, confText());
        assertEquals(0, kit.storageRows().size());

        // a pending value is a real change when the running value is picked again
        assertEquals(200, kit.post("/api/storage/full-detail", "{\"hours\":168}").code());
        assertEquals(1, kit.storageRows().size());
        assertEquals(200, kit.post("/api/storage/full-detail", "{\"hours\":168}").code());
        assertEquals(1, kit.storageRows().size());
        assertEquals(200, kit.post("/api/storage/full-detail", "{\"hours\":24}").code());
        assertEquals(2, kit.storageRows().size());
        assertEquals("24", conf().get("LIVE_RAW_HOURS"));
    }

    @Test
    void writeRoutesAreSelfAudited() throws Exception {
        Path serverPath = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(serverPath)) {
            serverPath = Path.of("watchtower-neoforge-common").resolve(serverPath);
        }
        String server = Files.readString(serverPath);
        for (String route : WRITE_PATHS) {
            assertFalse(server.contains("ctx(\"" + route + "\""), route + " is still a ctx line");
        }

        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/StorageRoutes.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String src = Files.readString(path);
        for (String route : WRITE_PATHS) {
            int at = src.indexOf("\"" + route + "\"");
            int handler = src.indexOf("StorageRoutes::", at);
            assertTrue(at >= 0 && handler > at, route);
            String row = src.substring(at, handler);
            assertTrue(row.contains("true, true, true, false"), route + " " + row);
        }
        int run = src.indexOf("private static void run(");
        String runBody = src.substring(run, src.indexOf("\n    }", run));
        assertFalse(runBody.contains("api_write"), runBody);
    }

    /** R51 T5e-2 (D29): the recovery route reads health from the handle. A handle that is degraded allows recovery. */
    @Test
    void recoveryReadsHealthFromTheHandle() throws Exception {
        sqliteMode();
        Path backup = WatchtowerFiles.root(server).resolve("backups").resolve("latest-safe-backup.db");
        Files.createDirectories(backup.getParent());
        Files.write(backup, new byte[] {1});
        WatchtowerStorage.resetHealthForTest();
        dev.mcstatus.watchtower.core.storage.StorageHandles.of(server).health().enter(
                StorageHealth.Cause.STOPPED_SAVING, "set on the handle only", java.time.Instant.now());

        StorageRoutesKit.Reply reply = kit.post("/api/storage/recovery", "{\"action\":\"new\"}");

        assertEquals(200, reply.code());
        assertEquals("new", conf().get("STORAGE_RECOVERY"));
    }
}
