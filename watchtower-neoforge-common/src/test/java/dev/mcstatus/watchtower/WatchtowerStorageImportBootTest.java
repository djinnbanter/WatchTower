package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteEngine;
import dev.mcstatus.watchtower.core.storage.StorageImport;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchtowerStorageImportBootTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
    }

    private WatchtowerStorageTest.RecordingLogger open() throws Exception {
        WatchtowerStorageTest.RecordingLogger log = new WatchtowerStorageTest.RecordingLogger();
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(), log);
        return log;
    }

    private Path root() {
        return WatchtowerFiles.root(server);
    }

    private long stampFolders() throws Exception {
        Path backup = root().resolve(".migration-backup");
        if (!Files.isDirectory(backup)) {
            return 0;
        }
        try (Stream<Path> list = Files.list(backup)) {
            return list.count();
        }
    }

    @Test
    void pendingImportRunsBeforeWriterAndStoresSeeTheData() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);

        open();

        assertNotNull(WatchtowerStorage.engine());
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertEquals(ImportBootKit.AUDIT_EVENTS, WatchtowerStorage.handle(server).audit().recent(100).size());
        assertEquals(ImportBootKit.INCIDENTS, WatchtowerStorage.handle(server).incidents().listSummaries(50).size());
        assertEquals(ImportBootKit.REPORTS, WatchtowerStorage.handle(server).reports().listReports().size());
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_IMPORT", ""));
        assertEquals(1, stampFolders());
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.AUDIT_LOG_FILENAME)));
        assertTrue(StorageNotices.current().isEmpty());
    }

    @Test
    void secondBootDoesNotImportAgain() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        open();
        WatchtowerStorage.close();

        // an old file turns up again and the key is not set: it must not be read
        Files.writeString(root().resolve(WatchtowerFiles.OPS_CACHE_FILENAME),
                "{\"schema_version\":3,\"issues_live\":[{\"id\":\"X\",\"key\":\"X\"}]}");
        open();

        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
    }

    @Test
    void pendingAfterCommitPointOnlyFinishesMoves() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        // the process died after the commit point and before the moves: build that state by hand
        var request = dev.mcstatus.watchtower.core.storage.SqliteOpenRequest
                .defaults(root(), ImportBootKit.realSource())
                .withNativeDir(ImportBootKit.nativeDir());
        SqliteEngine first = dev.mcstatus.watchtower.core.storage.SqliteEngine.open(request).engine();
        assertNotNull(first);
        StorageImport.run(first.connection(), server, Instant.now(), s -> {
        });
        first.close();
        assertTrue(Files.exists(root().resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));

        open();

        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertEquals(ImportBootKit.AUDIT_EVENTS, WatchtowerStorage.handle(server).audit().recent(100).size());
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
        assertEquals(1, stampFolders());
        assertEquals("", ImportBootKit.readConf(server).getOrDefault("STORAGE_IMPORT", ""));
    }

    @Test
    void stopMidImportThenBootGivesExactTotals() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        WatchtowerStorage.importStopForTest = s -> {
            if (s == Source.STATE) {
                throw new IllegalStateException("stop");
            }
        };

        open();

        assertNull(WatchtowerStorage.engine());
        assertTrue(StorageNotices.current().isPresent());
        assertFalse(Files.exists(WatchtowerFiles.database(server)));
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));

        WatchtowerStorage.importStopForTest = null;
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        open();

        assertNotNull(WatchtowerStorage.engine());
        assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
        assertEquals(ImportBootKit.AUDIT_EVENTS, WatchtowerStorage.handle(server).audit().recent(100).size());
        assertEquals(ImportBootKit.INCIDENTS, WatchtowerStorage.handle(server).incidents().listSummaries(50).size());
    }

    @Test
    void failureAfterTheCommitPointKeepsTheDatabaseAndSqlite() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        // the conf cannot be written once the records are in: the import is already committed by then
        // the write seam, not file permissions: a read-only file does not stop a rename on Linux
        WatchtowerConfWriter.afterTempWrittenForTest = () -> {
            throw new java.io.IOException("conf not writable");
        };
        try {
            open();

            assertNotNull(WatchtowerStorage.engine(), "the imported database stays open");
            assertTrue(Files.exists(WatchtowerFiles.database(server)));
            assertEquals(ImportBootKit.ISSUES, ImportBootKit.issueCount(server));
            assertEquals("sqlite", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
            assertEquals("pending", ImportBootKit.readConf(server).get("STORAGE_IMPORT"),
                    "the key stays so the next boot finishes the moves");
        } finally {
            WatchtowerConfWriter.afterTempWrittenForTest = null;
        }
    }

    @Test
    void pendingKeyWithACommittedDatabaseThatWillNotOpenStaysOnSqlite() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        ImportBootKit.writeJsonRecords(server);
        var request = dev.mcstatus.watchtower.core.storage.SqliteOpenRequest
                .defaults(root(), ImportBootKit.realSource())
                .withNativeDir(ImportBootKit.nativeDir());
        SqliteEngine first = dev.mcstatus.watchtower.core.storage.SqliteEngine.open(request).engine();
        assertNotNull(first);
        StorageImport.run(first.connection(), server, Instant.now(), s -> {
        });
        first.close();
        // that earlier boot had already moved a file
        Files.createDirectories(root().resolve(".migration-backup").resolve("2026-10-24-120000"));
        long size = Files.size(WatchtowerFiles.database(server));
        WatchtowerStorage.engineOpenForTest = r -> new dev.mcstatus.watchtower.core.storage.StorageOpenResult(null,
                dev.mcstatus.watchtower.core.storage.SqliteStartException.Reason.LOCK_HELD,
                "another process has it", false, null, null);

        open();

        assertEquals("sqlite", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertEquals("pending", ImportBootKit.readConf(server).get("STORAGE_IMPORT"));
        assertEquals(size, Files.size(WatchtowerFiles.database(server)));
        assertTrue(WatchtowerStorage.degraded());
    }
}
