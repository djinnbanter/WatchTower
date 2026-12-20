package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageApiTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        LiveMetricsService.runningRawHours = 24;
        WatchtowerStorage.resetAvailabilityForTest();
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private void importBoot() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
    }

    /** D15 / Q1: a start-up check that ran out of time is health "unknown" with one calm note, never an Issues row. */
    @Test
    void healthIsUnknownWhenTheStartupCheckRanOutOfTime() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.StorageNotices.clear();
        WatchtowerStorage.engineOpenForTest = req -> dev.mcstatus.watchtower.core.storage.StorageTestHooks
                .openWithEndlessCheck(req.withQuickCheckCapMs(200));
        open();

        JsonObject health = StorageApi.document(server).getAsJsonObject("health");

        assertEquals("unknown", health.get("state").getAsString());
        assertEquals("Database health unknown: the start-up check ran out of time. WatchTower is saving normally"
                + " and checks again next start.", health.get("note").getAsString());
        assertTrue(health.get("cause").isJsonNull());
        assertTrue(dev.mcstatus.watchtower.core.storage.StorageNotices.current().isEmpty(),
                "no Issues or Overview warning for a timed-out check");
        assertTrue(WatchtowerStorage.health().isEmpty(), "not degraded: saving continues");
    }

    @Test
    void healthIsOkWithNoNoteWhenTheCheckFinished() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();

        JsonObject health = StorageApi.document(server).getAsJsonObject("health");

        assertEquals("ok", health.get("state").getAsString());
        assertFalse(health.has("note"));
    }

    @Test
    void jsonModeShape() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        ImportBootKit.writeJsonRecords(server);
        open();

        JsonObject doc = StorageApi.document(server);

        Set<String> keys = new TreeSet<>(doc.keySet());
        assertEquals(new TreeSet<>(Set.of("engine", "pending", "health", "usage", "lastMove", "importSkipped",
                "migrationBackups", "javaNativeAccessNote", "fullDetailHours", "fullDetailPendingHours",
                "fullDetailChoices", "sqliteAvailable", "sqliteUnavailableReason", "latestBackup", "recoveryPending")),
                keys);
        assertEquals("json", doc.get("engine").getAsString());
        assertTrue(doc.get("pending").isJsonNull());
        assertEquals("ok", doc.getAsJsonObject("health").get("state").getAsString());
        assertFalse(doc.getAsJsonObject("usage").has("databaseBytes"));
        assertEquals(0, doc.getAsJsonArray("importSkipped").size());
        assertTrue(doc.get("lastMove").isJsonNull());
        assertEquals(0, doc.getAsJsonArray("migrationBackups").size());
        assertFalse(doc.get("javaNativeAccessNote").getAsBoolean());
    }

    @Test
    void sqliteModeShape() throws Exception {
        importBoot();

        JsonObject doc = StorageApi.document(server);

        assertEquals("sqlite", doc.get("engine").getAsString());
        assertTrue(doc.getAsJsonObject("usage").get("databaseBytes").getAsLong() > 0);
        assertEquals("import", doc.getAsJsonObject("lastMove").get("kind").getAsString());
        assertTrue(doc.getAsJsonObject("lastMove").get("ok").getAsBoolean());
        assertEquals(1, doc.getAsJsonArray("migrationBackups").size());
        JsonObject backup = doc.getAsJsonArray("migrationBackups").get(0).getAsJsonObject();
        assertTrue(backup.get("bytes").getAsLong() > 0);
        assertFalse(backup.get("folder").getAsString().isBlank());
        assertEquals("ok", doc.getAsJsonObject("health").get("state").getAsString());
    }

    @Test
    void degradedModeShape() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null,
                SqliteStartException.Reason.LIBRARY_BAD, "forced for the test", false, null, null);
        open();

        JsonObject health = StorageApi.document(server).getAsJsonObject("health");

        assertEquals("degraded", health.get("state").getAsString());
        assertEquals("STOPPED_SAVING", health.get("cause").getAsString());
        assertFalse(health.get("since").isJsonNull());
        assertEquals("sqlite", StorageApi.document(server).get("engine").getAsString());
    }

    @Test
    void pendingIsReadFromConf() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        // no database, so the export boot clears the key; the key is set again afterwards, as a request would
        open();
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");

        assertEquals("export", StorageApi.document(server).get("pending").getAsString());
    }

    @Test
    void javaNoteFollowsVersion() throws Exception {
        importBoot();

        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 24);
        assertTrue(StorageApi.document(server).get("javaNativeAccessNote").getAsBoolean());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        assertFalse(StorageApi.document(server).get("javaNativeAccessNote").getAsBoolean());
    }

    @Test
    void fullDetailFieldsInSqliteMode() throws Exception {
        importBoot();
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nLIVE_RAW_HOURS=168\n");
        LiveMetricsService.runningRawHours = 168;

        JsonObject doc = StorageApi.document(server);

        assertEquals(168, doc.get("fullDetailHours").getAsInt());
        assertTrue(doc.get("fullDetailPendingHours").isJsonNull());
    }

    @Test
    void fullDetailPendingWhenConfDiffers() throws Exception {
        importBoot();
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nLIVE_RAW_HOURS=72\n");
        LiveMetricsService.runningRawHours = 168;

        JsonObject doc = StorageApi.document(server);

        assertEquals(168, doc.get("fullDetailHours").getAsInt());
        assertEquals(72, doc.get("fullDetailPendingHours").getAsInt());
    }

    @Test
    void fullDetailPendingAlwaysNullInJsonMode() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nLIVE_RAW_HOURS=168\n");
        open();

        JsonObject doc = StorageApi.document(server);

        assertEquals(24, doc.get("fullDetailHours").getAsInt());
        assertTrue(doc.get("fullDetailPendingHours").isJsonNull());
    }

    @Test
    void choicesFollowTheSpeedFlag() throws Exception {
        assertEquals("[24,72,168,336]", StorageApi.fullDetailChoices(true).toString());
        assertEquals("[24,72,168]", StorageApi.fullDetailChoices(false).toString());
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();
        assertEquals(StorageApi.fullDetailChoices(StorageRoutes.FOURTEEN_DAYS_OFFERED),
                StorageApi.document(server).getAsJsonArray("fullDetailChoices"));
    }

    @Test
    void availabilityWhenDriverLoads() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();

        JsonObject doc = StorageApi.document(server);

        assertTrue(doc.get("sqliteAvailable").getAsBoolean());
        assertTrue(doc.get("sqliteUnavailableReason").isJsonNull());
        assertFalse(Files.exists(WatchtowerFiles.database(server)));
    }

    @Test
    void availabilityWhenDriverFails() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), name -> null,
                new WatchtowerStorageTest.RecordingLogger());

        JsonObject doc = StorageApi.document(server);

        assertFalse(doc.get("sqliteAvailable").getAsBoolean());
        String reason = doc.get("sqliteUnavailableReason").getAsString();
        assertFalse(reason.isBlank());
        assertTrue(reason.endsWith("."), reason);
        assertFalse(Files.exists(WatchtowerFiles.database(server)));
    }

    @Test
    void routeNeedsLoginAndIsGetOnly() throws Exception {
        Path serverPath = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(serverPath)) {
            serverPath = Path.of("watchtower-neoforge-common").resolve(serverPath);
        }
        assertFalse(Files.readString(serverPath).contains("ctx(\"/api/storage\""));

        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/StorageRoutes.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String src = Files.readString(path);
        int rowAt = src.indexOf("\"/api/storage\"");
        int rowEnd = src.indexOf("StorageRoutes::handleStorage", rowAt);
        assertTrue(rowAt >= 0 && rowEnd > rowAt);
        String row = src.substring(rowAt, rowEnd);
        assertTrue(row.contains("\"GET\""), row);
        assertTrue(row.contains("Access.FULL_SESSION"), row);
        int start = src.indexOf("private static void handleStorage(");
        String method = src.substring(start, src.indexOf("\n    }", start));
        int ready = method.indexOf("req.server() == null");
        int send = method.indexOf("StorageApi.document(");
        assertTrue(ready >= 0 && send > ready, method);
    }

    /** R51 T5e-2 (D29): engine kind and health come from the world's storage handle, not from the statics. */
    @Test
    void engineAndHealthComeFromTheHandle() throws Exception {
        dev.mcstatus.watchtower.core.storage.StorageHandle handle =
                dev.mcstatus.watchtower.core.storage.StorageHandles.of(server);
        try {
            assertEquals("json", StorageApi.document(server).get("engine").getAsString());
            handle.engine(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.SQLITE);
            handle.health().enter(dev.mcstatus.watchtower.core.storage.StorageHealth.Cause.DAMAGED, "test",
                    java.time.Instant.now());
            JsonObject doc = StorageApi.document(server);
            assertEquals("sqlite", doc.get("engine").getAsString());
            assertEquals("damaged", doc.getAsJsonObject("health").get("state").getAsString());
            assertTrue(StorageApi.onSqlite(server));
        } finally {
            handle.close();
        }
    }

    @Test
    void aWorldWithNoHandleReadsAsHealthyJson() {
        assertEquals("json", StorageApi.document(server).get("engine").getAsString());
        assertEquals("ok", StorageApi.document(server).getAsJsonObject("health").get("state").getAsString());
        assertFalse(StorageApi.onSqlite(server));
    }

    /** Fix round 1 (m2): after storage stops the world no longer reads as being on the database. */
    @Test
    void aStoppedWorldIsNotOnTheDatabase() {
        dev.mcstatus.watchtower.core.storage.StorageHandle handle =
                dev.mcstatus.watchtower.core.storage.StorageHandles.of(server);
        handle.engine(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.SQLITE);
        assertTrue(StorageApi.onSqlite(server));
        handle.close();
        assertFalse(StorageApi.onSqlite(server));
    }
}
