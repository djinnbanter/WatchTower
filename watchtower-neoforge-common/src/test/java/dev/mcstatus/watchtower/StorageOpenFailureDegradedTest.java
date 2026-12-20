package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Spec Q1: once a server has moved to the database, an open that fails never goes back to JSON. */
class StorageOpenFailureDegradedTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private static StorageOpenResult failed(SqliteStartException.Reason reason) {
        return new StorageOpenResult(null, reason, "forced for the test", false, null, null);
    }

    private void giveServerADatabase() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
    }

    @Test
    void movedServerWhoseOpenFailsGoesDegradedNotJson() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        giveServerADatabase();
        WatchtowerStorage.engineOpenForTest = request -> failed(SqliteStartException.Reason.LIBRARY_BAD);

        open();

        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, WatchtowerStorage.health().orElseThrow().cause());
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS) instanceof dev.mcstatus.watchtower.core.ops.InMemoryOpsStore);
        assertEquals("sqlite", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
    }

    @Test
    void firstSwitchWithNoDatabaseStillFallsBackToJson() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        WatchtowerStorage.engineOpenForTest = request -> failed(SqliteStartException.Reason.LIBRARY_BAD);

        open();

        assertFalse(WatchtowerStorage.degraded());
        assertNull(WatchtowerStorage.engine());
        assertEquals(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.JSON, WatchtowerStorage.handle(server).engine());
        assertFalse(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS)
                instanceof dev.mcstatus.watchtower.core.storage.MemoryBacked);
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_IMPORT", ""));
        String notice = StorageNotices.current().orElseThrow();
        assertTrue(notice.startsWith("WatchTower could not move its records into the database, so it is still using"
                + " JSON files. Nothing was lost. "), notice);
        assertTrue(notice.endsWith("."), notice);
    }

    @Test
    void lockHeldOnMovedServerGoesDegraded() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        giveServerADatabase();
        WatchtowerStorage.engineOpenForTest = request -> failed(SqliteStartException.Reason.LOCK_HELD);

        open();

        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, WatchtowerStorage.health().orElseThrow().cause());
        assertTrue(Files.exists(WatchtowerFiles.database(server)), "the database is not touched");
    }

    @Test
    void pendingImportOnAnExistingDatabaseThatWillNotOpenKeepsTheFile() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        giveServerADatabase();
        WatchtowerStorage.engineOpenForTest = request -> failed(SqliteStartException.Reason.LOCK_HELD);

        open();

        assertTrue(Files.exists(WatchtowerFiles.database(server)), "a file this boot did not make is never deleted");
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
    }

    @Test
    void backupAndMigrationFailuresOfferNoRecoveryKey() throws Exception {
        for (SqliteStartException.Reason reason : new SqliteStartException.Reason[] {
                SqliteStartException.Reason.NO_SPACE_FOR_BACKUP, SqliteStartException.Reason.BACKUP_FAILED,
                SqliteStartException.Reason.MIGRATION_FAILED}) {
            ImportBootKit.reset(server);
            ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
            giveServerADatabase();
            WatchtowerStorage.engineOpenForTest = request -> failed(reason);
            WatchtowerStorageTest.RecordingLogger log = new WatchtowerStorageTest.RecordingLogger();

            WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(), log);

            assertTrue(WatchtowerStorage.degraded(), reason.toString());
            String detail = WatchtowerStorage.health().orElseThrow().detail();
            assertFalse(detail.contains("STORAGE_RECOVERY"), reason + ": " + detail);
            assertFalse(detail.contains("nothing new is saved"), reason + " must not repeat the saves-nothing tail: " + detail);
            assertTrue(detail.contains("keeps watching from memory"), reason + ": " + detail);
            assertEquals(1, log.entries.size(), log.entries.toString());
            assertFalse(log.entries.get(0).text().contains("STORAGE_RECOVERY"), log.entries.toString());
        }
    }

    @Test
    void heldLockOffersNoRecoveryKey() throws Exception {
        long self = ProcessHandle.current().pid();
        String[][] cases = {
                {"4242", "Another WatchTower process (PID 4242) has this world's database open. Stop it, then start"
                        + " the server again."},
                {"-1", "Another process has this world's database open. Stop it, then start the server again."},
                {String.valueOf(self), "This server already has the world's database open."}};
        for (String[] c : cases) {
            ImportBootKit.reset(server);
            ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
            giveServerADatabase();
            WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null,
                    SqliteStartException.Reason.LOCK_HELD, "forced for the test", false, null, null,
                    Long.parseLong(c[0]));
            WatchtowerStorageTest.RecordingLogger log = new WatchtowerStorageTest.RecordingLogger();

            WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(), log);

            assertTrue(WatchtowerStorage.degraded(), c[0]);
            String detail = WatchtowerStorage.health().orElseThrow().detail();
            assertTrue(detail.startsWith(c[1]), c[0] + ": " + detail);
            assertFalse(detail.contains("STORAGE_RECOVERY"), c[0] + ": " + detail);
            assertFalse(detail.contains("To recover"), c[0] + ": " + detail);
            assertEquals(1, log.entries.size(), log.entries.toString());
            assertFalse(log.entries.get(0).text().contains("STORAGE_RECOVERY"), log.entries.toString());
            assertTrue(Files.exists(WatchtowerFiles.database(server)), "the database is not touched");
        }
    }
}
