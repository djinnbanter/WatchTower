package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteEngine;
import dev.mcstatus.watchtower.core.storage.SqliteOpenRequest;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The message the Issues list shows after a move that did not go through. */
class StorageIssueRowTest {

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

    @Test
    void failedImportRaisesOneRowWithTheCopy() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        WatchtowerStorage.freeBytesForTest = () -> 0L;

        open();

        String notice = StorageNotices.current().orElseThrow();
        assertEquals(String.format(WatchtowerStorage.IMPORT_FAILED_COPY,
                notice.substring(notice.indexOf("Nothing was lost. ") + "Nothing was lost. ".length())), notice);
        assertTrue(notice.contains("The disk is too full to copy the records."), notice);
        assertFalse(Files.exists(WatchtowerFiles.database(server)));
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertTrue(Files.exists(WatchtowerFiles.root(server).resolve(WatchtowerFiles.OPS_CACHE_FILENAME)),
                "the JSON files are untouched");
    }

    @Test
    void foreignDatabaseRaisesTheForeignRow() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        // a database WatchTower did not make: the right tables, no import marks
        SqliteEngine made = SqliteEngine.open(SqliteOpenRequest.defaults(WatchtowerFiles.root(server),
                ImportBootKit.realSource()).withNativeDir(ImportBootKit.nativeDir())).engine();
        assertNotNull(made);
        made.close();

        open();

        assertEquals(WatchtowerStorage.FOREIGN_DB_COPY, StorageNotices.current().orElseThrow());
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_IMPORT", ""));
        assertTrue(Files.exists(WatchtowerFiles.database(server)), "the database is kept");
        assertTrue(Files.exists(WatchtowerFiles.root(server).resolve(WatchtowerFiles.OPS_CACHE_FILENAME)),
                "the JSON files stay where they are");
        assertEquals(0, ImportBootKit.issueCount(server));
        assertNotNull(WatchtowerStorage.engine());
    }

    @Test
    void cleanNextBootClearsTheNotice() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        WatchtowerStorage.freeBytesForTest = () -> 0L;
        open();
        assertTrue(StorageNotices.current().isPresent());

        WatchtowerStorage.freeBytesForTest = null;
        open(); // the conf now says json and nothing is pending

        assertTrue(StorageNotices.current().isEmpty());
    }

    @Test
    void failedExportRaisesOneRowWithTheCopyAndTheNextBootClearsIt() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
        WatchtowerStorage.close();
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
        WatchtowerStorage.exportStopForTest = s -> {
            throw new IllegalStateException("disk went away");
        };

        open();

        String notice = StorageNotices.current().orElseThrow();
        String lead = "Nothing was lost. ";
        assertEquals(String.format(WatchtowerStorage.EXPORT_FAILED_COPY, notice.substring(notice.indexOf(lead) + lead.length())),
                notice);
        assertTrue(Files.exists(WatchtowerFiles.database(server)), "the database is kept");

        WatchtowerStorage.exportStopForTest = null;
        open(); // the conf now says sqlite and nothing is pending
        assertTrue(StorageNotices.current().isEmpty());
        WatchtowerStorage.exportStopForTest = null;
    }
}
