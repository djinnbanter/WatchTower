package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.StorageImport.Plan;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageImportSecondBootTest {

    private static final Instant NOW = Instant.parse("2026-10-24T12:30:45Z");

    @Test
    void planTable() {
        var none = new StorageImport.Marks(null, null);
        var started = new StorageImport.Marks("2026-10-24T12:00:00Z", null);
        var done = new StorageImport.Marks("2026-10-24T12:00:00Z", "2026-10-24T12:01:00Z");
        var blankDone = new StorageImport.Marks("2026-10-24T12:00:00Z", " ");
        assertEquals(Plan.IMPORT, StorageImport.plan(false, none));
        assertEquals(Plan.RESTART, StorageImport.plan(true, started));
        assertEquals(Plan.FINISH_MOVES, StorageImport.plan(true, done));
        assertEquals(Plan.KEEP_FOREIGN, StorageImport.plan(true, none));
        assertEquals(Plan.RESTART, StorageImport.plan(true, blankDone));
        assertFalse(none.started());
        assertTrue(done.done());
    }

    @Test
    void pendingWithDoneMarkOnlyFinishesMoves(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        List<Path> before = StorageSources.existingPaths(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.run(c, server, NOW, s -> {
            });
            Map<Source, StorageImport.Totals> totals = new EnumMap<>(Source.class);
            for (Source s : Source.values()) {
                totals.put(s, StorageImport.dbTotals(c, s));
            }
            // the process died after the commit point and before the moves
            assertEquals(Plan.FINISH_MOVES, StorageImport.plan(true, StorageImport.readMarks(c)));
            StorageImport.MoveResult moved = StorageImport.moveToMigrationBackup(server,
                    StorageImport.pathsToMove(server, StorageImport.readSkipped(c)), NOW);
            assertTrue(moved.failed().isEmpty());
            Path wt = WatchtowerFiles.root(server);
            for (Path p : before) {
                assertFalse(Files.exists(p), "still in place: " + p);
                assertTrue(Files.exists(moved.folder().resolve(wt.relativize(p))), "not in backup: " + p);
            }
            for (Source s : Source.values()) {
                assertEquals(totals.get(s), StorageImport.dbTotals(c, s), s.name());
            }
        }
    }

    @Test
    void movedFilesAreInOneFolderAndNowhereElse(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Path wt = WatchtowerFiles.root(server);
        List<Path> rel = new ArrayList<>();
        for (Path p : StorageSources.existingPaths(server)) {
            rel.add(wt.relativize(p));
        }
        StorageImport.MoveResult moved = StorageImport.moveToMigrationBackup(server,
                StorageImport.pathsToMove(server, List.of()), NOW);
        assertEquals(wt.resolve(".migration-backup").resolve("2026-10-24-123045"), moved.folder());
        for (Path r : rel) {
            assertFalse(Files.exists(wt.resolve(r)), r.toString());
            assertTrue(Files.exists(moved.folder().resolve(r)), r.toString());
        }
        try (var list = Files.list(wt.resolve(".migration-backup"))) {
            assertEquals(1, list.count());
        }
    }

    @Test
    void skippedFileStaysPut(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        JsonSourcesFixture.writeBroken(server, Source.INCIDENTS);
        Path wt = WatchtowerFiles.root(server);
        var skipped = List.of(new StorageImport.Skipped("incidents/2026-09-30-a1b2.json", "x"));
        StorageImport.MoveResult moved = StorageImport.moveToMigrationBackup(server,
                StorageImport.pathsToMove(server, skipped), NOW);
        assertTrue(Files.exists(wt.resolve("incidents/2026-09-30-a1b2.json")));
        assertFalse(Files.exists(wt.resolve("incidents/2026-10-22-a001.json")));
        assertTrue(Files.exists(moved.folder().resolve("incidents/2026-10-22-a001.json")));
    }

    @Test
    void skippedReportKeepsItsBriefToo(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Path wt = WatchtowerFiles.root(server);
        var skipped = List.of(new StorageImport.Skipped("watchtower-facts-2026-10-24-0800.json", "x"));
        StorageImport.moveToMigrationBackup(server, StorageImport.pathsToMove(server, skipped), NOW);
        assertTrue(Files.exists(wt.resolve("watchtower-facts-2026-10-24-0800.json")));
        assertTrue(Files.exists(wt.resolve("watchtower-brief-2026-10-24-0800.txt")));
        assertFalse(Files.exists(wt.resolve("watchtower-facts-2026-10-23-0800.json")));
    }

    @Test
    void failedMoveIsReportedAndOthersContinue(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Path wt = WatchtowerFiles.root(server);
        Path blocker = wt.resolve(".migration-backup").resolve("2026-10-24-123045").resolve("ops-cache.json");
        Files.createDirectories(blocker);
        Files.writeString(blocker.resolve("in-the-way.txt"), "x");
        StorageImport.MoveResult moved = StorageImport.moveToMigrationBackup(server,
                StorageImport.pathsToMove(server, List.of()), NOW);
        assertEquals(List.of("ops-cache.json"), moved.failed());
        assertTrue(Files.exists(wt.resolve("ops-cache.json")), "failed file must stay put");
        assertFalse(Files.exists(wt.resolve(WatchtowerFiles.STATE_FILENAME)));
        assertTrue(Files.exists(moved.folder().resolve(WatchtowerFiles.STATE_FILENAME)));
    }
}
