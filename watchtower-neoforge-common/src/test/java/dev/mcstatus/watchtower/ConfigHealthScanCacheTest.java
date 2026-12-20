package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.ConfigHealthScanner;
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

class ConfigHealthScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-config-health-scan";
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
        ConfigHealthScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredIssuesWhileTheNextScanIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        List<ConfigHealthScanner.Issue> first = new ArrayList<>();
        first.add(issue("config/jei-server.toml", "empty", "jei", "warning"));
        first.add(issue("world/serverconfig/create-server.toml", "parse_error", "create", "warning"));
        List<ConfigHealthScanner.Issue> newer = List.of(
                issue("config/newer.toml", "empty", "newer", "warning"));
        List<ConfigHealthScanner.Issue> after = List.of(
                issue("config/after-a.toml", "parse_error", "after-a", "warning"),
                issue("config/after-b.json", "parse_error", "after-b", "warning"),
                issue("config/after-c.properties", "empty", "after-c", "warning"));
        List<ConfigHealthScanner.Issue> betaIssues = List.of(
                issue("config/beta.toml", "empty", "beta", "warning"));

        BlockingScanner scans = new BlockingScanner();
        scans.next.set(new ConfigHealthScanCache.Scan(first, T1));
        ConfigHealthScanCache.Answer opened = ConfigHealthScanCache.get(alpha.toString(), scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertSame(T1, opened.scannedAt());
        assertSame(T1, ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()));
        assertEquals(2, opened.issues().size());
        assertIssue(opened.issues().get(0), "config/jei-server.toml", "empty", "jei", "warning");
        assertIssue(opened.issues().get(1), "world/serverconfig/create-server.toml", "parse_error", "create", "warning");

        List<ConfigHealthScanner.Issue> stored = ConfigHealthScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.issues());
        assertNotSame(first, opened.issues());
        first.add(issue("config/source-mutated.toml", "empty", "source", "warning"));
        assertEquals(2, stored.size());
        assertEquals(2, opened.issues().size());
        assertIssue(stored.get(0), "config/jei-server.toml", "empty", "jei", "warning");

        List<ConfigHealthScanner.Issue> returned = opened.issues();
        int storedCount = stored.size();
        try {
            returned.add(issue("config/caller-added.toml", "empty", "caller", "warning"));
        } catch (UnsupportedOperationException unchanged) {
            assertEquals(storedCount, returned.size());
        }
        assertEquals(storedCount, ConfigHealthScanCache.storedForTests(alpha.toString()).size());
        assertIssue(
                ConfigHealthScanCache.storedForTests(alpha.toString()).get(0),
                "config/jei-server.toml", "empty", "jei", "warning");
        assertNotSame(returned, ConfigHealthScanCache.storedForTests(alpha.toString()));

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, ConfigHealthScanCache.storedForTests(unnormalized));
        assertSame(T1, ConfigHealthScanCache.storedScannedAtForTests(unnormalized));
        assertNull(ConfigHealthScanCache.storedForTests(beta.toString()));
        assertNull(ConfigHealthScanCache.storedScannedAtForTests(beta.toString()));

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        ConfigHealthScanCache.Answer other = ConfigHealthScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return new ConfigHealthScanCache.Scan(betaIssues, BETA_AT);
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertSame(BETA_AT, other.scannedAt());
        assertSame(BETA_AT, ConfigHealthScanCache.storedScannedAtForTests(beta.toString()));
        assertEquals(1, other.issues().size());
        assertIssue(other.issues().get(0), "config/beta.toml", "empty", "beta", "warning");
        List<ConfigHealthScanner.Issue> betaStored = ConfigHealthScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaIssues, betaStored);
        assertNotSame(betaStored, other.issues());
        assertEquals(2, ConfigHealthScanCache.storedForTests(alpha.toString()).size());
        assertIssue(
                ConfigHealthScanCache.storedForTests(alpha.toString()).get(0),
                "config/jei-server.toml", "empty", "jei", "warning");
        assertSame(T1, ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()));

        scans.next.set(new ConfigHealthScanCache.Scan(newer, T2));
        scans.arm();
        ConfigHealthScanCache.Answer second = ConfigHealthScanCache.get(alpha.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertSame(T1, second.scannedAt());
        assertSame(T1, ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()));
        assertEquals(2, second.issues().size());
        assertIssue(second.issues().get(0), "config/jei-server.toml", "empty", "jei", "warning");
        assertIssue(second.issues().get(1), "world/serverconfig/create-server.toml", "parse_error", "create", "warning");
        assertNotSame(stored, second.issues());
        assertNotSame(opened.issues(), second.issues());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        Thread scanThread = scans.thread;

        ConfigHealthScanCache.Answer third = ConfigHealthScanCache.get(alpha.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertSame(T1, third.scannedAt());
        assertEquals(2, third.issues().size());
        assertNotSame(ConfigHealthScanCache.storedForTests(alpha.toString()), third.issues());
        assertNotSame(second.issues(), third.issues());
        assertEquals(2, scans.entered.get());

        ConfigHealthScanCache.Answer fourth = ConfigHealthScanCache.get(alpha.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertSame(T1, fourth.scannedAt());
        assertEquals(2, fourth.issues().size());
        assertIssue(fourth.issues().get(0), "config/jei-server.toml", "empty", "jei", "warning");
        assertNotSame(third.issues(), fourth.issues());
        assertNotSame(ConfigHealthScanCache.storedForTests(alpha.toString()), fourth.issues());
        assertEquals(2, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedIssues(alpha, "config/newer.toml")
                && T2.equals(ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()))
                && !ConfigHealthScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(new ConfigHealthScanCache.Scan(after, T3));
        scans.arm();
        ConfigHealthScanCache.Answer again = ConfigHealthScanCache.get(alpha.toString(), scans::scan);
        assertTrue(again.refreshing());
        assertSame(T2, again.scannedAt());
        assertEquals(1, again.issues().size());
        assertIssue(again.issues().get(0), "config/newer.toml", "empty", "newer", "warning");
        assertNotSame(ConfigHealthScanCache.storedForTests(alpha.toString()), again.issues());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> storedIssues(alpha, "config/after-a.toml", "config/after-b.json", "config/after-c.properties")
                && T3.equals(ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()))
                && !ConfigHealthScanCache.scanRunningForTests(alpha.toString()));

        ConfigHealthScanCache.Answer betaAgain = ConfigHealthScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return new ConfigHealthScanCache.Scan(betaIssues, BETA_AT);
        });
        assertTrue(betaAgain.refreshing());
        assertSame(BETA_AT, betaAgain.scannedAt());
        assertEquals(1, betaAgain.issues().size());
        assertIssue(betaAgain.issues().get(0), "config/beta.toml", "empty", "beta", "warning");
        assertEquals(3, ConfigHealthScanCache.storedForTests(alpha.toString()).size());
        assertEquals("config/after-a.toml", ConfigHealthScanCache.storedForTests(alpha.toString()).get(0).path());
        assertSame(T3, ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()));
        waitUntil(() -> betaEntered.get() == 2
                && !ConfigHealthScanCache.scanRunningForTests(beta.toString()));
        assertEquals(3, ConfigHealthScanCache.storedForTests(alpha.toString()).size());
        assertEquals("config/after-a.toml", ConfigHealthScanCache.storedForTests(alpha.toString()).get(0).path());
        assertSame(T3, ConfigHealthScanCache.storedScannedAtForTests(alpha.toString()));
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredIssues() throws Exception {
        Path dir = servers.resolve("failed");
        List<ConfigHealthScanner.Issue> kept = List.of(
                issue("config/kept-a.toml", "parse_error", "kept-a", "warning"),
                issue("config/kept-b.toml", "empty", "kept-b", "warning"));
        List<ConfigHealthScanner.Issue> retried = List.of(
                issue("config/retried.toml", "parse_error", "retried", "warning"));
        BlockingScanner scans = new BlockingScanner();
        scans.next.set(new ConfigHealthScanCache.Scan(kept, KEPT_AT));
        ConfigHealthScanCache.Answer first = ConfigHealthScanCache.get(dir.toString(), scans::scan);
        assertFalse(first.refreshing());
        assertSame(KEPT_AT, first.scannedAt());
        assertSame(KEPT_AT, ConfigHealthScanCache.storedScannedAtForTests(dir.toString()));
        assertEquals(2, first.issues().size());
        assertIssue(first.issues().get(0), "config/kept-a.toml", "parse_error", "kept-a", "warning");
        assertIssue(first.issues().get(1), "config/kept-b.toml", "empty", "kept-b", "warning");

        scans.fail.set(true);
        scans.expectReturn();
        ConfigHealthScanCache.Answer second = ConfigHealthScanCache.get(dir.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertSame(KEPT_AT, second.scannedAt());
        assertEquals(2, second.issues().size());
        assertIssue(second.issues().get(0), "config/kept-a.toml", "parse_error", "kept-a", "warning");
        assertNotSame(ConfigHealthScanCache.storedForTests(dir.toString()), second.issues());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !ConfigHealthScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, ConfigHealthScanCache.storedForTests(dir.toString()).size());
        assertIssue(
                ConfigHealthScanCache.storedForTests(dir.toString()).get(0),
                "config/kept-a.toml", "parse_error", "kept-a", "warning");
        assertIssue(
                ConfigHealthScanCache.storedForTests(dir.toString()).get(1),
                "config/kept-b.toml", "empty", "kept-b", "warning");
        assertSame(KEPT_AT, ConfigHealthScanCache.storedScannedAtForTests(dir.toString()));

        scans.fail.set(false);
        scans.next.set(new ConfigHealthScanCache.Scan(retried, RETRIED_AT));
        scans.expectReturn();
        ConfigHealthScanCache.Answer third = ConfigHealthScanCache.get(dir.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertSame(KEPT_AT, third.scannedAt());
        assertEquals(2, third.issues().size());
        assertIssue(third.issues().get(0), "config/kept-a.toml", "parse_error", "kept-a", "warning");
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> storedIssues(dir, "config/retried.toml")
                && RETRIED_AT.equals(ConfigHealthScanCache.storedScannedAtForTests(dir.toString()))
                && !ConfigHealthScanCache.scanRunningForTests(dir.toString()));

        ConfigHealthScanCache.Answer fourth = ConfigHealthScanCache.get(dir.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertSame(RETRIED_AT, fourth.scannedAt());
        assertEquals(1, fourth.issues().size());
        assertIssue(fourth.issues().get(0), "config/retried.toml", "parse_error", "retried", "warning");
        assertNotSame(ConfigHealthScanCache.storedForTests(dir.toString()), fourth.issues());
        waitUntil(() -> !ConfigHealthScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdScannerThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IOException failure = assertThrows(IOException.class, () ->
                ConfigHealthScanCache.get(dir.toString(), () -> {
                    entered.incrementAndGet();
                    throw new IOException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(ConfigHealthScanCache.storedForTests(dir.toString()));
        assertNull(ConfigHealthScanCache.storedScannedAtForTests(dir.toString()));
        assertFalse(ConfigHealthScanCache.scanRunningForTests(dir.toString()));

        AtomicReference<Thread> caller = new AtomicReference<>();
        List<ConfigHealthScanner.Issue> recovered = new ArrayList<>();
        recovered.add(issue("config/recovered.toml", "parse_error", "recovered", "warning"));
        ConfigHealthScanCache.Answer answer = ConfigHealthScanCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return new ConfigHealthScanCache.Scan(recovered, RECOVERED_AT);
        });
        assertFalse(answer.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(2, entered.get());
        assertSame(RECOVERED_AT, answer.scannedAt());
        assertSame(RECOVERED_AT, ConfigHealthScanCache.storedScannedAtForTests(dir.toString()));
        assertEquals(1, answer.issues().size());
        assertIssue(answer.issues().get(0), "config/recovered.toml", "parse_error", "recovered", "warning");
        assertNotSame(answer.issues(), ConfigHealthScanCache.storedForTests(dir.toString()));
        assertNotSame(recovered, ConfigHealthScanCache.storedForTests(dir.toString()));
        recovered.clear();
        assertEquals(1, ConfigHealthScanCache.storedForTests(dir.toString()).size());
        assertIssue(
                ConfigHealthScanCache.storedForTests(dir.toString()).get(0),
                "config/recovered.toml", "parse_error", "recovered", "warning");
        waitUntil(() -> !ConfigHealthScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
    }

    private static void assertIssue(
            ConfigHealthScanner.Issue issue,
            String path,
            String reason,
            String modId,
            String severity) {
        assertEquals(path, issue.path());
        assertEquals(reason, issue.reason());
        assertEquals(modId, issue.modId());
        assertEquals(severity, issue.severity());
    }

    private static ConfigHealthScanner.Issue issue(String path, String reason, String modId, String severity) {
        return new ConfigHealthScanner.Issue(path, reason, modId, severity);
    }

    private static boolean storedIssues(Path dir, String... paths) {
        List<ConfigHealthScanner.Issue> stored = ConfigHealthScanCache.storedForTests(dir.toString());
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
        private final AtomicReference<ConfigHealthScanCache.Scan> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        ConfigHealthScanCache.Scan scan() throws Exception {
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
