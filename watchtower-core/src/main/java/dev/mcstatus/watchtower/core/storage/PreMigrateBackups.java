package dev.mcstatus.watchtower.core.storage;

import java.nio.file.Path;

/** Which files in the storage backups folder are pre-migrate copies. One place, so every caller agrees. */
public final class PreMigrateBackups {

    private PreMigrateBackups() {
    }

    /** True for a regular file named {@code pre-migrate-*.db}. A temp copy ({@code .tmp}) is not one. */
    public static boolean isPreMigrate(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        String n = file.getFileName().toString();
        return n.startsWith(SqliteBackup.PRE_MIGRATE_PREFIX) && n.endsWith(".db") && java.nio.file.Files.isRegularFile(file);
    }
}
