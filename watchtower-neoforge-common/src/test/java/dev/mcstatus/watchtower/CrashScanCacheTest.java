package dev.mcstatus.watchtower;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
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

class CrashScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-crash-scan";
    private static final Instant T1 = Instant.parse("2026-11-05T12:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-05T12:05:00Z");
    private static final Instant T3 = Instant.parse("2026-11-05T12:09:00Z");
    private static final Instant BETA_AT = Instant.parse("2026-11-05T13:00:00Z");
    private static final Instant KEPT_AT = Instant.parse("2026-11-05T14:00:00Z");
    private static final Instant RETRIED_AT = Instant.parse("2026-11-05T14:05:00Z");
    private static final Instant RECOVERED_AT = Instant.parse("2026-11-05T15:00:00Z");

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        CrashScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredRowsWhileTheNextScanIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        List<CrashScanCache.Row> firstRows = new ArrayList<>();
        firstRows.add(row("crash-2026-11-05-12.00.00-server.txt", 1_762_000_000L, 48_112L, "Mod mismatch"));
        firstRows.add(row("crash-2026-11-05-11.00.00-server.txt", 1_761_900_000L, 1_024L, null));
        firstRows.add(row("crash-2026-11-05-10.00.00-server.txt", 1_761_800_000L, 256L, "   "));
        CrashScanCache.Snapshot first = new CrashScanCache.Snapshot(T1, 2, 3, firstRows);
        CrashScanCache.Snapshot newer = snapshot(
                T2, 4, 1, row("crash-2026-11-05-12.05.00-server.txt", 1_762_000_300L, 8_000L, "Out of memory"));
        CrashScanCache.Snapshot after = snapshot(
                T3,
                0,
                0,
                row("crash-2026-11-05-12.09.00-a.txt", 1_762_000_540L, 100L, "Watchdog"),
                row("crash-2026-11-05-12.09.00-b.txt", 1_762_000_541L, 200L, "Entity overload"),
                row("crash-2026-11-05-12.09.00-c.txt", 1_762_000_542L, 300L, null));
        List<CrashScanCache.Row> betaRows = new ArrayList<>();
        betaRows.add(row("crash-beta.txt", 50L, 75L, "Beta crash"));
        CrashScanCache.Snapshot betaScan = new CrashScanCache.Snapshot(BETA_AT, 1, 1, betaRows);

        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(first);
        CrashScanCache.Answer opened = CrashScanCache.get(alpha.toString(), scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertEquals(T1, opened.snapshot().scannedAt());
        assertEquals(2, opened.snapshot().newCount());
        assertEquals(3, opened.snapshot().unreviewed());
        assertEquals(3, opened.snapshot().rows().size());
        assertRow(opened.snapshot().rows().get(0), "crash-2026-11-05-12.00.00-server.txt", 1_762_000_000L, 48_112L, "Mod mismatch");
        assertRow(opened.snapshot().rows().get(1), "crash-2026-11-05-11.00.00-server.txt", 1_761_900_000L, 1_024L, null);
        assertRow(opened.snapshot().rows().get(2), "crash-2026-11-05-10.00.00-server.txt", 1_761_800_000L, 256L, "   ");

        CrashScanCache.Snapshot stored = CrashScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.snapshot());
        assertNotSame(first, opened.snapshot());
        assertEquals(T1, stored.scannedAt());
        assertEquals(2, stored.newCount());
        assertEquals(3, stored.unreviewed());
        List<CrashScanCache.Row> storedRows = stored.rows();
        List<CrashScanCache.Row> returned = opened.snapshot().rows();
        assertNotSame(firstRows, storedRows);
        assertNotSame(storedRows, returned);
        assertNotSame(firstRows, returned);
        assertNotSame(firstRows.get(0), storedRows.get(0));
        assertNotSame(storedRows.get(0), returned.get(0));
        assertNotSame(firstRows.get(0), returned.get(0));
        assertNotSame(firstRows.get(1), storedRows.get(1));
        assertNotSame(storedRows.get(1), returned.get(1));

        firstRows.add(row("crash-supplier-added.txt", 1L, 1L, "supplier-mutated"));
        firstRows.set(0, row("crash-2026-11-05-12.00.00-server.txt", 1_762_000_000L, 48_112L, "supplier-mutated"));
        assertEquals(3, storedRows.size());
        assertEquals(3, returned.size());
        assertEquals("Mod mismatch", storedRows.get(0).displayLabel());
        assertEquals("Mod mismatch", returned.get(0).displayLabel());

        List<CrashScanCache.Row> own = returned;
        own.set(0, row(returned.get(0).file(), returned.get(0).mtime(), returned.get(0).size(), "changed-by-caller"));
        assertEquals("changed-by-caller", returned.get(0).displayLabel());
        assertEquals("Mod mismatch", CrashScanCache.storedForTests(alpha.toString()).rows().get(0).displayLabel());
        assertNotSame(own, CrashScanCache.storedForTests(alpha.toString()).rows());
        assertEquals(3, CrashScanCache.storedForTests(alpha.toString()).rows().size());
        assertRow(
                CrashScanCache.storedForTests(alpha.toString()).rows().get(1),
                "crash-2026-11-05-11.00.00-server.txt", 1_761_900_000L, 1_024L, null);
        assertRow(
                CrashScanCache.storedForTests(alpha.toString()).rows().get(2),
                "crash-2026-11-05-10.00.00-server.txt", 1_761_800_000L, 256L, "   ");

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, CrashScanCache.storedForTests(unnormalized));
        assertNull(CrashScanCache.storedForTests(beta.toString()));

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        CrashScanCache.Answer other = CrashScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaScan;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertEquals(BETA_AT, other.snapshot().scannedAt());
        assertEquals(1, other.snapshot().newCount());
        assertEquals(1, other.snapshot().unreviewed());
        assertEquals(1, other.snapshot().rows().size());
        assertRow(other.snapshot().rows().get(0), "crash-beta.txt", 50L, 75L, "Beta crash");
        CrashScanCache.Snapshot betaStored = CrashScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaScan, betaStored);
        assertNotSame(betaStored, other.snapshot());
        assertNotSame(betaRows, betaStored.rows());
        assertNotSame(betaStored.rows(), other.snapshot().rows());
        assertNotSame(betaRows.get(0), betaStored.rows().get(0));
        assertNotSame(betaStored.rows().get(0), other.snapshot().rows().get(0));
        assertEquals(3, CrashScanCache.storedForTests(alpha.toString()).rows().size());
        assertEquals("Mod mismatch", CrashScanCache.storedForTests(alpha.toString()).rows().get(0).displayLabel());
        assertEquals(T1, CrashScanCache.storedForTests(alpha.toString()).scannedAt());
        assertEquals(2, CrashScanCache.storedForTests(alpha.toString()).newCount());

        scans.next.set(newer);
        scans.arm();
        CrashScanCache.Answer second = CrashScanCache.get(alpha.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(T1, second.snapshot().scannedAt());
        assertEquals(2, second.snapshot().newCount());
        assertEquals(3, second.snapshot().unreviewed());
        assertEquals(3, second.snapshot().rows().size());
        assertRow(second.snapshot().rows().get(0), "crash-2026-11-05-12.00.00-server.txt", 1_762_000_000L, 48_112L, "Mod mismatch");
        assertRow(second.snapshot().rows().get(1), "crash-2026-11-05-11.00.00-server.txt", 1_761_900_000L, 1_024L, null);
        assertNotSame(CrashScanCache.storedForTests(alpha.toString()).rows(), second.snapshot().rows());
        assertNotSame(returned, second.snapshot().rows());
        assertNotSame(CrashScanCache.storedForTests(alpha.toString()).rows().get(0), second.snapshot().rows().get(0));
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        assertTrue(CrashScanCache.scanRunningForTests(alpha.toString()));
        Thread scanThread = scans.thread;

        CrashScanCache.Answer third = CrashScanCache.get(alpha.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(T1, third.snapshot().scannedAt());
        assertEquals(2, third.snapshot().newCount());
        assertEquals(3, third.snapshot().rows().size());
        assertEquals("Mod mismatch", third.snapshot().rows().get(0).displayLabel());
        assertNotSame(second.snapshot().rows(), third.snapshot().rows());
        assertNotSame(CrashScanCache.storedForTests(alpha.toString()).rows(), third.snapshot().rows());
        assertEquals(2, scans.entered.get());

        CrashScanCache.Answer fourth = CrashScanCache.get(alpha.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(T1, fourth.snapshot().scannedAt());
        assertEquals(2, fourth.snapshot().newCount());
        assertEquals(3, fourth.snapshot().unreviewed());
        assertEquals(3, fourth.snapshot().rows().size());
        assertEquals("Mod mismatch", fourth.snapshot().rows().get(0).displayLabel());
        assertNotSame(third.snapshot().rows(), fourth.snapshot().rows());
        assertNotSame(CrashScanCache.storedForTests(alpha.toString()).rows(), fourth.snapshot().rows());
        assertNotSame(
                CrashScanCache.storedForTests(alpha.toString()).rows().get(0),
                fourth.snapshot().rows().get(0));
        assertEquals(2, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedRow(alpha, T2, 4, 1, "crash-2026-11-05-12.05.00-server.txt", "Out of memory")
                && !CrashScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        CrashScanCache.Answer again = CrashScanCache.get(alpha.toString(), scans::scan);
        assertTrue(again.refreshing());
        assertEquals(T2, again.snapshot().scannedAt());
        assertEquals(4, again.snapshot().newCount());
        assertEquals(1, again.snapshot().unreviewed());
        assertEquals(1, again.snapshot().rows().size());
        assertEquals("Out of memory", again.snapshot().rows().get(0).displayLabel());
        assertNotSame(CrashScanCache.storedForTests(alpha.toString()).rows(), again.snapshot().rows());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedRow(alpha, T3, 0, 0, "crash-2026-11-05-12.09.00-a.txt", "Watchdog")
                && CrashScanCache.storedForTests(alpha.toString()).rows().size() == 3
                && !CrashScanCache.scanRunningForTests(alpha.toString()));

        CrashScanCache.Answer betaAgain = CrashScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertTrue(betaAgain.refreshing());
        assertEquals(BETA_AT, betaAgain.snapshot().scannedAt());
        assertEquals(1, betaAgain.snapshot().newCount());
        assertEquals(1, betaAgain.snapshot().rows().size());
        assertEquals("Beta crash", betaAgain.snapshot().rows().get(0).displayLabel());
        assertNotSame(betaStored.rows(), betaAgain.snapshot().rows());
        assertEquals("Watchdog", CrashScanCache.storedForTests(alpha.toString()).rows().get(0).displayLabel());
        waitUntil(() -> betaEntered.get() == 2
                && !CrashScanCache.scanRunningForTests(beta.toString()));
        assertEquals("Beta crash", CrashScanCache.storedForTests(beta.toString()).rows().get(0).displayLabel());
        assertEquals(3, CrashScanCache.storedForTests(alpha.toString()).rows().size());
        assertEquals(T3, CrashScanCache.storedForTests(alpha.toString()).scannedAt());
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredRows() throws Exception {
        Path dir = servers.resolve("failed");
        CrashScanCache.Snapshot kept = snapshot(
                KEPT_AT,
                2,
                2,
                row("crash-kept-a.txt", 10L, 20L, "Kept label"),
                row("crash-kept-b.txt", 11L, 21L, null));
        CrashScanCache.Snapshot retried = snapshot(
                RETRIED_AT, 5, 0, row("crash-retried.txt", 30L, 40L, "Retried label"));
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(kept);
        CrashScanCache.Answer first = CrashScanCache.get(dir.toString(), scans::scan);
        assertFalse(first.refreshing());
        assertEquals(KEPT_AT, first.snapshot().scannedAt());
        assertEquals(2, first.snapshot().newCount());
        assertEquals(2, first.snapshot().unreviewed());
        assertEquals(2, first.snapshot().rows().size());
        assertRow(first.snapshot().rows().get(0), "crash-kept-a.txt", 10L, 20L, "Kept label");
        assertRow(first.snapshot().rows().get(1), "crash-kept-b.txt", 11L, 21L, null);
        List<CrashScanCache.Row> keptRows = CrashScanCache.storedForTests(dir.toString()).rows();

        scans.fail.set(true);
        scans.expectReturn();
        CrashScanCache.Answer second = CrashScanCache.get(dir.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(KEPT_AT, second.snapshot().scannedAt());
        assertEquals(2, second.snapshot().newCount());
        assertEquals(2, second.snapshot().rows().size());
        assertEquals("Kept label", second.snapshot().rows().get(0).displayLabel());
        assertNotSame(keptRows, second.snapshot().rows());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !CrashScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, CrashScanCache.storedForTests(dir.toString()).rows().size());
        assertRow(
                CrashScanCache.storedForTests(dir.toString()).rows().get(0),
                "crash-kept-a.txt", 10L, 20L, "Kept label");
        assertRow(
                CrashScanCache.storedForTests(dir.toString()).rows().get(1),
                "crash-kept-b.txt", 11L, 21L, null);
        assertEquals(KEPT_AT, CrashScanCache.storedForTests(dir.toString()).scannedAt());
        assertEquals(2, CrashScanCache.storedForTests(dir.toString()).newCount());
        assertEquals(2, CrashScanCache.storedForTests(dir.toString()).unreviewed());
        assertSame(keptRows, CrashScanCache.storedForTests(dir.toString()).rows());

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        CrashScanCache.Answer third = CrashScanCache.get(dir.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(KEPT_AT, third.snapshot().scannedAt());
        assertEquals(2, third.snapshot().newCount());
        assertEquals(2, third.snapshot().rows().size());
        assertEquals("Kept label", third.snapshot().rows().get(0).displayLabel());
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> storedRow(dir, RETRIED_AT, 5, 0, "crash-retried.txt", "Retried label")
                && !CrashScanCache.scanRunningForTests(dir.toString()));
        assertNotSame(keptRows, CrashScanCache.storedForTests(dir.toString()).rows());

        CrashScanCache.Answer fourth = CrashScanCache.get(dir.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(RETRIED_AT, fourth.snapshot().scannedAt());
        assertEquals(5, fourth.snapshot().newCount());
        assertEquals(0, fourth.snapshot().unreviewed());
        assertEquals(1, fourth.snapshot().rows().size());
        assertEquals("Retried label", fourth.snapshot().rows().get(0).displayLabel());
        assertNotSame(CrashScanCache.storedForTests(dir.toString()).rows(), fourth.snapshot().rows());
        waitUntil(() -> !CrashScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdSupplierThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IOException failure = assertThrows(IOException.class, () ->
                CrashScanCache.get(dir.toString(), () -> {
                    entered.incrementAndGet();
                    throw new IOException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(CrashScanCache.storedForTests(dir.toString()));
        assertFalse(CrashScanCache.scanRunningForTests(dir.toString()));

        AtomicReference<Thread> caller = new AtomicReference<>();
        List<CrashScanCache.Row> recoveredRows = new ArrayList<>();
        recoveredRows.add(row("crash-recovered.txt", 70L, 80L, "Recovered label"));
        CrashScanCache.Answer answer = CrashScanCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return new CrashScanCache.Snapshot(RECOVERED_AT, 1, 1, recoveredRows);
        });
        assertFalse(answer.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(2, entered.get());
        assertEquals(RECOVERED_AT, answer.snapshot().scannedAt());
        assertEquals(1, answer.snapshot().newCount());
        assertEquals(1, answer.snapshot().unreviewed());
        assertEquals(1, answer.snapshot().rows().size());
        assertRow(answer.snapshot().rows().get(0), "crash-recovered.txt", 70L, 80L, "Recovered label");
        CrashScanCache.Snapshot stored = CrashScanCache.storedForTests(dir.toString());
        assertNotNull(stored);
        assertNotSame(answer.snapshot(), stored);
        assertNotSame(answer.snapshot().rows(), stored.rows());
        assertNotSame(recoveredRows, stored.rows());
        assertNotSame(recoveredRows.get(0), stored.rows().get(0));
        assertNotSame(answer.snapshot().rows().get(0), stored.rows().get(0));
        recoveredRows.clear();
        recoveredRows.add(row("crash-recovered.txt", 70L, 80L, "supplier-mutated"));
        assertEquals(1, stored.rows().size());
        assertEquals("Recovered label", stored.rows().get(0).displayLabel());
        List<CrashScanCache.Row> own = answer.snapshot().rows();
        own.set(0, row("crash-recovered.txt", 70L, 80L, "changed-by-caller"));
        assertEquals("Recovered label", CrashScanCache.storedForTests(dir.toString()).rows().get(0).displayLabel());
        assertNotSame(own, CrashScanCache.storedForTests(dir.toString()).rows());
        waitUntil(() -> !CrashScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
        assertEquals("Recovered label", CrashScanCache.storedForTests(dir.toString()).rows().get(0).displayLabel());
        assertEquals(RECOVERED_AT, CrashScanCache.storedForTests(dir.toString()).scannedAt());
        assertEquals(1, CrashScanCache.storedForTests(dir.toString()).newCount());
    }

    private static void assertRow(CrashScanCache.Row row, String file, long mtime, long size, String displayLabel) {
        assertEquals(file, row.file());
        assertEquals(mtime, row.mtime());
        assertEquals(size, row.size());
        assertEquals(displayLabel, row.displayLabel());
    }

    private static CrashScanCache.Row row(String file, long mtime, long size, String displayLabel) {
        return new CrashScanCache.Row(file, mtime, size, displayLabel);
    }

    private static CrashScanCache.Snapshot snapshot(
            Instant scannedAt, int newCount, int unreviewed, CrashScanCache.Row... rows) {
        List<CrashScanCache.Row> list = new ArrayList<>();
        for (CrashScanCache.Row row : rows) {
            list.add(row);
        }
        return new CrashScanCache.Snapshot(scannedAt, newCount, unreviewed, list);
    }

    private static boolean storedRow(
            Path dir, Instant scannedAt, int newCount, int unreviewed, String file, String displayLabel) {
        CrashScanCache.Snapshot stored = CrashScanCache.storedForTests(dir.toString());
        if (stored == null || stored.rows() == null || stored.rows().isEmpty()) {
            return false;
        }
        CrashScanCache.Row row = stored.rows().get(0);
        return scannedAt.equals(stored.scannedAt())
                && stored.newCount() == newCount
                && stored.unreviewed() == unreviewed
                && file.equals(row.file())
                && displayLabel.equals(row.displayLabel());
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

    private static final class BlockingSupplier {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<CrashScanCache.Snapshot> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        CrashScanCache.Snapshot scan() throws Exception {
            int n = entered.incrementAndGet();
            Thread current = Thread.currentThread();
            thread = current;
            if (n == 1) {
                caller = current;
            }
            try {
                if (fail.get()) {
                    enteredBlock.countDown();
                    throw new IOException("scan failed");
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
