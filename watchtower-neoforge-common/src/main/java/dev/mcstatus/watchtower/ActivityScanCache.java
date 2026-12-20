package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.ActivityLedgerScanner;
import java.util.ArrayList;
import java.util.List;

public final class ActivityScanCache {
    public record Answer(ActivityLedgerScanner.ScanResult scan, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Scanner {
        ActivityLedgerScanner.ScanResult scan() throws Exception;
    }

    private static final StaleWhileRefresh<ActivityLedgerScanner.ScanResult> CACHE =
            new StaleWhileRefresh<>("watchtower-activity-scan", ActivityScanCache::copy);

    private ActivityScanCache() {
    }

    public static Answer get(String serverDir, Scanner scanner) throws Exception {
        StaleWhileRefresh.Result<ActivityLedgerScanner.ScanResult> result =
                CACHE.get(StaleWhileRefresh.key(serverDir), null, scanner::scan);
        return new Answer(result.value(), result.refreshing());
    }

    /** Scan on this request and store it. */
    public static ActivityLedgerScanner.ScanResult scanNow(String serverDir, Scanner scanner) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDir), null, scanner::scan);
    }

    public static Answer scanAnswer(String serverDir, Scanner scanner) throws Exception {
        return new Answer(scanNow(serverDir, scanner), false);
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static ActivityLedgerScanner.ScanResult storedForTests(String serverDir) {
        return CACHE.stored(StaleWhileRefresh.key(serverDir));
    }

    static boolean scanRunningForTests(String serverDir) {
        return CACHE.running(StaleWhileRefresh.key(serverDir));
    }

    private static ActivityLedgerScanner.ScanResult copy(ActivityLedgerScanner.ScanResult scan) {
        List<JsonObject> events = new ArrayList<>(scan.events().size());
        for (JsonObject event : scan.events()) {
            events.add(event.deepCopy());
        }
        JsonObject updatedOffset = scan.updatedOffset();
        JsonObject context = scan.context();
        return new ActivityLedgerScanner.ScanResult(
                scan.scannedAt(),
                scan.newCount(),
                List.copyOf(events),
                updatedOffset == null ? null : updatedOffset.deepCopy(),
                context == null ? null : context.deepCopy());
    }
}
