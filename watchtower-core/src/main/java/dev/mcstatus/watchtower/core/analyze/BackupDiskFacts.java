package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.List;

/**
 * Two facts for the disk split that the folder scan cannot tell: whether the backup folder sits inside the server
 * folder (so its size is counted twice), and how big the backups are. Read from what is already known; no scan.
 */
public final class BackupDiskFacts {

    private BackupDiskFacts() {
    }

    /** True when any backup folder is the server folder's own child, at any depth. A sibling with a longer name is not. */
    public static boolean insideServerDir(Path serverDir, List<Path> backupDirs) {
        if (serverDir == null || backupDirs == null) {
            return false;
        }
        Path root = serverDir.toAbsolutePath().normalize();
        for (Path dir : backupDirs) {
            if (dir == null) {
                continue;
            }
            Path abs = dir.toAbsolutePath().normalize();
            if (!abs.equals(root) && abs.startsWith(root)) {
                return true;
            }
        }
        return false;
    }

    /** The backup inventory total in GB, or null when the inventory has no total yet. */
    public static Double backupsGb(JsonObject backupsLive) {
        if (backupsLive == null || !backupsLive.has("inventory_summary")
                || !backupsLive.get("inventory_summary").isJsonObject()) {
            return null;
        }
        JsonElement total = backupsLive.getAsJsonObject("inventory_summary").get("total_gb");
        if (total == null || !total.isJsonPrimitive() || !total.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        return total.getAsDouble();
    }

    /** Adds {@code backups_inside_server_dir} and {@code backups_gb} to the storage object when they are known. */
    public static void apply(JsonObject storage, Path serverDir, List<Path> backupDirs, JsonObject backupsLive) {
        if (storage == null) {
            return;
        }
        if (backupDirs != null && !backupDirs.isEmpty()) {
            storage.addProperty("backups_inside_server_dir", insideServerDir(serverDir, backupDirs));
        }
        Double gb = backupsGb(backupsLive);
        if (gb != null) {
            storage.addProperty("backups_gb", gb);
        }
    }
}
