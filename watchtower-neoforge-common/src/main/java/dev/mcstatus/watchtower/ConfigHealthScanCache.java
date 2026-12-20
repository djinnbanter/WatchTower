package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.ConfigHealthScanner;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class ConfigHealthScanCache {
    public record Scan(List<ConfigHealthScanner.Issue> issues, Instant scannedAt) {
    }

    public record Answer(List<ConfigHealthScanner.Issue> issues, Instant scannedAt, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        Scan scan() throws Exception;
    }

    private static final StaleWhileRefresh<Scan> CACHE =
            new StaleWhileRefresh<>("watchtower-config-health-scan", ConfigHealthScanCache::copy);

    private ConfigHealthScanCache() {
    }

    public static Answer get(String serverDir, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<Scan> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), null, scanner::scan);
        Scan scan = result.value();
        return new Answer(scan.issues(), scan.scannedAt(), result.refreshing());
    }

    /** Scan on this request and store it. */
    public static Scan scanNow(String serverDir, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), null, scanner::scan);
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static List<ConfigHealthScanner.Issue> storedForTests(String serverDir) {
        Scan stored = CACHE.stored(StaleWhileRefresh.key(serverDir));
        return stored == null ? null : stored.issues();
    }

    static Instant storedScannedAtForTests(String serverDir) {
        Scan stored = CACHE.stored(StaleWhileRefresh.key(serverDir));
        return stored == null ? null : stored.scannedAt();
    }

    static boolean scanRunningForTests(String serverDir) {
        return CACHE.running(StaleWhileRefresh.key(serverDir));
    }

    private static Scan copy(Scan scan) {
        // List.copyOf returns its input when that input is already an unmodifiable List.
        return new Scan(new ArrayList<>(List.copyOf(scan.issues())), scan.scannedAt());
    }
}
