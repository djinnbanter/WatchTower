package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.CorruptedJarScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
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

class CorruptJarScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-corrupt-jar-scan";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        CorruptJarScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredHitsWhileTheNextWalkIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        List<CorruptedJarScanner.Hit> first = new ArrayList<>();
        first.add(hit("broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk"));
        first.add(hit("empty.jar", "empty", "jar file is empty", "empty", "zip_walk"));
        List<CorruptedJarScanner.Hit> newer = List.of(
                hit("newer.jar", "zip_error", "newer zip", "newer", "zip_walk"));
        List<CorruptedJarScanner.Hit> after = List.of(
                hit("after-a.jar", "io_error", "after a", "after-a", "zip_walk"),
                hit("after-b.jar", "not_file", "after b", "after-b", "zip_walk"),
                hit("after-c.jar", "empty", "after c", "after-c", "zip_walk"));
        List<CorruptedJarScanner.Hit> betaHits = List.of(
                hit("beta.jar", "zip_error", "beta zip", "beta", "zip_walk"));

        BlockingScanner scans = new BlockingScanner();
        scans.next.set(first);
        CorruptJarScanCache.Answer opened = CorruptJarScanCache.get(alpha.toString(), scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertEquals(2, opened.hits().size());
        assertHit(opened.hits().get(0), "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");
        assertHit(opened.hits().get(1), "empty.jar", "empty", "jar file is empty", "empty", "zip_walk");

        List<CorruptedJarScanner.Hit> stored = CorruptJarScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.hits());
        assertNotSame(first, opened.hits());
        first.add(hit("source-mutated.jar", "empty", "added on the scanner list", "source", "zip_walk"));
        assertEquals(2, stored.size());
        assertEquals(2, opened.hits().size());
        assertHit(stored.get(0), "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");

        List<CorruptedJarScanner.Hit> returned = opened.hits();
        int storedCount = stored.size();
        try {
            returned.add(hit("caller-added.jar", "empty", "added by the caller", "caller", "zip_walk"));
        } catch (UnsupportedOperationException unchanged) {
            assertEquals(storedCount, returned.size());
        }
        assertEquals(storedCount, CorruptJarScanCache.storedForTests(alpha.toString()).size());
        assertHit(
                CorruptJarScanCache.storedForTests(alpha.toString()).get(0),
                "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");
        assertNotSame(returned, CorruptJarScanCache.storedForTests(alpha.toString()));

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, CorruptJarScanCache.storedForTests(unnormalized));
        assertNull(CorruptJarScanCache.storedForTests(beta.toString()));

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        CorruptJarScanCache.Answer other = CorruptJarScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaHits;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertEquals(1, other.hits().size());
        assertHit(other.hits().get(0), "beta.jar", "zip_error", "beta zip", "beta", "zip_walk");
        List<CorruptedJarScanner.Hit> betaStored = CorruptJarScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaHits, betaStored);
        assertNotSame(betaStored, other.hits());
        assertEquals(2, CorruptJarScanCache.storedForTests(alpha.toString()).size());
        assertHit(
                CorruptJarScanCache.storedForTests(alpha.toString()).get(0),
                "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");

        scans.next.set(newer);
        scans.arm();
        CorruptJarScanCache.Answer second = CorruptJarScanCache.get(alpha.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(2, second.hits().size());
        assertHit(second.hits().get(0), "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");
        assertHit(second.hits().get(1), "empty.jar", "empty", "jar file is empty", "empty", "zip_walk");
        assertNotSame(stored, second.hits());
        assertNotSame(opened.hits(), second.hits());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        Thread scanThread = scans.thread;

        CorruptJarScanCache.Answer third = CorruptJarScanCache.get(alpha.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(2, third.hits().size());
        assertNotSame(CorruptJarScanCache.storedForTests(alpha.toString()), third.hits());
        assertNotSame(second.hits(), third.hits());
        assertEquals(2, scans.entered.get());

        CorruptJarScanCache.Answer fourth = CorruptJarScanCache.get(alpha.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(2, fourth.hits().size());
        assertHit(fourth.hits().get(0), "broken.jar", "zip_error", "zip end header not found", "broken", "zip_walk");
        assertNotSame(third.hits(), fourth.hits());
        assertNotSame(CorruptJarScanCache.storedForTests(alpha.toString()), fourth.hits());
        assertEquals(2, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedHits(alpha, "newer.jar")
                && !CorruptJarScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        CorruptJarScanCache.Answer again = CorruptJarScanCache.get(alpha.toString(), scans::scan);
        assertTrue(again.refreshing());
        assertEquals(1, again.hits().size());
        assertHit(again.hits().get(0), "newer.jar", "zip_error", "newer zip", "newer", "zip_walk");
        assertNotSame(CorruptJarScanCache.storedForTests(alpha.toString()), again.hits());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedHits(alpha, "after-a.jar", "after-b.jar", "after-c.jar")
                && !CorruptJarScanCache.scanRunningForTests(alpha.toString()));

        CorruptJarScanCache.Answer betaAgain = CorruptJarScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaHits;
        });
        assertTrue(betaAgain.refreshing());
        assertEquals(1, betaAgain.hits().size());
        assertHit(betaAgain.hits().get(0), "beta.jar", "zip_error", "beta zip", "beta", "zip_walk");
        assertEquals(3, CorruptJarScanCache.storedForTests(alpha.toString()).size());
        assertEquals("after-a.jar", CorruptJarScanCache.storedForTests(alpha.toString()).get(0).path());
        waitUntil(() -> betaEntered.get() == 2
                && !CorruptJarScanCache.scanRunningForTests(beta.toString()));
        assertEquals(3, CorruptJarScanCache.storedForTests(alpha.toString()).size());
        assertEquals("after-a.jar", CorruptJarScanCache.storedForTests(alpha.toString()).get(0).path());
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundWalkKeepsTheStoredHits() throws Exception {
        Path dir = servers.resolve("failed");
        List<CorruptedJarScanner.Hit> kept = List.of(
                hit("kept-a.jar", "zip_error", "kept a", "kept-a", "zip_walk"),
                hit("kept-b.jar", "empty", "kept b", "kept-b", "zip_walk"));
        List<CorruptedJarScanner.Hit> retried = List.of(
                hit("retried.jar", "io_error", "retried", "retried", "zip_walk"));
        BlockingScanner scans = new BlockingScanner();
        scans.next.set(kept);
        CorruptJarScanCache.Answer first = CorruptJarScanCache.get(dir.toString(), scans::scan);
        assertFalse(first.refreshing());
        assertEquals(2, first.hits().size());
        assertHit(first.hits().get(0), "kept-a.jar", "zip_error", "kept a", "kept-a", "zip_walk");
        assertHit(first.hits().get(1), "kept-b.jar", "empty", "kept b", "kept-b", "zip_walk");

        scans.fail.set(true);
        scans.expectReturn();
        CorruptJarScanCache.Answer second = CorruptJarScanCache.get(dir.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(2, second.hits().size());
        assertHit(second.hits().get(0), "kept-a.jar", "zip_error", "kept a", "kept-a", "zip_walk");
        assertNotSame(CorruptJarScanCache.storedForTests(dir.toString()), second.hits());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !CorruptJarScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, CorruptJarScanCache.storedForTests(dir.toString()).size());
        assertHit(
                CorruptJarScanCache.storedForTests(dir.toString()).get(0),
                "kept-a.jar", "zip_error", "kept a", "kept-a", "zip_walk");
        assertHit(
                CorruptJarScanCache.storedForTests(dir.toString()).get(1),
                "kept-b.jar", "empty", "kept b", "kept-b", "zip_walk");

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        CorruptJarScanCache.Answer third = CorruptJarScanCache.get(dir.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(2, third.hits().size());
        assertHit(third.hits().get(0), "kept-a.jar", "zip_error", "kept a", "kept-a", "zip_walk");
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> storedHits(dir, "retried.jar")
                && !CorruptJarScanCache.scanRunningForTests(dir.toString()));

        CorruptJarScanCache.Answer fourth = CorruptJarScanCache.get(dir.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(1, fourth.hits().size());
        assertHit(fourth.hits().get(0), "retried.jar", "io_error", "retried", "retried", "zip_walk");
        assertNotSame(CorruptJarScanCache.storedForTests(dir.toString()), fourth.hits());
        waitUntil(() -> !CorruptJarScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdScannerThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IOException failure = assertThrows(IOException.class, () ->
                CorruptJarScanCache.get(dir.toString(), () -> {
                    entered.incrementAndGet();
                    throw new IOException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(CorruptJarScanCache.storedForTests(dir.toString()));
        assertFalse(CorruptJarScanCache.scanRunningForTests(dir.toString()));

        AtomicReference<Thread> caller = new AtomicReference<>();
        List<CorruptedJarScanner.Hit> recovered = new ArrayList<>();
        recovered.add(hit("recovered.jar", "zip_error", "stored after failure", "recovered", "zip_walk"));
        CorruptJarScanCache.Answer answer = CorruptJarScanCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return recovered;
        });
        assertFalse(answer.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(2, entered.get());
        assertEquals(1, answer.hits().size());
        assertHit(answer.hits().get(0), "recovered.jar", "zip_error", "stored after failure", "recovered", "zip_walk");
        assertNotSame(answer.hits(), CorruptJarScanCache.storedForTests(dir.toString()));
        assertNotSame(recovered, CorruptJarScanCache.storedForTests(dir.toString()));
        recovered.clear();
        assertEquals(1, CorruptJarScanCache.storedForTests(dir.toString()).size());
        assertHit(
                CorruptJarScanCache.storedForTests(dir.toString()).get(0),
                "recovered.jar", "zip_error", "stored after failure", "recovered", "zip_walk");
        waitUntil(() -> !CorruptJarScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
    }

    private static void assertHit(
            CorruptedJarScanner.Hit hit,
            String path,
            String reason,
            String detail,
            String modId,
            String source) {
        assertEquals(path, hit.path());
        assertEquals(reason, hit.reason());
        assertEquals(detail, hit.detail());
        assertEquals(modId, hit.modId());
        assertEquals(source, hit.source());
    }

    private static CorruptedJarScanner.Hit hit(
            String path, String reason, String detail, String modId, String source) {
        return new CorruptedJarScanner.Hit(path, reason, detail, modId, source);
    }

    private static boolean storedHits(Path dir, String... paths) {
        List<CorruptedJarScanner.Hit> stored = CorruptJarScanCache.storedForTests(dir.toString());
        if (stored == null || stored.size() != paths.length) {
            return false;
        }
        for (int i = 0; i < paths.length; i++) {
            if (!paths[i].equals(stored.get(i).path())) {
                return false;
            }
        }
        return true;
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

    private static final class BlockingScanner {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<List<CorruptedJarScanner.Hit>> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        List<CorruptedJarScanner.Hit> scan() throws Exception {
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
