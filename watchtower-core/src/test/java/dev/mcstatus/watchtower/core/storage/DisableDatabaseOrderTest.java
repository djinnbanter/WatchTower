package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R51 T4: the main file moves first, then the side files. A cut in the middle then leaves a -wal with no database,
 * which the opener refuses (ORPHAN_WAL). The old order could leave the database alone with its -wal renamed away,
 * which opens and silently loses what was only in the -wal.
 */
class DisableDatabaseOrderTest {

    private static final Instant NOW = Instant.parse("2026-11-15T12:00:00Z");

    @TempDir
    Path dir;

    private void seed() throws IOException {
        Files.writeString(dir.resolve("watchtower.db"), "db");
        Files.writeString(dir.resolve("watchtower.db-wal"), "wal");
        Files.writeString(dir.resolve("watchtower.db-shm"), "shm");
    }

    @Test
    void mainFileMovesFirst() throws Exception {
        seed();
        List<String> order = new ArrayList<>();
        StorageExport.disableDatabase(dir, NOW, (from, to) -> {
            order.add(from.getFileName().toString());
            Files.move(from, to);
        });
        assertEquals("watchtower.db", order.get(0), "order was " + order);
        assertEquals(List.of("watchtower.db", "watchtower.db-wal", "watchtower.db-shm"), order);
    }

    @Test
    void aCutAfterTheMainMoveLeavesNoDatabaseWithItsWalMissing() throws Exception {
        seed();
        int[] moves = {0};
        assertThrows(IOException.class, () -> StorageExport.disableDatabase(dir, NOW, (from, to) -> {
            if (++moves[0] == 2) {
                // the second rename never happens, as in a crash; stop the roll-back too
                throw new IOException("cut");
            }
            Files.move(from, to);
        }));
        // Whatever was left, the database is never present on its own name while its -wal has gone.
        boolean dbHere = Files.exists(dir.resolve("watchtower.db"));
        boolean walHere = Files.exists(dir.resolve("watchtower.db-wal"));
        assertTrue(!dbHere || walHere, "database kept its name but its -wal went: db=" + dbHere + " wal=" + walHere);
        assertFalse(Files.exists(dir.resolve("watchtower.db.disabled-wal")) && dbHere);
    }
}
