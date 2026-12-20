package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * How much disk the database and its backup copies use. Sizes come from {@code Files.size}, which does not open
 * the file, so measuring never touches the database or its lock.
 */
public record StorageUsage(Long databaseBytes, long backupBytes, long totalBytes, int backupCount, long freeBytes,
                           boolean backupSkippedLowDisk, long preMigrateBytes, int preMigrateCount) {

    public static StorageUsage measure(Path watchtowerDir, boolean sqliteMode) {
        Long db = null;
        if (sqliteMode) {
            String name = WatchtowerFiles.DATABASE_FILENAME;
            db = sizeOf(watchtowerDir.resolve(name)) + sizeOf(watchtowerDir.resolve(name + "-wal"))
                    + sizeOf(watchtowerDir.resolve(name + "-shm"));
        }
        long backupBytes = 0;
        int count = 0;
        Path backups = watchtowerDir.resolve("backups");
        if (Files.isDirectory(backups)) {
            try (Stream<Path> files = Files.list(backups)) {
                for (Path p : (Iterable<Path>) files::iterator) {
                    if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".db")) {
                        backupBytes += sizeOf(p);
                        count++;
                    }
                }
            } catch (IOException ignored) {
                // an unreadable folder counts as empty
            }
        }
        // D18: pre-migrate files count once under backups and again as their own figure, never twice in the total
        long preBytes = 0;
        int preCount = 0;
        Path preDir = watchtowerDir.resolve("storage").resolve("backups");
        if (Files.isDirectory(preDir)) {
            try (Stream<Path> files = Files.list(preDir)) {
                for (Path p : (Iterable<Path>) files::iterator) {
                    if (PreMigrateBackups.isPreMigrate(p)) {
                        preBytes += sizeOf(p);
                        preCount++;
                    }
                }
            } catch (IOException ignored) {
                // an unreadable folder counts as empty
            }
        }
        backupBytes += preBytes;
        count += preCount;
        long free = 0;
        try {
            Path existing = watchtowerDir;
            while (existing != null && !Files.exists(existing)) {
                existing = existing.getParent();
            }
            if (existing != null) {
                free = Files.getFileStore(existing).getUsableSpace();
            }
        } catch (IOException ignored) {
            // unknown free space reads as 0
        }
        boolean skipped = sqliteMode && SqliteBackup.lastAttemptSkippedLowDisk();
        return new StorageUsage(db, backupBytes, (db == null ? 0 : db) + backupBytes, count, free, skipped,
                preBytes, preCount);
    }

    private static long sizeOf(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.size(p) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        if (databaseBytes != null) {
            o.addProperty("databaseBytes", databaseBytes);
        }
        o.addProperty("backupBytes", backupBytes);
        o.addProperty("totalBytes", totalBytes);
        o.addProperty("backupCount", backupCount);
        o.addProperty("freeBytes", freeBytes);
        o.addProperty("backupSkippedLowDisk", backupSkippedLowDisk);
        o.addProperty("preMigrateBytes", preMigrateBytes);
        o.addProperty("preMigrateCount", preMigrateCount);
        return o;
    }
}
