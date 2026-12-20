package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One shared test for "is this file a pre-migrate copy", for StorageUsage and for the pre-migrate cleanup. */
class PreMigrateBackupsTest {

    @TempDir
    Path dir;

    private Path file(String name) throws Exception {
        Path p = dir.resolve(name);
        Files.write(p, new byte[] {1});
        return p;
    }

    @Test
    void aPreMigrateDatabaseCopyIsOne() throws Exception {
        assertTrue(PreMigrateBackups.isPreMigrate(file(SqliteBackup.PRE_MIGRATE_PREFIX + "1-3-20261115-100000.db")));
    }

    @Test
    void aTempCopyADailyBackupAndAnyOtherFileAreNot() throws Exception {
        assertFalse(PreMigrateBackups.isPreMigrate(file(SqliteBackup.PRE_MIGRATE_PREFIX + "1-3-20261115-100000.tmp")));
        assertFalse(PreMigrateBackups.isPreMigrate(file("daily-2026-11-14.db")));
        assertFalse(PreMigrateBackups.isPreMigrate(file("notes.txt")));
    }

    @Test
    void aFolderWithTheRightNameAndAMissingFileAreNot() throws Exception {
        Path folder = dir.resolve(SqliteBackup.PRE_MIGRATE_PREFIX + "1-3-x.db");
        Files.createDirectory(folder);
        assertFalse(PreMigrateBackups.isPreMigrate(folder));
        assertFalse(PreMigrateBackups.isPreMigrate(dir.resolve(SqliteBackup.PRE_MIGRATE_PREFIX + "9-9-gone.db")));
        assertFalse(PreMigrateBackups.isPreMigrate(null));
    }
}
