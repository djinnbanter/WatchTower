package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.SparkProfileEntry;
import dev.mcstatus.watchtower.core.collect.SparkProfileScan;
import dev.mcstatus.watchtower.core.collect.SparkSkippedProfile;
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
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SparkProfileScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-spark-profile-scan";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        SparkProfileScanCache.resetForTests();
    }

    /** R42 review I1: an upload drops the stored list, so the next read lists the new file at once. */
    @Test
    @Timeout(20)
    void invalidateMakesTheNextReadScanOnTheRequest() throws Exception {
        String dir = servers.resolve("gamma").toString();
        AtomicInteger runs = new AtomicInteger();
        Supplier<SparkProfileScan> scanner = () -> new SparkProfileScan(
                List.of(row("run" + runs.incrementAndGet() + ".sparkprofile")), List.of());
        assertEquals("run1.sparkprofile", SparkProfileScanCache.get(dir, scanner).scan().profiles().get(0).sourceFile());
        SparkProfileScanCache.invalidate(dir);
        SparkProfileScanCache.Answer after = SparkProfileScanCache.get(dir, scanner);
        assertFalse(after.refreshing());
        assertEquals("run2.sparkprofile", after.scan().profiles().get(0).sourceFile());
    }

    @Test
    @Timeout(20)
    void sparkProfilesAnswerFromTheLastScan() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        List<SparkProfileEntry> profiles = new ArrayList<>();
        profiles.add(row("alpha.sparkprofile"));
        List<SparkSkippedProfile> skipped = new ArrayList<>();
        skipped.add(new SparkSkippedProfile(
                "spark/alpha-skip.sparkprofile", SparkSkippedProfile.REASON_UNREADABLE));
        SparkProfileScan first = new SparkProfileScan(profiles, skipped);
        SparkProfileScan newer = scan("newer.sparkprofile", "newer-skip.sparkprofile");
        SparkProfileScan after = scan("after.sparkprofile", "after-skip.sparkprofile");
        SparkProfileScan betaScan = scan("beta.sparkprofile", "beta-skip.sparkprofile");

        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(first);
        SparkProfileScanCache.Answer opened = SparkProfileScanCache.get(alpha.toString(), scans);
        assertFalse(opened.refreshing());
        assertEquals(List.of(row("alpha.sparkprofile")), opened.scan().profiles());
        assertEquals(List.of(new SparkSkippedProfile(
                "spark/alpha-skip.sparkprofile", SparkSkippedProfile.REASON_UNREADABLE)),
                opened.scan().skipped());
        assertEquals(1, scans.entered.get());
        assertSame(Thread.currentThread(), scans.caller);

        profiles.clear();
        skipped.clear();
        assertEquals(1, opened.scan().profiles().size());
        assertEquals("alpha.sparkprofile", opened.scan().profiles().get(0).sourceFile());
        assertEquals(1, opened.scan().skipped().size());

        AtomicInteger betaEntered = new AtomicInteger();
        SparkProfileScanCache.Answer other = SparkProfileScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertFalse(other.refreshing());
        assertEquals(1, betaEntered.get());
        assertEquals(betaScan.profiles(), other.scan().profiles());
        assertEquals(betaScan.skipped(), other.scan().skipped());
        assertEquals(1, scans.entered.get());

        scans.next.set(newer);
        scans.arm();
        SparkProfileScanCache.Answer second = SparkProfileScanCache.get(alpha.toString(), scans);
        assertTrue(second.refreshing());
        assertSame(opened.scan(), second.scan());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, newer) && !SparkProfileScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        SparkProfileScanCache.Answer third = SparkProfileScanCache.get(alpha.toString(), scans);
        assertEquals(newer.profiles(), third.scan().profiles());
        assertEquals(newer.skipped(), third.scan().skipped());
        assertTrue(third.refreshing());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());

        SparkProfileScanCache.Answer fourth = SparkProfileScanCache.get(alpha.toString(), scans);
        assertTrue(fourth.refreshing());
        assertSame(third.scan(), fourth.scan());
        assertEquals(3, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, after) && !SparkProfileScanCache.scanRunningForTests(alpha.toString()));

        scans.arm();
        SparkProfileScanCache.Answer again = SparkProfileScanCache.get(alpha.toString(), scans);
        assertEquals(after.profiles(), again.scan().profiles());
        assertEquals(after.skipped(), again.scan().skipped());
        assertTrue(again.refreshing());
        assertTrue(scans.awaitEntry());
        assertEquals(4, scans.entered.get());
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !SparkProfileScanCache.scanRunningForTests(alpha.toString()));

        SparkProfileScanCache.Answer betaAgain = SparkProfileScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertEquals(betaScan.profiles(), betaAgain.scan().profiles());
        assertEquals(betaScan.skipped(), betaAgain.scan().skipped());
        assertTrue(betaAgain.refreshing());
        waitUntil(() -> betaEntered.get() == 2
                && !SparkProfileScanCache.scanRunningForTests(beta.toString()));
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredResult() throws Exception {
        Path dir = servers.resolve("failed");
        SparkProfileScan kept = scan("kept.sparkprofile", "kept-skip.sparkprofile");
        SparkProfileScan retried = scan("retried.sparkprofile", "retried-skip.sparkprofile");
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(kept);
        SparkProfileScanCache.Answer first = SparkProfileScanCache.get(dir.toString(), scans);
        assertFalse(first.refreshing());
        assertEquals(kept.profiles(), first.scan().profiles());
        assertEquals(kept.skipped(), first.scan().skipped());

        scans.fail.set(true);
        scans.expectReturn();
        SparkProfileScanCache.Answer second = SparkProfileScanCache.get(dir.toString(), scans);
        assertTrue(second.refreshing());
        assertSame(first.scan(), second.scan());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !SparkProfileScanCache.scanRunningForTests(dir.toString()));
        assertEquals(kept.profiles(), SparkProfileScanCache.storedForTests(dir.toString()).profiles());
        assertEquals(kept.skipped(), SparkProfileScanCache.storedForTests(dir.toString()).skipped());

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        SparkProfileScanCache.Answer third = SparkProfileScanCache.get(dir.toString(), scans);
        assertTrue(third.refreshing());
        assertSame(first.scan(), third.scan());
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> stored(dir, retried) && !SparkProfileScanCache.scanRunningForTests(dir.toString()));

        SparkProfileScanCache.Answer fourth = SparkProfileScanCache.get(dir.toString(), scans);
        assertEquals(retried.profiles(), fourth.scan().profiles());
        assertEquals(retried.skipped(), fourth.scan().skipped());
        waitUntil(() -> !SparkProfileScanCache.scanRunningForTests(dir.toString()));
    }

    private static boolean stored(Path dir, SparkProfileScan expected) {
        SparkProfileScan stored = SparkProfileScanCache.storedForTests(dir.toString());
        return stored != null
                && expected.profiles().equals(stored.profiles())
                && expected.skipped().equals(stored.skipped());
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

    private static SparkProfileScan scan(String profileFile, String skippedFile) {
        return new SparkProfileScan(
                List.of(row(profileFile)),
                List.of(new SparkSkippedProfile(
                        "spark/" + skippedFile, SparkSkippedProfile.REASON_NO_METADATA)));
    }

    private static SparkProfileEntry row(String file) {
        Instant at = Instant.parse("2026-11-05T12:00:00Z");
        return new SparkProfileEntry("spark/" + file, file, "config_spark", at, at, 4096L, true);
    }

    private static final class BlockingSupplier implements Supplier<SparkProfileScan> {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<SparkProfileScan> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        @Override
        public SparkProfileScan get() {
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
