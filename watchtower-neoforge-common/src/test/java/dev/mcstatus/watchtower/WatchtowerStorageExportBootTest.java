package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchtowerStorageExportBootTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
        WatchtowerStorage.exportStopForTest = null;
        WatchtowerStorage.driverLoaded = null;
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private Path root() {
        return WatchtowerFiles.root(server);
    }

    /** A server that already lives in the database: a real import boot, then a clean stop. */
    private void databaseServer() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
        assertNotNull(WatchtowerStorage.engine());
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
    }

    private void askForExport() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
    }

    @Test
    void pendingExportWritesJsonAndDisablesDatabase() throws Exception {
        databaseServer();
        askForExport();

        open();

        assertNull(WatchtowerStorage.engine());
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertFalse(Files.exists(WatchtowerFiles.database(server)));
        assertTrue(Files.exists(root().resolve("watchtower.db.disabled")));
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_EXPORT", ""));
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        var move = WatchtowerStorage.handle(server).facts().lastMove().orElseThrow();
        assertEquals("export", move.kind());
        assertTrue(move.ok());
        assertTrue(StorageNotices.current().isEmpty());
        assertEquals(ImportBootKit.AUDIT_EVENTS, WatchtowerStorage.handle(server).audit().recent(100).size());
    }

    @Test
    void failedExportStaysOnDatabase() throws Exception {
        databaseServer();
        askForExport();
        WatchtowerStorage.exportStopForTest = s -> {
            if (s == Source.AUDIT) {
                throw new IllegalStateException("disk went away");
            }
        };

        open();

        assertNotNull(WatchtowerStorage.engine());
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertEquals("sqlite", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_EXPORT", ""));
        String notice = StorageNotices.current().orElseThrow();
        assertTrue(notice.startsWith("WatchTower could not copy its records back to JSON files, so it is still"
                + " using the database. Nothing was lost. "), notice);
        assertTrue(notice.endsWith("."), notice);
        assertFalse(Files.exists(root().resolve(".export-staging")));
        assertTrue(Files.exists(WatchtowerFiles.database(server)));
    }

    @Test
    void leftoverStagingIsDiscardedOnNextExport() throws Exception {
        databaseServer();
        Path staging = Files.createDirectories(root().resolve(".export-staging").resolve("incidents"));
        Files.writeString(staging.resolve("junk.json"), "{}");
        Files.writeString(root().resolve(".export-staging").resolve(WatchtowerFiles.OPS_CACHE_FILENAME), "{half");
        askForExport();

        open();

        assertFalse(Files.exists(root().resolve(".export-staging")));
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.INCIDENTS_DIR).resolve("junk.json")));
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertEquals(ImportBootKit.INCIDENTS, WatchtowerStorage.handle(server).incidents().listSummaries(50).size());
    }

    @Test
    void jsonBootWithoutPendingNeverLoadsTheDriver() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        WatchtowerStorage.driverLoaded = () -> {
            asked.incrementAndGet();
            return false;
        };
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        ImportBootKit.writeJsonRecords(server);

        open();

        assertEquals(0, asked.get());
        assertNull(WatchtowerStorage.engine());
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
    }
}
