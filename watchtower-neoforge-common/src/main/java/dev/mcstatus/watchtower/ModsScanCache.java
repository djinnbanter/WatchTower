package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class ModsScanCache {
    public record Snapshot(
            Instant scannedAt,
            JsonArray modLogErrors,
            List<JsonObject> kubejsFailures,
            JsonArray runningMods) {
    }

    public record Answer(Snapshot snapshot, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        Snapshot scan() throws Exception;
    }

    private static final StaleWhileRefresh<Snapshot> CACHE =
            new StaleWhileRefresh<>("watchtower-mods-scan", ModsScanCache::copy);

    private ModsScanCache() {
    }

    public static Answer get(String serverDir, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<Snapshot> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), null, scanner::scan);
        return new Answer(result.value(), result.refreshing());
    }

    /** Scan on this request and store it. */
    public static Snapshot scanNow(String serverDir, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), null, scanner::scan);
    }

    public static Answer scanAnswer(String serverDir, Scanner scanner) throws Exception {
        return new Answer(scanNow(serverDir, scanner), false);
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

    private static Snapshot copy(Snapshot snapshot) {
        List<JsonObject> kubejs = new ArrayList<>(snapshot.kubejsFailures().size());
        for (JsonObject row : snapshot.kubejsFailures()) {
            kubejs.add(row.deepCopy());
        }
        return new Snapshot(
                snapshot.scannedAt(),
                snapshot.modLogErrors().deepCopy(),
                List.copyOf(kubejs),
                snapshot.runningMods().deepCopy());
    }
}
