package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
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

class BackupScanCacheTest {

    private static final String SCAN_THREAD = "watchtower-backup-scan";
    private static final String TOKEN = "same-token";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        BackupScanCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredSnapshotWhileTheNextScanIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("path", "world.zip");
        JsonObject volume = new JsonObject();
        volume.addProperty("relation", "same");
        last.add("volume", volume);
        JsonArray inventory = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", "world.zip");
        row.addProperty("size_gb", 1.2);
        JsonObject meta = new JsonObject();
        meta.addProperty("kind", "archive");
        row.add("meta", meta);
        inventory.add(row);
        BackupScanCache.Snapshot first = new BackupScanCache.Snapshot(last, inventory);
        BackupScanCache.Snapshot newer = snapshot("stale", "older.zip", "older.zip", 2.0);
        BackupScanCache.Snapshot after = snapshot("success", "after.zip", "after.zip", 3.5);
        JsonObject betaLast = new JsonObject();
        betaLast.addProperty("status", "unconfigured");
        betaLast.addProperty("path", "beta-missing");
        BackupScanCache.Snapshot betaScan = new BackupScanCache.Snapshot(betaLast, null);

        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(first);
        BackupScanCache.Answer opened = BackupScanCache.get(alpha.toString(), TOKEN, scans::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), scans.caller);
        assertEquals(1, scans.entered.get());
        assertEquals("success", opened.snapshot().lastBackup().get("status").getAsString());
        assertEquals("world.zip", opened.snapshot().lastBackup().get("path").getAsString());
        assertEquals("same", opened.snapshot().lastBackup().getAsJsonObject("volume").get("relation").getAsString());
        assertEquals("world.zip", opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertEquals(1.2, opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertEquals("archive", opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("kind").getAsString());

        BackupScanCache.Snapshot stored = BackupScanCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(first, stored);
        assertNotSame(stored, opened.snapshot());
        assertNotSame(first, opened.snapshot());
        assertNotSame(last, stored.lastBackup());
        assertNotSame(stored.lastBackup(), opened.snapshot().lastBackup());
        assertNotSame(volume, stored.lastBackup().get("volume"));
        assertNotSame(stored.lastBackup().get("volume"), opened.snapshot().lastBackup().get("volume"));
        assertNotSame(inventory, stored.backupInventory());
        assertNotSame(inventory, opened.snapshot().backupInventory());
        assertNotSame(stored.backupInventory(), opened.snapshot().backupInventory());
        assertNotSame(row, stored.backupInventory().getAsJsonArray().get(0));
        assertNotSame(stored.backupInventory().getAsJsonArray().get(0), opened.snapshot().backupInventory().getAsJsonArray().get(0));
        assertNotSame(meta, stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("meta"));
        assertNotSame(
                stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("meta"),
                opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("meta"));

        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, BackupScanCache.storedForTests(unnormalized));
        assertNull(BackupScanCache.storedForTests(beta.toString()));

        inventory.add(new JsonObject());
        last.addProperty("path", "scanner-mutated");
        volume.addProperty("relation", "scanner-mutated");
        row.addProperty("file", "scanner-mutated");
        meta.addProperty("kind", "scanner-mutated");
        assertEquals(1, opened.snapshot().backupInventory().getAsJsonArray().size());
        assertEquals("world.zip", opened.snapshot().lastBackup().get("path").getAsString());
        assertEquals("same", opened.snapshot().lastBackup().getAsJsonObject("volume").get("relation").getAsString());
        assertEquals("world.zip", opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertEquals("archive", opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("kind").getAsString());
        assertEquals("world.zip", stored.lastBackup().get("path").getAsString());
        assertEquals("same", stored.lastBackup().getAsJsonObject("volume").get("relation").getAsString());
        assertEquals("world.zip", stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertEquals("archive", stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("kind").getAsString());

        JsonObject returnedLast = opened.snapshot().lastBackup();
        JsonArray response = new JsonArray();
        response.add(returnedLast);
        assertNotSame(stored.lastBackup(), response.get(0));
        returnedLast.addProperty("path", "mutated-by-caller");
        returnedLast.getAsJsonObject("volume").addProperty("relation", "mutated-by-caller");
        opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().addProperty("file", "mutated-by-caller");
        opened.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").addProperty("kind", "mutated-by-caller");
        assertEquals("world.zip", stored.lastBackup().get("path").getAsString());
        assertEquals("same", stored.lastBackup().getAsJsonObject("volume").get("relation").getAsString());
        assertEquals("world.zip", stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertEquals("archive", stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("kind").getAsString());

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        BackupScanCache.Answer other = BackupScanCache.get(beta.toString(), TOKEN, () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaScan;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals(1, scans.entered.get());
        assertEquals("unconfigured", other.snapshot().lastBackup().get("status").getAsString());
        assertEquals("beta-missing", other.snapshot().lastBackup().get("path").getAsString());
        assertNull(other.snapshot().backupInventory());
        BackupScanCache.Snapshot betaStored = BackupScanCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaScan, betaStored);
        assertNotSame(betaStored, other.snapshot());
        assertNotSame(betaLast, betaStored.lastBackup());
        assertNotSame(betaStored.lastBackup(), other.snapshot().lastBackup());
        assertNull(betaStored.backupInventory());
        assertEquals("world.zip", BackupScanCache.storedForTests(alpha.toString()).lastBackup().get("path").getAsString());

        scans.next.set(newer);
        scans.arm();
        BackupScanCache.Answer second = BackupScanCache.get(alpha.toString(), TOKEN, scans::scan);
        assertTrue(second.refreshing());
        assertEquals("world.zip", second.snapshot().lastBackup().get("path").getAsString());
        assertEquals("success", second.snapshot().lastBackup().get("status").getAsString());
        assertEquals("same", second.snapshot().lastBackup().getAsJsonObject("volume").get("relation").getAsString());
        assertEquals("world.zip", second.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertEquals("archive", second.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject()
                .getAsJsonObject("meta").get("kind").getAsString());
        assertNotSame(stored, second.snapshot());
        assertNotSame(stored.lastBackup(), second.snapshot().lastBackup());
        assertNotSame(opened.snapshot(), second.snapshot());
        assertNotSame(returnedLast, second.snapshot().lastBackup());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.thread.isDaemon());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        assertTrue(BackupScanCache.scanRunningForTests(alpha.toString()));
        Thread scanThread = scans.thread;

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "stale", "older.zip", "older.zip", 2.0)
                && !BackupScanCache.scanRunningForTests(alpha.toString()));

        scans.next.set(after);
        scans.arm();
        BackupScanCache.Answer third = BackupScanCache.get(alpha.toString(), TOKEN, scans::scan);
        assertTrue(third.refreshing());
        assertEquals("older.zip", third.snapshot().lastBackup().get("path").getAsString());
        assertEquals("stale", third.snapshot().lastBackup().get("status").getAsString());
        assertEquals("older.zip", third.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertNotSame(BackupScanCache.storedForTests(alpha.toString()), third.snapshot());
        assertNotSame(BackupScanCache.storedForTests(alpha.toString()).lastBackup(), third.snapshot().lastBackup());
        assertTrue(scans.awaitEntry());
        assertEquals(3, scans.entered.get());
        assertSame(scanThread, scans.thread);

        BackupScanCache.Answer fourth = BackupScanCache.get(alpha.toString(), TOKEN, scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals("older.zip", fourth.snapshot().lastBackup().get("path").getAsString());
        assertEquals("stale", fourth.snapshot().lastBackup().get("status").getAsString());
        assertEquals("older.zip", fourth.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertNotSame(third.snapshot(), fourth.snapshot());
        assertNotSame(third.snapshot().lastBackup(), fourth.snapshot().lastBackup());
        assertNotSame(BackupScanCache.storedForTests(alpha.toString()), fourth.snapshot());
        assertNotSame(
                BackupScanCache.storedForTests(alpha.toString()).lastBackup(),
                fourth.snapshot().lastBackup());
        assertNotSame(
                BackupScanCache.storedForTests(alpha.toString()).backupInventory(),
                fourth.snapshot().backupInventory());
        assertEquals(3, scans.entered.get());

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> stored(alpha, "success", "after.zip", "after.zip", 3.5)
                && !BackupScanCache.scanRunningForTests(alpha.toString()));

        scans.arm();
        BackupScanCache.Answer again = BackupScanCache.get(alpha.toString(), TOKEN, scans::scan);
        assertTrue(again.refreshing());
        assertEquals("after.zip", again.snapshot().lastBackup().get("path").getAsString());
        assertEquals("success", again.snapshot().lastBackup().get("status").getAsString());
        assertEquals("after.zip", again.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertNotSame(BackupScanCache.storedForTests(alpha.toString()).lastBackup(), again.snapshot().lastBackup());
        assertTrue(scans.awaitEntry());
        assertEquals(4, scans.entered.get());
        assertSame(scanThread, scans.thread);
        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !BackupScanCache.scanRunningForTests(alpha.toString()));

        BackupScanCache.Answer betaAgain = BackupScanCache.get(beta.toString(), TOKEN, () -> {
            betaEntered.incrementAndGet();
            return betaScan;
        });
        assertTrue(betaAgain.refreshing());
        assertEquals("unconfigured", betaAgain.snapshot().lastBackup().get("status").getAsString());
        assertEquals("beta-missing", betaAgain.snapshot().lastBackup().get("path").getAsString());
        assertNull(betaAgain.snapshot().backupInventory());
        assertNotSame(betaStored.lastBackup(), betaAgain.snapshot().lastBackup());
        assertEquals("after.zip", BackupScanCache.storedForTests(alpha.toString()).lastBackup().get("path").getAsString());
        waitUntil(() -> betaEntered.get() == 2
                && !BackupScanCache.scanRunningForTests(beta.toString()));
        assertNull(BackupScanCache.storedForTests(beta.toString()).backupInventory());
    }

    @Test
    @Timeout(20)
    void aFailedBackgroundScanKeepsTheStoredSnapshot() throws Exception {
        Path dir = servers.resolve("failed");
        BackupScanCache.Snapshot kept = snapshot("success", "kept.zip", "kept.zip", 4.0);
        BackupScanCache.Snapshot retried = snapshot("stale", "retried.zip", "retried.zip", 5.5);
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(kept);
        BackupScanCache.Answer first = BackupScanCache.get(dir.toString(), TOKEN, scans::scan);
        assertFalse(first.refreshing());
        assertEquals("kept.zip", first.snapshot().lastBackup().get("path").getAsString());
        assertEquals("success", first.snapshot().lastBackup().get("status").getAsString());
        assertEquals(4.0, first.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());

        scans.fail.set(true);
        scans.expectReturn();
        BackupScanCache.Answer second = BackupScanCache.get(dir.toString(), TOKEN, scans::scan);
        assertTrue(second.refreshing());
        assertEquals("kept.zip", second.snapshot().lastBackup().get("path").getAsString());
        assertEquals("success", second.snapshot().lastBackup().get("status").getAsString());
        assertEquals(4.0, second.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertNotSame(BackupScanCache.storedForTests(dir.toString()), second.snapshot());
        assertNotSame(BackupScanCache.storedForTests(dir.toString()).lastBackup(), second.snapshot().lastBackup());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !BackupScanCache.scanRunningForTests(dir.toString()));
        assertEquals("kept.zip", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertEquals("success", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("status").getAsString());
        assertEquals(4.0, BackupScanCache.storedForTests(dir.toString()).backupInventory()
                .getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());

        scans.fail.set(false);
        scans.next.set(retried);
        scans.expectReturn();
        BackupScanCache.Answer third = BackupScanCache.get(dir.toString(), TOKEN, scans::scan);
        assertTrue(third.refreshing());
        assertEquals("kept.zip", third.snapshot().lastBackup().get("path").getAsString());
        assertEquals(4.0, third.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertTrue(scans.awaitReturned());
        assertEquals(3, scans.entered.get());
        waitUntil(() -> stored(dir, "stale", "retried.zip", "retried.zip", 5.5)
                && !BackupScanCache.scanRunningForTests(dir.toString()));

        BackupScanCache.Answer fourth = BackupScanCache.get(dir.toString(), TOKEN, scans::scan);
        assertTrue(fourth.refreshing());
        assertEquals("retried.zip", fourth.snapshot().lastBackup().get("path").getAsString());
        assertEquals("stale", fourth.snapshot().lastBackup().get("status").getAsString());
        assertEquals(5.5, fourth.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertNotSame(BackupScanCache.storedForTests(dir.toString()), fourth.snapshot());
        assertNotSame(BackupScanCache.storedForTests(dir.toString()).lastBackup(), fourth.snapshot().lastBackup());
        waitUntil(() -> !BackupScanCache.scanRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aColdSupplierThatThrowsLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-fail");
        AtomicInteger entered = new AtomicInteger();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () ->
                BackupScanCache.get(dir.toString(), TOKEN, () -> {
                    entered.incrementAndGet();
                    throw new IllegalStateException("scan failed");
                }));
        assertEquals("scan failed", failure.getMessage());
        assertEquals(1, entered.get());
        assertNull(BackupScanCache.storedForTests(dir.toString()));
        assertFalse(BackupScanCache.scanRunningForTests(dir.toString()));

        BackupScanCache.Answer answer = BackupScanCache.get(dir.toString(), TOKEN, () -> {
            entered.incrementAndGet();
            JsonObject last = new JsonObject();
            last.addProperty("status", "success");
            last.addProperty("path", "stored-after-failure.zip");
            return new BackupScanCache.Snapshot(last, null);
        });
        assertFalse(answer.refreshing());
        assertEquals(2, entered.get());
        assertEquals("stored-after-failure.zip", answer.snapshot().lastBackup().get("path").getAsString());
        assertNull(answer.snapshot().backupInventory());
        assertNotSame(answer.snapshot(), BackupScanCache.storedForTests(dir.toString()));
        assertNotSame(answer.snapshot().lastBackup(), BackupScanCache.storedForTests(dir.toString()).lastBackup());
        answer.snapshot().lastBackup().addProperty("path", "mutated-by-caller");
        assertEquals("stored-after-failure.zip",
                BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertNull(BackupScanCache.storedForTests(dir.toString()).backupInventory());
        waitUntil(() -> !BackupScanCache.scanRunningForTests(dir.toString()));
        assertEquals(2, entered.get());
        assertEquals("stored-after-failure.zip",
                BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertNull(BackupScanCache.storedForTests(dir.toString()).backupInventory());
    }

    @Test
    @Timeout(20)
    void aDifferentTokenReplacesTheSnapshotOnTheCaller() throws Exception {
        Path dir = servers.resolve("retoken");
        BlockingSupplier firstScan = new BlockingSupplier();
        firstScan.next.set(snapshot("success", "old.zip", "old.zip", 1.0));
        BackupScanCache.Answer opened = BackupScanCache.get(dir.toString(), "old-token", firstScan::scan);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), firstScan.caller);
        assertEquals(1, firstScan.entered.get());
        assertEquals("old.zip", opened.snapshot().lastBackup().get("path").getAsString());
        assertEquals("old-token", BackupScanCache.tokenForTests(dir.toString()));

        AtomicInteger entered = new AtomicInteger();
        AtomicReference<Thread> caller = new AtomicReference<>();
        BackupScanCache.Snapshot replacement = snapshot("success", "new.zip", "new.zip", 9.0);
        BackupScanCache.Answer replaced = BackupScanCache.get(dir.toString(), "new-token", () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return replacement;
        });
        assertFalse(replaced.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(1, entered.get());
        assertEquals(1, firstScan.entered.get());
        assertEquals("new.zip", replaced.snapshot().lastBackup().get("path").getAsString());
        assertEquals(9.0, replaced.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        BackupScanCache.Snapshot stored = BackupScanCache.storedForTests(dir.toString());
        assertNotSame(replacement, stored);
        assertNotSame(replaced.snapshot(), stored);
        assertNotSame(replacement.lastBackup(), stored.lastBackup());
        assertNotSame(replaced.snapshot().lastBackup(), stored.lastBackup());
        assertNotSame(replacement.backupInventory(), stored.backupInventory());
        assertNotSame(replaced.snapshot().backupInventory(), stored.backupInventory());
        assertEquals("new.zip", stored.lastBackup().get("path").getAsString());
        assertEquals("success", stored.lastBackup().get("status").getAsString());
        assertEquals(9.0, stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertEquals("new-token", BackupScanCache.tokenForTests(dir.toString()));
        replaced.snapshot().lastBackup().addProperty("path", "mutated-by-caller");
        replaced.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().addProperty("file", "mutated-by-caller");
        assertEquals("new.zip", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertEquals("new.zip", BackupScanCache.storedForTests(dir.toString()).backupInventory()
                .getAsJsonArray().get(0).getAsJsonObject().get("file").getAsString());
        assertFalse(BackupScanCache.scanRunningForTests(dir.toString()));
        waitUntil(() -> !BackupScanCache.scanRunningForTests(dir.toString()));
        assertEquals(1, entered.get());
        assertEquals(1, firstScan.entered.get());
        assertEquals("new.zip", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertEquals("new-token", BackupScanCache.tokenForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aBackgroundFinishDoesNotReplaceANewerToken() throws Exception {
        Path dir = servers.resolve("newer-token");
        BlockingSupplier scans = new BlockingSupplier();
        scans.next.set(snapshot("success", "first.zip", "first.zip", 1.0));
        BackupScanCache.Answer opened = BackupScanCache.get(dir.toString(), "token-a", scans::scan);
        assertFalse(opened.refreshing());
        assertEquals("first.zip", opened.snapshot().lastBackup().get("path").getAsString());
        assertEquals("token-a", BackupScanCache.tokenForTests(dir.toString()));

        scans.next.set(snapshot("stale", "background.zip", "background.zip", 2.0));
        scans.arm();
        BackupScanCache.Answer warm = BackupScanCache.get(dir.toString(), "token-a", scans::scan);
        assertTrue(warm.refreshing());
        assertEquals("first.zip", warm.snapshot().lastBackup().get("path").getAsString());
        assertTrue(scans.awaitEntry());
        assertEquals(2, scans.entered.get());
        assertEquals(SCAN_THREAD, scans.thread.getName());
        assertNotSame(Thread.currentThread(), scans.thread);
        assertTrue(BackupScanCache.scanRunningForTests(dir.toString()));

        AtomicReference<Thread> caller = new AtomicReference<>();
        BackupScanCache.Answer replaced = BackupScanCache.get(dir.toString(), "token-b", () -> {
            caller.set(Thread.currentThread());
            return snapshot("success", "newer.zip", "newer.zip", 8.0);
        });
        assertFalse(replaced.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals("newer.zip", replaced.snapshot().lastBackup().get("path").getAsString());
        assertEquals(8.0, replaced.snapshot().backupInventory().getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertNotSame(replaced.snapshot(), BackupScanCache.storedForTests(dir.toString()));
        assertNotSame(replaced.snapshot().lastBackup(), BackupScanCache.storedForTests(dir.toString()).lastBackup());
        assertEquals("newer.zip", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertEquals("token-b", BackupScanCache.tokenForTests(dir.toString()));
        assertEquals(2, scans.entered.get());
        assertTrue(BackupScanCache.scanRunningForTests(dir.toString()));

        scans.expectReturn();
        scans.release();
        assertTrue(scans.awaitReturned());
        waitUntil(() -> !BackupScanCache.scanRunningForTests(dir.toString()));
        assertEquals("newer.zip", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("path").getAsString());
        assertEquals("success", BackupScanCache.storedForTests(dir.toString()).lastBackup().get("status").getAsString());
        assertEquals(8.0, BackupScanCache.storedForTests(dir.toString()).backupInventory()
                .getAsJsonArray().get(0).getAsJsonObject().get("size_gb").getAsDouble());
        assertEquals("token-b", BackupScanCache.tokenForTests(dir.toString()));
        assertEquals(2, scans.entered.get());
    }

    private static boolean stored(Path dir, String status, String path, String file, double sizeGb) {
        BackupScanCache.Snapshot stored = BackupScanCache.storedForTests(dir.toString());
        if (stored == null || stored.lastBackup() == null || stored.backupInventory() == null) {
            return false;
        }
        JsonObject row = stored.backupInventory().getAsJsonArray().get(0).getAsJsonObject();
        return status.equals(stored.lastBackup().get("status").getAsString())
                && path.equals(stored.lastBackup().get("path").getAsString())
                && file.equals(row.get("file").getAsString())
                && row.get("size_gb").getAsDouble() == sizeGb;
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

    private static BackupScanCache.Snapshot snapshot(String status, String path, String file, double sizeGb) {
        JsonObject last = new JsonObject();
        last.addProperty("status", status);
        last.addProperty("path", path);
        JsonObject volume = new JsonObject();
        volume.addProperty("relation", "same");
        last.add("volume", volume);
        JsonArray inventory = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", file);
        row.addProperty("size_gb", sizeGb);
        JsonObject meta = new JsonObject();
        meta.addProperty("kind", "archive");
        row.add("meta", meta);
        inventory.add(row);
        return new BackupScanCache.Snapshot(last, inventory);
    }

    private static final class BlockingSupplier {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<BackupScanCache.Snapshot> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        BackupScanCache.Snapshot scan() {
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
