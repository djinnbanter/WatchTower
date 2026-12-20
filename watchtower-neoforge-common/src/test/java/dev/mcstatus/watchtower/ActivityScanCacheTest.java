package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.ActivityLedgerScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-activity-scan";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        ActivityScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredScanWhileTheNextScanIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        List<JsonObject> events = new ArrayList<>();
        JsonObject event = event("join", "joined", "2026-11-05T12:00:00Z");
        events.add(event);
        JsonObject offset = offset(40);
        JsonObject context = context("overworld");
        ActivityLedgerScanner.ScanResult first = new ActivityLedgerScanner.ScanResult(
                Instant.parse("2026-11-05T12:00:00Z"), 4, events, offset, context);
        ActivityLedgerScanner.ScanResult newer = scan(
                "2026-11-05T12:05:00Z", 2, "chat", "said hi", 80, "nether");
        ActivityLedgerScanner.ScanResult after = scan(
                "2026-11-05T12:09:00Z", 7, "leave", "left", 120, "the_end");
        ActivityLedgerScanner.ScanResult betaScan = new ActivityLedgerScanner.ScanResult(
                Instant.parse("2026-11-05T13:00:00Z"), 1,
                List.of(event("death", "fell", "2026-11-05T13:00:00Z")),
                null,
                null);

        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(first);
        ActivityScanCache.Answer opened = ActivityScanCache.get(alpha.toString(), scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), opened.scan().scannedAt());
        assertEquals(4, opened.scan().newCount());
        assertEquals("join", opened.scan().events().get(0).get("type").getAsString());
        assertEquals("joined", opened.scan().events().get(0).get("detail").getAsString());
        assertEquals(40, opened.scan().updatedOffset().get("byte_offset").getAsInt());
        assertEquals("overworld", opened.scan().context().get("world").getAsString());

        ActivityLedgerScanner.ScanResult stored = ActivityScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.scan());
        assertNotSame(events, stored.events());
        assertNotSame(events, opened.scan().events());
        assertNotSame(stored.events(), opened.scan().events());
        assertNotSame(event, stored.events().get(0));
        assertNotSame(stored.events().get(0), opened.scan().events().get(0));
        assertNotSame(offset, stored.updatedOffset());
        assertNotSame(stored.updatedOffset(), opened.scan().updatedOffset());
        assertNotSame(context, stored.context());
        assertNotSame(stored.context(), opened.scan().context());

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, ActivityScanCache.storedForTests(unnormalized));
        assertNull(ActivityScanCache.storedForTests(beta.toString()));

        events.clear();
        event.addProperty("detail", "scanner-mutated");
        offset.addProperty("byte_offset", 1);
        context.addProperty("world", "scanner-mutated");
        assertEquals(1, opened.scan().events().size());
        assertEquals("joined", opened.scan().events().get(0).get("detail").getAsString());
        assertEquals("joined", stored.events().get(0).get("detail").getAsString());
        assertEquals(40, stored.updatedOffset().get("byte_offset").getAsInt());
        assertEquals("overworld", stored.context().get("world").getAsString());

        JsonObject returnedEvent = opened.scan().events().get(0);
        JsonArray response = new JsonArray();
        response.add(returnedEvent);
        assertNotSame(stored.events().get(0), response.get(0));
        returnedEvent.addProperty("detail", "mutated-by-caller");
        opened.scan().updatedOffset().addProperty("byte_offset", 999);
        opened.scan().context().addProperty("world", "mutated-by-caller");
        assertEquals("joined", stored.events().get(0).get("detail").getAsString());
        assertEquals(40, stored.updatedOffset().get("byte_offset").getAsInt());
        assertEquals("overworld", stored.context().get("world").getAsString());

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        ActivityScanCache.Answer other = ActivityScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaScan;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertEquals(Instant.parse("2026-11-05T13:00:00Z"), other.scan().scannedAt());
        assertEquals(1, other.scan().newCount());
        assertEquals("death", other.scan().events().get(0).get("type").getAsString());
        assertNull(other.scan().updatedOffset());
        assertNull(other.scan().context());
        ActivityLedgerScanner.ScanResult betaStored = ActivityScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaScan, betaStored);
        assertNotSame(betaStored, other.scan());
        assertEquals("joined", ActivityScanCache.storedForTests(alpha.toString()).events().get(0).get("detail").getAsString());

        scans.next.set(newer);
        scans.arm();
        ActivityScanCache.Answer second = ActivityScanCache.get(alpha.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), second.scan().scannedAt());
        assertEquals(4, second.scan().newCount());
        assertEquals("joined", second.scan().events().get(0).get("detail").getAsString());
        assertEquals(40, second.scan().updatedOffset().get("byte_offset").getAsInt());
        assertEquals("overworld", second.scan().context().get("world").getAsString());
        assertNotSame(stored, second.scan());
        assertNotSame(stored.events().get(0), second.scan().events().get(0));
        assertNotSame(opened.scan(), second.scan());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        Thread scanThread = scans.thread;

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "2026-11-05T12:05:00Z", 2, "said hi", 80, "nether")
                && !ActivityScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        ActivityScanCache.Answer third = ActivityScanCache.get(alpha.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:05:00Z"), third.scan().scannedAt());
        assertEquals(2, third.scan().newCount());
        assertEquals("said hi", third.scan().events().get(0).get("detail").getAsString());
        assertEquals(80, third.scan().updatedOffset().get("byte_offset").getAsInt());
        assertEquals("nether", third.scan().context().get("world").getAsString());
        assertNotSame(ActivityScanCache.storedForTests(alpha.toString()), third.scan());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);

        ActivityScanCache.Answer fourth = ActivityScanCache.get(alpha.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:05:00Z"), fourth.scan().scannedAt());
        assertEquals(2, fourth.scan().newCount());
        assertEquals("said hi", fourth.scan().events().get(0).get("detail").getAsString());
        assertNotSame(third.scan(), fourth.scan());
        assertNotSame(ActivityScanCache.storedForTests(alpha.toString()), fourth.scan());
        assertNotSame(
                ActivityScanCache.storedForTests(alpha.toString()).events().get(0),
                fourth.scan().events().get(0));
        assertEquals(3, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "2026-11-05T12:09:00Z", 7, "left", 120, "the_end")
                && !ActivityScanCache.scanRunningForTests(alpha.toString()));

        scans.arm();
        ActivityScanCache.Answer again = ActivityScanCache.get(alpha.toString(), scans::scan);
        assertTrue(again.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:09:00Z"), again.scan().scannedAt());
        assertEquals(7, again.scan().newCount());
        assertEquals("left", again.scan().events().get(0).get("detail").getAsString());
        assertEquals(120, again.scan().updatedOffset().get("byte_offset").getAsInt());
        assertEquals("the_end", again.scan().context().get("world").getAsString());
        assertTrue(scans.awaitEntry());
        assertEquals(4, scans.entered.get());
        assertSame(scanThread, scans.thread);
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !ActivityScanCache.scanRunningForTests(alpha.toString()));

        ActivityScanCache.Answer betaAgain = ActivityScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertTrue(betaAgain.refreshing());
        assertEquals(Instant.parse("2026-11-05T13:00:00Z"), betaAgain.scan().scannedAt());
        assertEquals(1, betaAgain.scan().newCount());
        assertEquals("death", betaAgain.scan().events().get(0).get("type").getAsString());
        assertNull(betaAgain.scan().updatedOffset());
        assertNull(betaAgain.scan().context());
        assertEquals("left", ActivityScanCache.storedForTests(alpha.toString()).events().get(0).get("detail").getAsString());
        waitUntil(() -> betaEntered.get() == 2
                && !ActivityScanCache.scanRunningForTests(beta.toString()));
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredResult() throws Exception {
        Path dir = servers.resolve("failed");
        ActivityLedgerScanner.ScanResult kept = scan(
                "2026-11-05T14:00:00Z", 3, "join", "kept", 10, "overworld");
        ActivityLedgerScanner.ScanResult retried = scan(
                "2026-11-05T14:05:00Z", 5, "chat", "retried", 20, "nether");
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(kept);
        ActivityScanCache.Answer first = ActivityScanCache.get(dir.toString(), scans::scan);
        assertFalse(first.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"), first.scan().scannedAt());
        assertEquals(3, first.scan().newCount());
        assertEquals("kept", first.scan().events().get(0).get("detail").getAsString());

        scans.fail.set(true);
        scans.expectReturn();
        ActivityScanCache.Answer second = ActivityScanCache.get(dir.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"), second.scan().scannedAt());
        assertEquals(3, second.scan().newCount());
        assertEquals("kept", second.scan().events().get(0).get("detail").getAsString());
        assertNotSame(ActivityScanCache.storedForTests(dir.toString()), second.scan());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !ActivityScanCache.scanRunningForTests(dir.toString()));
        assertEquals("kept", ActivityScanCache.storedForTests(dir.toString()).events().get(0).get("detail").getAsString());
        assertEquals(3, ActivityScanCache.storedForTests(dir.toString()).newCount());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"),
                ActivityScanCache.storedForTests(dir.toString()).scannedAt());

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        ActivityScanCache.Answer third = ActivityScanCache.get(dir.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals("kept", third.scan().events().get(0).get("detail").getAsString());
        assertEquals(3, third.scan().newCount());
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> stored(dir, "2026-11-05T14:05:00Z", 5, "retried", 20, "nether")
                && !ActivityScanCache.scanRunningForTests(dir.toString()));

        ActivityScanCache.Answer fourth = ActivityScanCache.get(dir.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:05:00Z"), fourth.scan().scannedAt());
        assertEquals(5, fourth.scan().newCount());
        assertEquals("retried", fourth.scan().events().get(0).get("detail").getAsString());
        assertNotSame(ActivityScanCache.storedForTests(dir.toString()), fourth.scan());
        waitUntil(() -> !ActivityScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdScannerThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () ->
                ActivityScanCache.get(dir.toString(), () -> {
                    entered.incrementAndGet();
                    throw new IllegalStateException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(ActivityScanCache.storedForTests(dir.toString()));
        assertFalse(ActivityScanCache.scanRunningForTests(dir.toString()));

        ActivityScanCache.Answer answer = ActivityScanCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            return scan("2026-11-05T15:00:00Z", 1, "join", "stored-after-failure", 8, "overworld");
        });
        assertFalse(answer.refreshing());
        assertEquals(2, entered.get());
        assertEquals(Instant.parse("2026-11-05T15:00:00Z"), answer.scan().scannedAt());
        assertEquals(1, answer.scan().newCount());
        assertEquals("stored-after-failure", answer.scan().events().get(0).get("detail").getAsString());
        assertNotSame(answer.scan(), ActivityScanCache.storedForTests(dir.toString()));
        waitUntil(() -> !ActivityScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
        assertEquals("stored-after-failure",
                ActivityScanCache.storedForTests(dir.toString()).events().get(0).get("detail").getAsString());
    }

    private static boolean stored(Path dir, String scannedAt, int newCount, String detail, int bytes, String world) {
        ActivityLedgerScanner.ScanResult stored = ActivityScanCache.storedForTests(dir.toString());
        return stored != null
                && Instant.parse(scannedAt).equals(stored.scannedAt())
                && stored.newCount() == newCount
                && detail.equals(stored.events().get(0).get("detail").getAsString())
                && stored.updatedOffset() != null
                && stored.updatedOffset().get("byte_offset").getAsInt() == bytes
                && stored.context() != null
                && world.equals(stored.context().get("world").getAsString());
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("timed out");
    }

    private static ActivityLedgerScanner.ScanResult scan(
            String scannedAt, int newCount, String type, String detail, int bytes, String world) {
        return new ActivityLedgerScanner.ScanResult(
                Instant.parse(scannedAt),
                newCount,
                List.of(event(type, detail, scannedAt)),
                offset(bytes),
                context(world));
    }

    private static JsonObject event(String type, String detail, String time) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        event.addProperty("detail", detail);
        event.addProperty("time", time);
        return event;
    }

    private static JsonObject offset(int bytes) {
        JsonObject offset = new JsonObject();
        offset.addProperty("file", "logs/latest.log");
        offset.addProperty("byte_offset", bytes);
        return offset;
    }

    private static JsonObject context(String world) {
        JsonObject context = new JsonObject();
        context.addProperty("world", world);
        return context;
    }

    private static final class BlockingSupplier {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<ActivityLedgerScanner.ScanResult> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        ActivityLedgerScanner.ScanResult scan() {
            int n = entered.incrementAndGet();
            Thread current = Thread.currentThread();
            thread = current;
            if (n == 1) {
                caller = current;
            }
            try {
                if (fail.get()) {
                    enteredBlock.countDown();
                    throw new IllegalStateException("scan failed");
                }
                if (block) {
                    enteredBlock.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("scan was not released");
                    }
                }
                return next.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } finally {
                returned.countDown();
            }
        }

        void arm() {
            block = true;
            enteredBlock = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        void expectReturn() {
            returned = new CountDownLatch(1);
        }

        void release() {
            release.countDown();
        }

        boolean awaitEntry() throws InterruptedException {
            return enteredBlock.await(5, TimeUnit.SECONDS);
        }

        boolean awaitReturned() throws InterruptedException {
            return returned.await(5, TimeUnit.SECONDS);
        }
    }
}
