package dev.mcstatus.watchtower;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class CrashScanCache {
    public record Row(String file, long mtime, long size, String displayLabel) {
    }

    public record Snapshot(Instant scannedAt, int newCount, int unreviewed, List<Row> rows) {
    }

    public record Answer(Snapshot snapshot, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        Snapshot scan() throws Exception;
    }

    private static final StaleWhileRefresh<Snapshot> CACHE =
            new StaleWhileRefresh<>("watchtower-crash-scan", CrashScanCache::copy);

    private CrashScanCache() {
    }

    public static Answer get(String serverDir, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<Snapshot> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), null, scanner::scan);
        return new Answer(result.value(), result.refreshing());
    }

    /** Scan on this request and store it. For a Scan button that must not answer from the cache. */
    public static Snapshot scanNow(String serverDir, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), null, scanner::scan);
    }

    /** Same as {@link #scanNow}, shaped like {@link #get} so a route can swap one for the other. */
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
        List<Row> rows = new ArrayList<>(snapshot.rows().size());
        for (Row row : snapshot.rows()) {
            rows.add(new Row(row.file(), row.mtime(), row.size(), row.displayLabel()));
        }
        return new Snapshot(snapshot.scannedAt(), snapshot.newCount(), snapshot.unreviewed(), rows);
    }
}
