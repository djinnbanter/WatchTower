package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class BackupScanCache {
    public record Snapshot(JsonObject lastBackup, JsonElement backupInventory) {
    }

    public record Answer(Snapshot snapshot, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        Snapshot scan() throws Exception;
    }

    private static final StaleWhileRefresh<Snapshot> CACHE =
            new StaleWhileRefresh<>("watchtower-backup-scan", BackupScanCache::copy);

    private BackupScanCache() {
    }

    /** A changed token (the configured backup folders) rescans on this request. */
    public static Answer get(String serverDir, String token, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<Snapshot> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), token, scanner::scan);
        return new Answer(result.value(), result.refreshing());
    }

    /** Scan on this request and store it. */
    public static Snapshot scanNow(String serverDir, String token, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), token, scanner::scan);
    }

    public static Answer scanAnswer(String serverDir, String token, Scanner scanner) throws Exception {
        return new Answer(scanNow(serverDir, token, scanner), false);
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static Snapshot storedForTests(String serverDir) {
        return CACHE.stored(StaleWhileRefresh.key(serverDir));
    }

    static boolean scanRunningForTests(String serverDir) {
        return CACHE.running(StaleWhileRefresh.key(serverDir));
    }

    static String tokenForTests(String serverDir) {
        return CACHE.token(StaleWhileRefresh.key(serverDir));
    }

    private static Snapshot copy(Snapshot snapshot) {
        JsonObject lastBackup = snapshot.lastBackup();
        JsonElement inventory = snapshot.backupInventory();
        return new Snapshot(
                lastBackup == null ? null : lastBackup.deepCopy(),
                inventory == null ? null : inventory.deepCopy());
    }
}
