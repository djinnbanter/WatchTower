package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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

class ModsScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-mods-scan";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        ModsScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredSnapshotWhileTheNextScanIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        JsonArray modErrors = new JsonArray();
        JsonObject error = new JsonObject();
        error.addProperty("mod", "create");
        error.addProperty("message", "missing dep");
        modErrors.add(error);
        JsonObject kubeDetail = new JsonObject();
        kubeDetail.addProperty("line", 12);
        JsonObject kube = new JsonObject();
        kube.addProperty("script", "startup.js");
        kube.addProperty("message", "failed to load");
        kube.add("detail", kubeDetail);
        List<JsonObject> kubejs = new ArrayList<>();
        kubejs.add(kube);
        JsonArray running = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "watchtower");
        mod.addProperty("version", "1.2.0-beta.2");
        running.add(mod);
        ModsScanCache.Snapshot first = new ModsScanCache.Snapshot(
                Instant.parse("2026-11-05T12:00:00Z"), modErrors, kubejs, running);
        ModsScanCache.Snapshot newer = snapshot("2026-11-05T12:05:00Z", 2, 3, "newer kube");
        ModsScanCache.Snapshot after = snapshot("2026-11-05T12:09:00Z", 4, 1, "after kube");
        ModsScanCache.Snapshot betaScan = snapshot("2026-11-05T13:00:00Z", 1, 2, "beta kube");

        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(first);
        ModsScanCache.Answer opened = ModsScanCache.get(alpha.toString(), scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), opened.snapshot().scannedAt());
        assertEquals(1, opened.snapshot().modLogErrors().size());
        assertEquals(1, opened.snapshot().runningMods().size());
        assertEquals("missing dep", opened.snapshot().modLogErrors().get(0).getAsJsonObject().get("message").getAsString());
        assertEquals("watchtower", opened.snapshot().runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("failed to load", opened.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertEquals(12, opened.snapshot().kubejsFailures().get(0).getAsJsonObject("detail").get("line").getAsInt());

        ModsScanCache.Snapshot stored = ModsScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.snapshot());
        assertNotSame(first, opened.snapshot());
        assertNotSame(modErrors, stored.modLogErrors());
        assertNotSame(modErrors, opened.snapshot().modLogErrors());
        assertNotSame(stored.modLogErrors(), opened.snapshot().modLogErrors());
        assertNotSame(error, stored.modLogErrors().get(0));
        assertNotSame(stored.modLogErrors().get(0), opened.snapshot().modLogErrors().get(0));
        assertNotSame(running, stored.runningMods());
        assertNotSame(running, opened.snapshot().runningMods());
        assertNotSame(stored.runningMods(), opened.snapshot().runningMods());
        assertNotSame(mod, stored.runningMods().get(0));
        assertNotSame(stored.runningMods().get(0), opened.snapshot().runningMods().get(0));
        assertNotSame(kubejs, stored.kubejsFailures());
        assertNotSame(kubejs, opened.snapshot().kubejsFailures());
        assertNotSame(stored.kubejsFailures(), opened.snapshot().kubejsFailures());
        assertNotSame(kube, stored.kubejsFailures().get(0));
        assertNotSame(stored.kubejsFailures().get(0), opened.snapshot().kubejsFailures().get(0));
        assertNotSame(kubeDetail, stored.kubejsFailures().get(0).get("detail"));
        assertNotSame(
                stored.kubejsFailures().get(0).get("detail"),
                opened.snapshot().kubejsFailures().get(0).get("detail"));

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, ModsScanCache.storedForTests(unnormalized));
        assertNull(ModsScanCache.storedForTests(beta.toString()));

        modErrors.add(new JsonObject());
        running.add(new JsonObject());
        kubejs.clear();
        error.addProperty("message", "scanner-mutated");
        mod.addProperty("id", "scanner-mutated");
        kube.addProperty("message", "scanner-mutated");
        kubeDetail.addProperty("line", 1);
        assertEquals(1, opened.snapshot().modLogErrors().size());
        assertEquals(1, opened.snapshot().runningMods().size());
        assertEquals(1, opened.snapshot().kubejsFailures().size());
        assertEquals("missing dep", opened.snapshot().modLogErrors().get(0).getAsJsonObject().get("message").getAsString());
        assertEquals("watchtower", opened.snapshot().runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("failed to load", opened.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertEquals(12, opened.snapshot().kubejsFailures().get(0).getAsJsonObject("detail").get("line").getAsInt());
        assertEquals("missing dep", stored.modLogErrors().get(0).getAsJsonObject().get("message").getAsString());
        assertEquals("watchtower", stored.runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("failed to load", stored.kubejsFailures().get(0).get("message").getAsString());
        assertEquals(12, stored.kubejsFailures().get(0).getAsJsonObject("detail").get("line").getAsInt());

        JsonObject returnedKube = opened.snapshot().kubejsFailures().get(0);
        JsonArray responseKube = new JsonArray();
        responseKube.add(returnedKube);
        assertNotSame(stored.kubejsFailures().get(0), responseKube.get(0));
        returnedKube.addProperty("message", "mutated-by-caller");
        returnedKube.getAsJsonObject("detail").addProperty("line", 99);
        opened.snapshot().runningMods().get(0).getAsJsonObject().addProperty("id", "mutated-by-caller");
        opened.snapshot().modLogErrors().get(0).getAsJsonObject().addProperty("message", "mutated-by-caller");
        assertEquals("failed to load", stored.kubejsFailures().get(0).get("message").getAsString());
        assertEquals(12, stored.kubejsFailures().get(0).getAsJsonObject("detail").get("line").getAsInt());
        assertEquals("watchtower", stored.runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("missing dep", stored.modLogErrors().get(0).getAsJsonObject().get("message").getAsString());

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        ModsScanCache.Answer other = ModsScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaScan;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertEquals(Instant.parse("2026-11-05T13:00:00Z"), other.snapshot().scannedAt());
        assertEquals(1, other.snapshot().modLogErrors().size());
        assertEquals(2, other.snapshot().runningMods().size());
        assertEquals("beta kube", other.snapshot().kubejsFailures().get(0).get("message").getAsString());
        ModsScanCache.Snapshot betaStored = ModsScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaScan, betaStored);
        assertNotSame(betaStored, other.snapshot());
        assertNotSame(betaStored.runningMods().get(0), other.snapshot().runningMods().get(0));
        assertNotSame(betaStored.kubejsFailures().get(0), other.snapshot().kubejsFailures().get(0));
        assertEquals("watchtower", ModsScanCache.storedForTests(alpha.toString()).runningMods().get(0).getAsJsonObject().get("id").getAsString());

        scans.next.set(newer);
        scans.arm();
        ModsScanCache.Answer second = ModsScanCache.get(alpha.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), second.snapshot().scannedAt());
        assertEquals(1, second.snapshot().modLogErrors().size());
        assertEquals(1, second.snapshot().runningMods().size());
        assertEquals("missing dep", second.snapshot().modLogErrors().get(0).getAsJsonObject().get("message").getAsString());
        assertEquals("watchtower", second.snapshot().runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("failed to load", second.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertEquals(12, second.snapshot().kubejsFailures().get(0).getAsJsonObject("detail").get("line").getAsInt());
        assertNotSame(stored, second.snapshot());
        assertNotSame(stored.modLogErrors(), second.snapshot().modLogErrors());
        assertNotSame(stored.runningMods(), second.snapshot().runningMods());
        assertNotSame(stored.runningMods().get(0), second.snapshot().runningMods().get(0));
        assertNotSame(stored.kubejsFailures().get(0), second.snapshot().kubejsFailures().get(0));
        assertNotSame(opened.snapshot(), second.snapshot());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        Thread scanThread = scans.thread;

        ModsScanCache.Answer third = ModsScanCache.get(alpha.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), third.snapshot().scannedAt());
        assertEquals(1, third.snapshot().modLogErrors().size());
        assertEquals(1, third.snapshot().runningMods().size());
        assertNotSame(ModsScanCache.storedForTests(alpha.toString()), third.snapshot());
        assertNotSame(second.snapshot(), third.snapshot());
        assertEquals(2, scans.entered.get());

        ModsScanCache.Answer fourth = ModsScanCache.get(alpha.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), fourth.snapshot().scannedAt());
        assertEquals(1, fourth.snapshot().modLogErrors().size());
        assertEquals(1, fourth.snapshot().runningMods().size());
        assertEquals("watchtower", fourth.snapshot().runningMods().get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("failed to load", fourth.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertNotSame(third.snapshot(), fourth.snapshot());
        assertNotSame(ModsScanCache.storedForTests(alpha.toString()), fourth.snapshot());
        assertNotSame(
                ModsScanCache.storedForTests(alpha.toString()).runningMods().get(0),
                fourth.snapshot().runningMods().get(0));
        assertNotSame(
                ModsScanCache.storedForTests(alpha.toString()).kubejsFailures().get(0),
                fourth.snapshot().kubejsFailures().get(0));
        assertEquals(2, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "2026-11-05T12:05:00Z", 2, 3, "newer kube", "mod-0")
                && !ModsScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        ModsScanCache.Answer again = ModsScanCache.get(alpha.toString(), scans::scan);
        assertTrue(again.refreshing());
        assertEquals(Instant.parse("2026-11-05T12:05:00Z"), again.snapshot().scannedAt());
        assertEquals(2, again.snapshot().modLogErrors().size());
        assertEquals(3, again.snapshot().runningMods().size());
        assertEquals("newer kube", again.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertNotSame(ModsScanCache.storedForTests(alpha.toString()), again.snapshot());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "2026-11-05T12:09:00Z", 4, 1, "after kube", "mod-0")
                && !ModsScanCache.scanRunningForTests(alpha.toString()));

        ModsScanCache.Answer betaAgain = ModsScanCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertTrue(betaAgain.refreshing());
        assertEquals(Instant.parse("2026-11-05T13:00:00Z"), betaAgain.snapshot().scannedAt());
        assertEquals(1, betaAgain.snapshot().modLogErrors().size());
        assertEquals(2, betaAgain.snapshot().runningMods().size());
        assertEquals("beta kube", betaAgain.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertEquals("mod-0", ModsScanCache.storedForTests(alpha.toString()).runningMods().get(0).getAsJsonObject().get("id").getAsString());
        waitUntil(() -> betaEntered.get() == 2
                && !ModsScanCache.scanRunningForTests(beta.toString()));
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredSnapshot() throws Exception {
        Path dir = servers.resolve("failed");
        ModsScanCache.Snapshot kept = snapshot("2026-11-05T14:00:00Z", 3, 2, "kept");
        ModsScanCache.Snapshot retried = snapshot("2026-11-05T14:05:00Z", 5, 4, "retried");
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(kept);
        ModsScanCache.Answer first = ModsScanCache.get(dir.toString(), scans::scan);
        assertFalse(first.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"), first.snapshot().scannedAt());
        assertEquals(3, first.snapshot().modLogErrors().size());
        assertEquals(2, first.snapshot().runningMods().size());
        assertEquals("kept", first.snapshot().kubejsFailures().get(0).get("message").getAsString());

        scans.fail.set(true);
        scans.expectReturn();
        ModsScanCache.Answer second = ModsScanCache.get(dir.toString(), scans::scan);
        assertTrue(second.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"), second.snapshot().scannedAt());
        assertEquals(3, second.snapshot().modLogErrors().size());
        assertEquals(2, second.snapshot().runningMods().size());
        assertEquals("kept", second.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertNotSame(ModsScanCache.storedForTests(dir.toString()), second.snapshot());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !ModsScanCache.scanRunningForTests(dir.toString()));
        assertEquals("kept", ModsScanCache.storedForTests(dir.toString()).kubejsFailures().get(0).get("message").getAsString());
        assertEquals(3, ModsScanCache.storedForTests(dir.toString()).modLogErrors().size());
        assertEquals(2, ModsScanCache.storedForTests(dir.toString()).runningMods().size());
        assertEquals(Instant.parse("2026-11-05T14:00:00Z"),
                ModsScanCache.storedForTests(dir.toString()).scannedAt());

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        ModsScanCache.Answer third = ModsScanCache.get(dir.toString(), scans::scan);
        assertTrue(third.refreshing());
        assertEquals("kept", third.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertEquals(3, third.snapshot().modLogErrors().size());
        assertEquals(2, third.snapshot().runningMods().size());
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> stored(dir, "2026-11-05T14:05:00Z", 5, 4, "retried", "mod-0")
                && !ModsScanCache.scanRunningForTests(dir.toString()));

        ModsScanCache.Answer fourth = ModsScanCache.get(dir.toString(), scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals(Instant.parse("2026-11-05T14:05:00Z"), fourth.snapshot().scannedAt());
        assertEquals(5, fourth.snapshot().modLogErrors().size());
        assertEquals(4, fourth.snapshot().runningMods().size());
        assertEquals("retried", fourth.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertNotSame(ModsScanCache.storedForTests(dir.toString()), fourth.snapshot());
        waitUntil(() -> !ModsScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdSupplierThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IOException failure = assertThrows(IOException.class, () ->
                ModsScanCache.get(dir.toString(), () -> {
                    entered.incrementAndGet();
                    throw new IOException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(ModsScanCache.storedForTests(dir.toString()));
        assertFalse(ModsScanCache.scanRunningForTests(dir.toString()));

        AtomicReference<Thread> caller = new AtomicReference<>();
        ModsScanCache.Answer answer = ModsScanCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return snapshot("2026-11-05T15:00:00Z", 1, 1, "stored-after-failure");
        });
        assertFalse(answer.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(2, entered.get());
        assertEquals(Instant.parse("2026-11-05T15:00:00Z"), answer.snapshot().scannedAt());
        assertEquals(1, answer.snapshot().modLogErrors().size());
        assertEquals(1, answer.snapshot().runningMods().size());
        assertEquals("stored-after-failure", answer.snapshot().kubejsFailures().get(0).get("message").getAsString());
        assertNotSame(answer.snapshot(), ModsScanCache.storedForTests(dir.toString()));
        assertNotSame(
                answer.snapshot().kubejsFailures().get(0),
                ModsScanCache.storedForTests(dir.toString()).kubejsFailures().get(0));
        assertNotSame(
                answer.snapshot().runningMods().get(0),
                ModsScanCache.storedForTests(dir.toString()).runningMods().get(0));
        waitUntil(() -> !ModsScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
        assertEquals("stored-after-failure",
                ModsScanCache.storedForTests(dir.toString()).kubejsFailures().get(0).get("message").getAsString());
    }

    private static boolean stored(
            Path dir, String scannedAt, int errors, int mods, String kubeMessage, String modId) {
        ModsScanCache.Snapshot stored = ModsScanCache.storedForTests(dir.toString());
        return stored != null
                && Instant.parse(scannedAt).equals(stored.scannedAt())
                && stored.modLogErrors().size() == errors
                && stored.runningMods().size() == mods
                && kubeMessage.equals(stored.kubejsFailures().get(0).get("message").getAsString())
                && modId.equals(stored.runningMods().get(0).getAsJsonObject().get("id").getAsString());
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

    private static ModsScanCache.Snapshot snapshot(String scannedAt, int errors, int mods, String kubeMessage) {
        JsonArray modLogErrors = new JsonArray();
        for (int i = 0; i < errors; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("mod", "mod-" + i);
            row.addProperty("message", "error-" + i);
            modLogErrors.add(row);
        }
        JsonArray runningMods = new JsonArray();
        for (int i = 0; i < mods; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("id", "mod-" + i);
            row.addProperty("version", "1." + i);
            runningMods.add(row);
        }
        JsonObject detail = new JsonObject();
        detail.addProperty("line", 12);
        JsonObject kube = new JsonObject();
        kube.addProperty("script", "startup.js");
        kube.addProperty("message", kubeMessage);
        kube.add("detail", detail);
        return new ModsScanCache.Snapshot(
                Instant.parse(scannedAt),
                modLogErrors,
                List.of(kube),
                runningMods);
    }

    private static final class BlockingSupplier {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<ModsScanCache.Snapshot> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        ModsScanCache.Snapshot scan() throws Exception {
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
