package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageExportTest {

    private static final Instant NOW = Instant.parse("2026-10-24T12:00:00Z");

    @TempDir
    Path server;

    private SqliteEngine engine;
    private JsonSourcesFixture.Expected expected;
    private Path watchtower;

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    /** A server that looks like SQLite mode: the records are in the database, the JSON files are moved aside. */
    private void sqliteServer() throws Exception {
        expected = JsonSourcesFixture.write(server);
        watchtower = WatchtowerFiles.root(server);
        StorageOpenResult res = SqliteEngine.open(SqliteOpenRequest.defaults(watchtower, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        engine = res.engine();
        StorageImport.run(engine.connection(), server, NOW.minusSeconds(3600), s -> {
        });
        StorageImport.moveToMigrationBackup(server, StorageImport.pathsToMove(server, List.of()), NOW.minusSeconds(3600));
    }

    private StorageExport.Result run() throws Exception {
        return StorageExport.run(engine, server, NOW, () -> Long.MAX_VALUE, s -> {
        });
    }

    private Path staging() {
        return watchtower.resolve(StorageExport.STAGING);
    }

    @Test
    void allEightSourcesRoundTrip() throws Exception {
        sqliteServer();
        StorageExport.Result result = run();
        for (Source s : Source.values()) {
            StorageImport.Totals json = StorageImport.jsonTotals(server, s);
            assertEquals(json, StorageImport.dbTotals(engine.connection(), s), s.name());
            assertEquals(json, result.totals().get(s), s.name());
            if (expected.counts().containsKey(s)) {
                assertEquals(expected.counts().get(s), json.count(), s.name());
            }
        }
        assertFalse(Files.exists(staging()), "the staging folder is gone");
        assertNull(result.replacedFolder());
    }

    @Test
    void exportLeavesNoLockFileInTheServerFolder() throws Exception {
        sqliteServer();
        run();
        try (Stream<Path> all = Files.walk(watchtower)) {
            List<Path> locks = all.filter(p -> p.getFileName().toString().endsWith(".lock")
                    && !p.getFileName().toString().equals(WatchtowerFiles.DATABASE_FILENAME + ".lock")).toList();
            assertTrue(locks.isEmpty(), "no lock file moved in from staging (the open database's own lock is fine): " + locks);
        }
    }

    @Test
    void checkpointRunsBeforeRead() throws Exception {
        sqliteServer();
        AuditEvent extra = new AuditEvent(NOW.toString(), "late.row", "tester", "u1", "admin", "t", "d", "127.0.0.1", "ok");
        SqliteAuditDao.insertAndCap(engine.connection(), List.of(extra), NOW);
        Path wal = watchtower.resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(wal) && Files.size(wal) > 0,
                "the write must be waiting in the WAL for this test to mean anything");

        run();

        assertTrue(AuditLog.read(watchtower.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME), 5).stream()
                .anyMatch(e -> "late.row".equals(e.event())), "the newest row is in the exported file");
        assertTrue(!Files.exists(wal) || Files.size(wal) == 0, "the WAL was folded into the database");
    }

    @Test
    void backupIsWrittenWhenThereIsRoom() throws Exception {
        sqliteServer();
        StorageExport.Result result = run();
        assertNotNull(result.backup());
        assertEquals("before-export-" + StorageImport.stamp(NOW) + ".db", result.backup().getFileName().toString());
        assertEquals(watchtower.resolve("backups"), result.backup().getParent());
        try (java.sql.Connection copy = SqliteTestSupport.openFile(result.backup())) {
            assertEquals(expected.counts().get(Source.OPS),
                    StorageImport.dbTotals(copy, Source.OPS).count());
        }
    }

    @Test
    void backupSkippedOnLowDiskButExportContinues() throws Exception {
        sqliteServer();
        StorageExport.Result result = StorageExport.run(engine, server, NOW, () -> 1L, s -> {
        });
        assertNull(result.backup());
        assertFalse(Files.exists(watchtower.resolve("backups")) && listNames(watchtower.resolve("backups"))
                .stream().anyMatch(n -> n.startsWith("before-export-")));
        assertEquals(expected.counts().get(Source.AUDIT), StorageImport.jsonTotals(server, Source.AUDIT).count());
    }

    @Test
    void existingJsonFilesAreMovedAsideNotOverwritten() throws Exception {
        sqliteServer();
        Path stray = watchtower.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        byte[] strayBytes = "{\"stray\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(stray, strayBytes);

        StorageExport.Result result = run();

        assertNotNull(result.replacedFolder());
        assertEquals(watchtower.resolve(".migration-backup").resolve(StorageImport.stamp(NOW) + "-replaced"),
                result.replacedFolder());
        assertArrayEquals(strayBytes, Files.readAllBytes(result.replacedFolder().resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
        assertFalse(new String(Files.readAllBytes(stray), java.nio.charset.StandardCharsets.UTF_8).contains("stray"));
    }

    @Test
    void failureLeavesDatabaseAndNoStaging() throws Exception {
        sqliteServer();
        Map<Source, StorageImport.Totals> before = new java.util.EnumMap<>(Source.class);
        for (Source s : Source.values()) {
            before.put(s, StorageImport.dbTotals(engine.connection(), s));
        }
        StorageMoveException e = assertThrows(StorageMoveException.class,
                () -> StorageExport.run(engine, server, NOW, () -> Long.MAX_VALUE, s -> {
                    if (s == Source.AUDIT) {
                        throw new IllegalStateException("disk went away");
                    }
                }));
        org.junit.jupiter.api.Assertions.assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("disk went away", e.getCause().getMessage());
        assertTrue(e.getMessage().startsWith("Copying the "), e.getMessage());
        assertTrue(e.getMessage().endsWith(" failed (IllegalStateException: disk went away)."), e.getMessage());
        assertFalse(Files.exists(staging()), "staging is discarded");
        assertTrue(Files.exists(watchtower.resolve(WatchtowerFiles.DATABASE_FILENAME)));
        for (Source s : Source.values()) {
            assertEquals(before.get(s), StorageImport.dbTotals(engine.connection(), s), s.name());
        }
        assertFalse(Files.exists(watchtower.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME)));
        assertFalse(Files.exists(watchtower.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME)));
        assertFalse(Files.exists(watchtower.resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
    }

    @Test
    void stopPartWayRerunsCleanly() throws Exception {
        sqliteServer();
        Files.createDirectories(staging().resolve("incidents"));
        Files.writeString(staging().resolve(WatchtowerFiles.OPS_CACHE_FILENAME), "{half");
        Files.writeString(staging().resolve("incidents").resolve("junk.json"), "{}");

        StorageExport.discardStaging(watchtower);
        assertFalse(Files.exists(staging()));
        run();

        for (Source s : Source.values()) {
            assertEquals(StorageImport.dbTotals(engine.connection(), s), StorageImport.jsonTotals(server, s), s.name());
        }
        assertFalse(Files.exists(watchtower.resolve(WatchtowerFiles.INCIDENTS_DIR).resolve("junk.json")));
    }

    @Test
    void disabledNameIsStampedWhenTaken() throws Exception {
        Files.createDirectories(server.resolve("watchtower"));
        Path dir = server.resolve("watchtower");
        Files.writeString(dir.resolve("watchtower.db"), "db");
        Files.writeString(dir.resolve("watchtower.db-wal"), "wal");
        Files.writeString(dir.resolve("watchtower.db.disabled"), "older");

        Path moved = StorageExport.disableDatabase(dir, NOW);

        assertEquals("watchtower.db.disabled-" + StorageImport.stamp(NOW), moved.getFileName().toString());
        assertTrue(Files.exists(moved));
        assertTrue(Files.exists(dir.resolve("watchtower.db.disabled-" + StorageImport.stamp(NOW) + "-wal")));
        assertFalse(Files.exists(dir.resolve("watchtower.db")));
        assertEquals("older", Files.readString(dir.resolve("watchtower.db.disabled")));
    }

    @Test
    void disabledNameIsPlainWhenFree() throws Exception {
        Path dir = Files.createDirectories(server.resolve("watchtower"));
        Files.writeString(dir.resolve("watchtower.db"), "db");
        Path moved = StorageExport.disableDatabase(dir, NOW);
        assertEquals("watchtower.db.disabled", moved.getFileName().toString());
    }

    @Test
    void sideFileThatCannotMoveLeavesTheDatabaseUnderItsOwnName() throws Exception {
        Path dir = Files.createDirectories(server.resolve("watchtower"));
        Files.writeString(dir.resolve("watchtower.db"), "db");
        Files.writeString(dir.resolve("watchtower.db-wal"), "wal");
        Files.writeString(dir.resolve("watchtower.db-shm"), "shm");
        // a folder with something in it sits where the -wal file has to go
        Files.createDirectories(dir.resolve("watchtower.db.disabled-wal"));
        Files.writeString(dir.resolve("watchtower.db.disabled-wal").resolve("x"), "x");

        assertThrows(java.io.IOException.class, () -> StorageExport.disableDatabase(dir, NOW));

        assertEquals("db", Files.readString(dir.resolve("watchtower.db")));
        assertTrue(Files.exists(dir.resolve("watchtower.db-wal")));
        assertTrue(Files.exists(dir.resolve("watchtower.db-shm")));
        assertFalse(Files.exists(dir.resolve("watchtower.db.disabled")));
        assertFalse(Files.exists(dir.resolve("watchtower.db.disabled-shm")));
    }

    private static List<String> listNames(Path dir) throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).toList();
        }
    }
}
