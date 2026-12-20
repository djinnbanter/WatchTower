package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D18: pre-migrate files count once under backups, have their own figures, and are not server backups. */
class StorageUsagePreMigrateTest {

    private static void file(Path p, int bytes) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[bytes]);
    }

    @Test
    void countOnceUnderBackupsAndOwnRow(@TempDir Path wt) throws Exception {
        file(wt.resolve("watchtower.db"), 1000);
        file(wt.resolve("backups/daily-2026-11-14.db"), 900);
        file(wt.resolve("storage/backups/pre-migrate-1-3-20261115-100000.db"), 500);
        file(wt.resolve("storage/backups/pre-migrate-1-3-20261115-100100.db"), 400);
        StorageUsage u = StorageUsage.measure(wt, true);
        assertEquals(1800L, u.backupBytes());
        assertEquals(3, u.backupCount());
        assertEquals(900L, u.preMigrateBytes());
        assertEquals(2, u.preMigrateCount());
        assertEquals(2800L, u.totalBytes(), "counted once, not twice");
        assertEquals(900L, u.toJson().get("preMigrateBytes").getAsLong());
        assertEquals(2, u.toJson().get("preMigrateCount").getAsInt());
    }

    @Test
    void serverBackupDetectorIgnoresThem(@TempDir Path server) throws Exception {
        Path dir = server.resolve("watchtower/storage/backups");
        file(dir.resolve("pre-migrate-1-3-20261115-100000.db"), 500);
        assertTrue(CraftyCollector.iterBackupCandidates(List.of(dir), server.toString()).isEmpty());
    }
}
