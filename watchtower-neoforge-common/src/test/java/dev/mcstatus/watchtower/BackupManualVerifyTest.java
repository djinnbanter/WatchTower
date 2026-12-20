package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** R29-T4: the manual Verify click queues the check on the scheduler worker; "being checked" is memory only. */
class BackupManualVerifyTest {

    private static String p(String name) {
        return Path.of(name).toString();
    }

    /** A scheduler whose worker task is held until the test runs it, like a busy Jobs worker. */
    private static BackupVerifyScheduler held(BackupVerifySchedulerSeamTest.Fake f, List<Runnable> tasks) {
        return new BackupVerifyScheduler(f, tasks::add);
    }

    private static JsonObject row(String path, String verifyStatus) {
        JsonObject row = new JsonObject();
        row.addProperty("file", Path.of(path).getFileName().toString());
        row.addProperty("path", path);
        if (verifyStatus != null) {
            JsonObject v = new JsonObject();
            v.addProperty("status", verifyStatus);
            v.addProperty("mode", "light");
            v.addProperty("checked_at", "2026-11-15T10:00:00+00:00");
            v.add("findings", new JsonArray());
            row.add("verify", v);
        }
        return row;
    }

    private static JsonObject doc(JsonObject... rows) {
        JsonArray inventory = new JsonArray();
        for (JsonObject r : rows) {
            inventory.add(r);
        }
        JsonObject live = new JsonObject();
        live.add("inventory", inventory);
        JsonObject doc = new JsonObject();
        doc.add(OpsCacheSchema.BACKUPS_LIVE, live);
        return doc;
    }

