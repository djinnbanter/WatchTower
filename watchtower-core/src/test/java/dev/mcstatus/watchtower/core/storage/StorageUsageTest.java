package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageUsageTest {

    private static void file(Path p, int bytes) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[bytes]);
    }

    @Test
    void sizesAddUp(@TempDir Path wt) throws Exception {
        file(wt.resolve("watchtower.db"), 1000);
        file(wt.resolve("watchtower.db-wal"), 200);
        file(wt.resolve("watchtower.db-shm"), 32);
        file(wt.resolve("backups/a.db"), 900);
        file(wt.resolve("backups/b.db"), 800);
        file(wt.resolve("backups/notes.txt"), 50);
        StorageUsage u = StorageUsage.measure(wt, true);
        assertEquals(1232L, u.databaseBytes());
        assertEquals(1700L, u.backupBytes());
        assertEquals(2932L, u.totalBytes());
        assertEquals(2, u.backupCount());
    }

    @Test
    void missingBackupsFolderGivesZeros(@TempDir Path wt) throws Exception {
        file(wt.resolve("watchtower.db"), 500);
        StorageUsage u = StorageUsage.measure(wt, true);
        assertEquals(0L, u.backupBytes());
        assertEquals(0, u.backupCount());
        assertEquals(u.databaseBytes(), u.totalBytes());
    }

    @Test
    void jsonModeHasNoDatabaseFields(@TempDir Path wt) throws Exception {
        file(wt.resolve("backups/a.db"), 10);
        StorageUsage u = StorageUsage.measure(wt, false);
        assertNull(u.databaseBytes());
        assertFalse(u.toJson().has("databaseBytes"));
        assertFalse(u.backupSkippedLowDisk());
        assertEquals(10L, u.totalBytes());
    }

    @Test
    void freeBytesIsPositive(@TempDir Path wt) throws Exception {
        assertTrue(StorageUsage.measure(wt, false).freeBytes() > 0);
    }

    @Test
    void jsonKeysAreExact(@TempDir Path wt) throws Exception {
        file(wt.resolve("watchtower.db"), 5);
        var keys = StorageUsage.measure(wt, true).toJson().keySet();
        assertEquals(java.util.Set.of("databaseBytes", "backupBytes", "totalBytes", "backupCount", "freeBytes",
                "backupSkippedLowDisk", "preMigrateBytes", "preMigrateCount"), keys);
    }
}
