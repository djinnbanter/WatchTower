package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.SparkProfileScan;
import java.util.List;
import java.util.function.Supplier;

public final class SparkProfileScanCache {
    public record Answer(SparkProfileScan scan, boolean refreshing) {
    }

    private static final StaleWhileRefresh<SparkProfileScan> CACHE =
            new StaleWhileRefresh<>("watchtower-spark-profile-scan", scan -> scan);

    private SparkProfileScanCache() {
    }

    public static Answer get(String serverDir, Supplier<SparkProfileScan> scanner) {
        try {
            StaleWhileRefresh.Result<SparkProfileScan> result =
                    CACHE.get(StaleWhileRefresh.key(serverDir), null, source(scanner));
            return new Answer(result.value(), result.refreshing());
        } catch (RuntimeException failed) {
            throw failed;
        } catch (Exception failed) {
            throw new IllegalStateException(failed);
        }
    }

    /** Drop the stored profiles. Call after an upload so the next read lists the new file. */
    public static void invalidate(String serverDir) {
        CACHE.invalidate(StaleWhileRefresh.key(serverDir));
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static SparkProfileScan storedForTests(String serverDir) {
        return CACHE.stored(StaleWhileRefresh.key(serverDir));
    }

    static boolean scanRunningForTests(String serverDir) {
        return CACHE.running(StaleWhileRefresh.key(serverDir));
    }

    private static StaleWhileRefresh.Source<SparkProfileScan> source(Supplier<SparkProfileScan> scanner) {
        return () -> {
            SparkProfileScan scan = scanner.get();
            return copy(scan);
        };
    }

    private static SparkProfileScan copy(SparkProfileScan scan) {
        // Copy before publish. The request reads this scan while the next scan runs.
        if (scan == null) {
            return SparkProfileScan.empty();
        }
        return new SparkProfileScan(List.copyOf(scan.profiles()), List.copyOf(scan.skipped()));
    }
}