    @Test
    void bigBackupVerifyRunsOnWorker() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = held(f, tasks);
        String big = p("big.zip");

        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual(big), "the click is accepted");

        assertTrue(f.checks.isEmpty(), "the call returned before the check ran");
        assertTrue(f.saves.isEmpty());
        assertEquals(Set.of(big), s.pendingPaths(), "the path shows as being checked at once");
        assertEquals(1, tasks.size(), "one worker task, no thread of its own");

        tasks.get(0).run();

        assertEquals(List.of(big), f.checks);
        assertEquals(List.of(big), f.saves, "the finished check writes its result like the auto check");
        assertTrue(s.pendingPaths().isEmpty());
    }

    @Test
    void manualVerifyTwiceQueuesOnce() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = held(f, tasks);
        String a = p("a.zip");

        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual(a));
        assertEquals(BackupVerifyScheduler.ManualResult.ALREADY, s.enqueueManual(a), "already queued: pending again, not queued twice");
        tasks.forEach(Runnable::run);
        assertEquals(List.of(a), f.checks, "checked once");

        // Already being checked: a click during the check does not queue a second one.
        BackupVerifySchedulerSeamTest.Fake g = new BackupVerifySchedulerSeamTest.Fake();
        BackupVerifyScheduler s2 = new BackupVerifyScheduler(g, Runnable::run);
        BackupVerifyScheduler.ManualResult[] second = {null};
        g.onCheck = path -> second[0] = s2.enqueueManual(path);
        s2.enqueueManual(a);
        assertEquals(BackupVerifyScheduler.ManualResult.ALREADY, second[0], "a click on a path being checked is not queued");
        assertEquals(List.of(a), g.checks);
    }

    @Test
    void manualVerifySkipsDeferUnderLoad() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.defer = true;
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        s.enqueueManual(p("a.zip"));
        assertEquals(List.of(p("a.zip")), f.checks, "an admin click is not held back by load");
    }

    @Test
    void inventoryShowsPendingWhileActive() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        String a = p("a.zip");
        String b = p("b.zip");
        JsonObject stored = doc(row(a, "verified"), row(b, null));
        String before = stored.toString();
        List<JsonObject> during = new ArrayList<>();
        f.onCheck = path -> during.add(BackupPendingOverlay.onDocument(stored, s.pendingPaths()));

        s.enqueueManual(a);

        JsonObject seen = during.get(0);
        JsonArray rows = seen.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).getAsJsonArray("inventory");
        JsonObject va = rows.get(0).getAsJsonObject().getAsJsonObject("verify");
        assertEquals("pending", va.get("status").getAsString());
        assertFalse(va.has("checked_at"), "a check in flight has no check time yet");
        assertFalse(rows.get(1).getAsJsonObject().has("verify"), "a row not being checked is untouched");
        assertEquals(before, stored.toString(), "the stored document is never changed");

        JsonObject after = BackupPendingOverlay.onDocument(stored, s.pendingPaths());
        assertEquals(before, after.toString(), "nothing in flight: the rows come back as stored");
    }

    @Test
    void inventoryArrayOverlayMatchesDocumentOverlay() {
        JsonArray inv = new JsonArray();
        inv.add(row(p("a.zip"), "broken"));
        JsonArray out = BackupPendingOverlay.onInventory(inv, Set.of(p("a.zip"))).getAsJsonArray();
        assertEquals("pending", out.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
        assertEquals("broken", inv.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
        assertNull(BackupPendingOverlay.onInventory(null, Set.of(p("a.zip"))));
    }

    @Test
    void verifyStopsOnInterrupt(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("w.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake() {
            @Override public JsonObject check(Path file, BooleanSupplier stop) {
                checks.add(file.toString());
                return BackupVerifier.lightVerify(file, stop);
            }
        };
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        Thread.currentThread().interrupt();
        try {
            s.enqueueManual(zip.toString());
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt reached the check");
        }
        assertEquals(1, f.checks.size());
        assertTrue(f.saves.isEmpty(), "an interrupted check writes nothing");
        assertTrue(s.pendingPaths().isEmpty(), "and does not stay pending");

        f.stopped = true;
        s.enqueueManual(zip.toString());
        assertTrue(f.saves.isEmpty(), "a stopped world writes nothing");
        assertTrue(s.pendingPaths().isEmpty());
    }

    @Test
    void pendingNeverPersisted(@TempDir Path dir) throws Exception {
        OpsStore store = OpsStores.jsonForServer(dir);
        String a = p("a.zip");
        JsonArray arr = new JsonArray();
        arr.add(row(a, null));
        OpsCacheWriter.applyBackupsLive(store, null, arr);

        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake() {
            @Override public void save(String path, JsonObject verify) {
                try {
                    OpsCacheWriter.applyBackupVerify(store, path, verify);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        List<JsonObject> midCheck = new ArrayList<>();
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        f.onCheck = path -> {
            try {
                midCheck.add(store.readDocument());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            throw new BackupVerifier.VerifyStoppedException();
        };

        s.enqueueManual(a);

        assertFalse(storedRow(midCheck.get(0)).has("verify"), "while checking, the store has no verify");
        assertFalse(storedRow(store.readDocument()).has("verify"), "after a stop, the store row has no verify");
    }

    @Test
    void manualRefusedWhenChecksCannotRun() {
        BackupVerifySchedulerSeamTest.Fake unbound = new BackupVerifySchedulerSeamTest.Fake() {
            @Override public boolean bound() { return false; }
        };
        BackupVerifyScheduler s = new BackupVerifyScheduler(unbound, Runnable::run);
        assertEquals(BackupVerifyScheduler.ManualResult.NOT_RUNNING, s.enqueueManual(p("a.zip")));
        assertTrue(s.pendingPaths().isEmpty(), "a refused click is never pending");

        BackupVerifySchedulerSeamTest.Fake stopped = new BackupVerifySchedulerSeamTest.Fake();
        stopped.stopped = true;
        assertEquals(BackupVerifyScheduler.ManualResult.STOPPED,
                new BackupVerifyScheduler(stopped, Runnable::run).enqueueManual(p("a.zip")));

        BackupVerifySchedulerSeamTest.Fake bound = new BackupVerifySchedulerSeamTest.Fake();
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler ok = held(bound, tasks);
        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, ok.enqueueManual(p("a.zip")));
        assertEquals(BackupVerifyScheduler.ManualResult.ALREADY, ok.enqueueManual(p("a.zip")));
        assertEquals(Set.of(p("a.zip")), ok.pendingPaths());
    }

    @Test
    void manualNotBlockedByDeferredAuto() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.defer = true;
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = held(f, tasks);
        String auto = p("auto.zip");
        String hand = p("hand.zip");
        s.enqueue(auto);
        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual(hand));

        tasks.get(0).run();

        assertEquals(List.of(hand), f.checks, "the click runs even though an auto path ahead of it is deferred");
        assertEquals(Set.of(auto), s.pendingPaths(), "the auto path stays queued and deferred");
        assertTrue(f.deferCalls <= 3, "no spin, got " + f.deferCalls);
    }

    @Test
    void finishedCheckReportsStatusToTheClicker() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.checker = path -> {
            JsonObject v = new JsonObject();
            v.addProperty("status", "verified");
            return v;
        };
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        List<String> done = new ArrayList<>();
        s.enqueueManual(p("a.zip"), done::add);
        assertEquals(List.of("verified"), done);

        f.checker = path -> { throw new BackupVerifier.VerifyStoppedException(); };
        s.enqueueManual(p("b.zip"), done::add);
        assertEquals(List.of("verified"), done, "a stopped check reports nothing");
    }

    @Test
    void unreadableBackupEndsInNotCheckedNotBroken() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.checker = path -> { throw new IllegalStateException("The process cannot access the file"); };
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        List<String> done = new ArrayList<>();
        s.enqueueManual(p("a.zip"), done::add);
        assertEquals(1, f.saves.size(), "a failed check still saves a final status");
        JsonObject v = f.savedDocs.get(0);
        assertEquals("not_checked", v.get("status").getAsString(), "a read error is not proof of corruption");
        assertEquals("light", v.get("mode").getAsString());
        assertTrue(v.has("checked_at"));
        String finding = v.getAsJsonArray("findings").get(0).getAsString();
        assertTrue(finding.startsWith("Could not read this backup to check it: "), finding);
        assertTrue(finding.contains("cannot access the file"), finding);
        assertEquals(List.of("not_checked"), done);
        assertTrue(s.pendingPaths().isEmpty());
        s.enqueueFromScan(p("a.zip"));
        assertEquals(1, f.checks.size(), "not queued again by a scan");
    }

    @Test
    void callbackFailureKeepsRealResult() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.checker = path -> {
            JsonObject v = new JsonObject();
            v.addProperty("status", "broken");
            return v;
        };
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        s.enqueueManual(p("a.zip"), st -> { throw new IllegalStateException("audit down"); });
        assertEquals(1, f.saves.size(), "the real result is saved once and never overwritten");
        assertEquals("broken", f.savedDocs.get(0).get("status").getAsString());
        assertTrue(s.pendingPaths().isEmpty());
    }

    @Test
    void manualClickRunsOnNotCheckedRow() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.verified.add(p("a.zip"));
        f.checker = path -> {
            JsonObject v = new JsonObject();
            v.addProperty("status", "verified");
            return v;
        };
        BackupVerifyScheduler s = new BackupVerifyScheduler(f, Runnable::run);
        s.enqueueFromScan(p("a.zip"));
        assertEquals(0, f.checks.size(), "a scan skips a row that already has a verify");
        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual(p("a.zip")));
        assertEquals(1, f.checks.size(), "a click re-checks a not_checked row");
        assertEquals("verified", f.savedDocs.get(0).get("status").getAsString());
    }

    @Test
    void secondClickKeepsBothAuditCallbacks() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        f.checker = path -> {
            JsonObject v = new JsonObject();
            v.addProperty("status", "verified");
            return v;
        };
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = held(f, tasks);
        List<String> done = new ArrayList<>();
        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual(p("a.zip"), st -> done.add("first:" + st)));
        assertEquals(BackupVerifyScheduler.ManualResult.ALREADY, s.enqueueManual(p("a.zip"), st -> done.add("second:" + st)));
        tasks.forEach(Runnable::run);
        assertEquals(List.of("first:verified", "second:verified"), done);
    }

    @Test
    void mixedSeparatorsAreTheSameBackup() {
        BackupVerifySchedulerSeamTest.Fake f = new BackupVerifySchedulerSeamTest.Fake();
        List<Runnable> tasks = new ArrayList<>();
        BackupVerifyScheduler s = held(f, tasks);
        assertEquals(BackupVerifyScheduler.ManualResult.QUEUED, s.enqueueManual("D:\\x\\a.zip"));
        assertEquals(BackupVerifyScheduler.ManualResult.ALREADY, s.enqueueManual("D:/x/a.zip"));
        s.enqueueFromScan("D:\\x\\a.zip");
        tasks.forEach(Runnable::run);
        assertEquals(1, f.checks.size(), "queued once");

        JsonArray inv = new JsonArray();
        inv.add(row("D:/x/a.zip", "verified"));
        JsonArray out = BackupPendingOverlay.onInventory(inv, Set.of("D:\\x\\a.zip")).getAsJsonArray();
        assertEquals("pending", out.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
    }

    private static JsonObject storedRow(JsonObject doc) {
        return doc.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).getAsJsonArray("inventory")
                .get(0).getAsJsonObject();
    }
}
