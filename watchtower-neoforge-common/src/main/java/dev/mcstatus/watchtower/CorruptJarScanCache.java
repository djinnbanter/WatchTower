package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.CorruptedJarScanner;
import java.util.ArrayList;
import java.util.List;

public final class CorruptJarScanCache {
    public record Answer(List<CorruptedJarScanner.Hit> hits, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        List<CorruptedJarScanner.Hit> scan() throws Exception;
    }

    private static final StaleWhileRefresh<List<CorruptedJarScanner.Hit>> CACHE =
            new StaleWhileRefresh<>("watchtower-corrupt-jar-scan", CorruptJarScanCache::copy);

    private CorruptJarScanCache() {
    }

    public static Answer get(String serverDir, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<List<CorruptedJarScanner.Hit>> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), null, scanner::scan);
        return new Answer(result.value(), result.refreshing());
    }

    /** Walk on this request and store the hits. */
    public static List<CorruptedJarScanner.Hit> scanNow(String serverDir, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), null, scanner::scan);
    }

    public static Answer scanAnswer(String serverDir, Scanner scanner) throws Exception {
        return new Answer(scanNow(serverDir, scanner), false);
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static List<CorruptedJarScanner.Hit> storedForTests(String serverDir) {
        return CACHE.stored(StaleWhileRefresh.key(serverDir));
    }

    static boolean scanRunningForTests(String serverDir) {
        return CACHE.running(StaleWhileRefresh.key(serverDir));
    }

    private static List<CorruptedJarScanner.Hit> copy(List<CorruptedJarScanner.Hit> hits) {
        return new ArrayList<>(List.copyOf(hits));
    }
}
