package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteLockFileProbeTest {

    private static final long FOREIGN_PID = TestPids.deadPid();

    private static void write(Path lock, long beat) throws Exception {
        Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", beat).format());
    }

    @Test
    void freshBeatLooksHeld(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        long now = System.currentTimeMillis();
        write(lock, now - 1_000);
        assertTrue(SqliteLockFile.looksHeld(lock, now));
    }

    @Test
    void oldBeatDoesNotLookHeld(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        long now = System.currentTimeMillis();
        write(lock, now - 25_000);
        assertFalse(SqliteLockFile.looksHeld(lock, now));
    }

    @Test
    void zeroBeatDoesNotLookHeld(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        write(lock, 0);
        assertFalse(SqliteLockFile.looksHeld(lock, System.currentTimeMillis()));
    }

    @Test
    void missingFileStaysMissing(@TempDir Path dir) {
        Path lock = dir.resolve("none");
        assertFalse(SqliteLockFile.looksHeld(lock, System.currentTimeMillis()));
        assertFalse(Files.exists(lock));
    }

    @Test
    void garbageDoesNotLookHeldAndIsNotChanged(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        Files.writeString(lock, "nonsense here");
        byte[] before = Files.readAllBytes(lock);
        assertFalse(SqliteLockFile.looksHeld(lock, System.currentTimeMillis()));
        assertArrayEquals(before, Files.readAllBytes(lock));
    }
}
