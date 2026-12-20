package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageQuarantineTest {

    private static final Instant T1 = Instant.parse("2026-10-19T14:02:11Z");
    private static final Instant T2 = Instant.parse("2026-10-19T15:30:00Z");

    @TempDir
    Path server;

    private Path db() {
        return WatchtowerFiles.database(server);
    }

    private void writeDb(String text) throws Exception {
        Files.createDirectories(db().getParent());
        Files.writeString(db(), text, StandardCharsets.UTF_8);
    }

    @AfterEach
    void resetMover() {
        StorageQuarantine.mover = StorageQuarantine.DEFAULT_MOVER;
    }

    @Test
    void failedDatabaseMoveLeavesNoFolder() throws Exception {
        writeDb("main");
        StorageQuarantine.mover = (from, to) -> {
            throw new IOException("in use");
        };

        IOException e = assertThrows(IOException.class, () -> StorageQuarantine.quarantine(server, "damaged", T1));

        assertEquals("in use", e.getMessage());
        assertEquals("main", Files.readString(db()));
        try (var folders = Files.list(WatchtowerFiles.root(server).resolve("corrupt-quarantine"))) {
            assertEquals(0, folders.count());
        }
        assertEquals(Optional.empty(), StorageQuarantine.pending(server));
    }

    @Test
    void failedWalMoveStillReturnsTheFolder() throws Exception {
        writeDb("main");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal", StandardCharsets.UTF_8);
        // R38 spec 3.6: the move into the folder fails, so the -wal is renamed in place instead of left at its live name
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().endsWith("-wal") && !to.getParent().equals(from.getParent())) {
                throw new IOException("in use");
            }
            StorageQuarantine.DEFAULT_MOVER.move(from, to);
        };

        Path folder = StorageQuarantine.quarantine(server, "damaged", T1);

        assertEquals("main", Files.readString(folder.resolve("watchtower.db")));
        assertTrue(Files.exists(folder.resolve("reason.txt")));
        assertFalse(Files.exists(folder.resolve("watchtower.db-wal")));
        assertFalse(Files.exists(db().resolveSibling("watchtower.db-wal")));
        assertEquals(folder, StorageQuarantine.pending(server).orElseThrow().folder());
    }

    @Test
    void walMoveFailsThenRenamedInPlace() throws Exception {
        writeDb("main");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal", StandardCharsets.UTF_8);
        Files.writeString(db().resolveSibling("watchtower.db-shm"), "shm", StandardCharsets.UTF_8);
        // the move into the quarantine folder fails for -wal; a rename inside the same folder still works
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().endsWith("-wal") && !to.getParent().equals(from.getParent())) {
                throw new IOException("in use");
            }
            StorageQuarantine.DEFAULT_MOVER.move(from, to);
        };

        Path folder = StorageQuarantine.quarantine(server, "damaged", T1);

        assertEquals("main", Files.readString(folder.resolve("watchtower.db")));
        assertEquals("shm", Files.readString(folder.resolve("watchtower.db-shm")));
        assertFalse(Files.exists(db().resolveSibling("watchtower.db-wal")), "no -wal may stay at the live name");
        try (var files = Files.list(db().getParent())) {
            var renamed = files.map(f -> f.getFileName().toString())
                    .filter(n -> n.startsWith("watchtower.db-wal.quarantined-")).toList();
            assertEquals(1, renamed.size(), renamed.toString());
            assertEquals("wal", Files.readString(db().resolveSibling(renamed.get(0))));
        }
        assertEquals(folder, StorageQuarantine.pending(server).orElseThrow().folder());
        java.util.List<String> lines = Files.readAllLines(folder.resolve("reason.txt"), StandardCharsets.UTF_8);
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(1).startsWith("renamed in place: watchtower.db-wal to watchtower.db-wal.quarantined-"),
                lines.get(1));
    }

    @Test
    void bothFailMeansQuarantineFails() throws Exception {
        writeDb("main");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal", StandardCharsets.UTF_8);
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().endsWith("-wal")) {
                throw new IOException("in use");
            }
            StorageQuarantine.DEFAULT_MOVER.move(from, to);
        };

        IOException e = assertThrows(IOException.class, () -> StorageQuarantine.quarantine(server, "damaged", T1));

        assertTrue(e.getMessage().contains("watchtower.db-wal"), e.getMessage());
        assertEquals("wal", Files.readString(db().resolveSibling("watchtower.db-wal")));
        assertFalse(Files.exists(db()), "the main file is already in the folder");
        // the main file sits in a pending folder, so the next boot does not open a fresh database
        assertTrue(StorageQuarantine.pending(server).isPresent());
        java.util.List<String> lines = Files.readAllLines(
                StorageQuarantine.pending(server).orElseThrow().folder().resolve("reason.txt"), StandardCharsets.UTF_8);
        assertEquals(2, lines.size(), lines.toString());
        assertEquals("left at its live name: watchtower.db-wal could not be moved or renamed", lines.get(1));
    }

    @Test
    void movesAllThreeFilesAndWritesReason() throws Exception {
        writeDb("main");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal", StandardCharsets.UTF_8);
        Files.writeString(db().resolveSibling("watchtower.db-shm"), "shm", StandardCharsets.UTF_8);

        Path folder = StorageQuarantine.quarantine(server, "damaged", T1);

        assertEquals(WatchtowerFiles.root(server).resolve("corrupt-quarantine"), folder.getParent());
        assertFalse(Files.exists(db()));
        assertFalse(Files.exists(db().resolveSibling("watchtower.db-wal")));
        assertFalse(Files.exists(db().resolveSibling("watchtower.db-shm")));
        assertEquals("main", Files.readString(folder.resolve("watchtower.db")));
        assertEquals("wal", Files.readString(folder.resolve("watchtower.db-wal")));
        assertEquals("shm", Files.readString(folder.resolve("watchtower.db-shm")));
        String reason = Files.readString(folder.resolve("reason.txt")).strip();
        assertFalse(reason.contains("\n"), reason);
        assertTrue(reason.startsWith("damaged"), reason);
        assertTrue(reason.endsWith(T1.toString()), reason);
        assertTrue(folder.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}"),
                folder.getFileName().toString());
    }

    @Test
    void movesOnlyTheFilesThatExist() throws Exception {
        writeDb("main");
        Path folder = StorageQuarantine.quarantine(server, "damaged", T1);
        assertTrue(Files.exists(folder.resolve("watchtower.db")));
        assertFalse(Files.exists(folder.resolve("watchtower.db-wal")));
        assertFalse(Files.exists(folder.resolve("watchtower.db-shm")));
    }

    @Test
    void pendingIsNewestUnresolved() throws Exception {
        assertTrue(StorageQuarantine.pending(server).isEmpty());
        writeDb("one");
        Path first = StorageQuarantine.quarantine(server, "damaged", T1);
        writeDb("two");
        Path second = StorageQuarantine.quarantine(server, "damaged", T2);

        Optional<StorageQuarantine.Pending> pending = StorageQuarantine.pending(server);
        assertTrue(pending.isPresent());
        assertEquals(second, pending.get().folder());
        assertEquals(T2, pending.get().since());

        Files.writeString(second.resolve("resolved.txt"), "new", StandardCharsets.UTF_8);
        pending = StorageQuarantine.pending(server);
        assertTrue(pending.isPresent());
        assertEquals(first, pending.get().folder());
        assertEquals(T1, pending.get().since());
    }

    @Test
    void markResolvedClearsPending() throws Exception {
        writeDb("one");
        Path first = StorageQuarantine.quarantine(server, "damaged", T1);
        writeDb("two");
        Path second = StorageQuarantine.quarantine(server, "damaged", T2);

        StorageQuarantine.markResolved(server, "new");

        assertTrue(StorageQuarantine.pending(server).isEmpty());
        assertTrue(Files.readString(first.resolve("resolved.txt")).startsWith("new"));
        assertTrue(Files.readString(second.resolve("resolved.txt")).startsWith("new"));
        assertTrue(Files.exists(first.resolve("watchtower.db")), "nothing in a quarantine folder is deleted");
        assertTrue(Files.exists(second.resolve("watchtower.db")));
    }

    @Test
    void sameSecondInPlaceRenamesDoNotClash() throws Exception {
        // RC A8 (tidy-up L319): two quarantines in one second whose -wal can only be renamed in place.
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().endsWith("-wal") && !to.getParent().equals(from.getParent())) {
                throw new IOException("in use");
            }
            StorageQuarantine.DEFAULT_MOVER.move(from, to);
        };
        writeDb("one");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal one", StandardCharsets.UTF_8);
        Path first = StorageQuarantine.quarantine(server, "damaged", T1);
        writeDb("two");
        Files.writeString(db().resolveSibling("watchtower.db-wal"), "wal two", StandardCharsets.UTF_8);

        Path second = StorageQuarantine.quarantine(server, "damaged", T1);

        assertEquals(first.getFileName() + "-2", second.getFileName().toString());
        assertFalse(Files.exists(db().resolveSibling("watchtower.db-wal")), "no -wal may stay at the live name");
        try (var files = Files.list(db().getParent())) {
            var renamed = files.map(f -> f.getFileName().toString())
                    .filter(n -> n.startsWith("watchtower.db-wal.quarantined-")).sorted().toList();
            assertEquals(2, renamed.size(), renamed.toString());
            assertEquals("wal one", Files.readString(db().resolveSibling(renamed.get(0))));
            assertEquals("wal two", Files.readString(db().resolveSibling(renamed.get(1))));
        }
    }

    @Test
    void clashGetsSuffix() throws Exception {
        writeDb("one");
        Path first = StorageQuarantine.quarantine(server, "damaged", T1);
        writeDb("two");
        Path second = StorageQuarantine.quarantine(server, "damaged", T1);
        writeDb("three");
        Path third = StorageQuarantine.quarantine(server, "damaged", T1);

        assertNotEquals(first, second);
        assertEquals(first.getFileName() + "-2", second.getFileName().toString());
        assertEquals(first.getFileName() + "-3", third.getFileName().toString());
        assertEquals("one", Files.readString(first.resolve("watchtower.db")));
        assertEquals("two", Files.readString(second.resolve("watchtower.db")));
        assertEquals("three", Files.readString(third.resolve("watchtower.db")));
        assertEquals(third, StorageQuarantine.pending(server).orElseThrow().folder());
    }
}
