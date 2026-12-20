package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.storage.SwappableStores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** The scheduler's queue, active set and defer rule, driven without the singleton or Jobs. */
class BackupVerifySchedulerSeamTest {

    /** A scripted world. Every hook can be swapped by a test. */
    static class Fake implements BackupVerifyScheduler.Steps {
        boolean defer;
        int deferCalls;
        boolean stopped;
        final Set<String> verified = new HashSet<>();
        final List<String> checks = new ArrayList<>();
        final List<String> saves = new ArrayList<>();
        final List<JsonObject> savedDocs = new ArrayList<>();
        java.util.function.Consumer<String> onCheck = p -> { };
        java.util.function.Function<String, JsonObject> checker = p -> new JsonObject();
        java.util.function.Consumer<String> saver = p -> { };

        @Override public boolean bound() { return true; }

        @Override public boolean shouldDefer() {
            deferCalls++;
            if (deferCalls > 50) {
                throw new AssertionError("defer branch spun: " + deferCalls + " attempts");
            }
            return defer;
        }

        @Override public boolean underBackupDirs(String path) { return !path.startsWith("/outside"); }

        @Override public JsonObject check(Path file, BooleanSupplier stop) {
            String p = file.toString();
            checks.add(p);
            onCheck.accept(p);
            return checker.apply(p);
        }

        @Override public void save(String path, JsonObject verify) {
            saver.accept(path);
            saves.add(path);
            savedDocs.add(verify);
            verified.add(path);
        }

        @Override public boolean worldStopped() { return stopped; }

        @Override public boolean hasVerify(String path) { return verified.contains(path); }

        @Override public void saved() { }
    }

    private static BackupVerifyScheduler sched(Fake f) {
        return new BackupVerifyScheduler(f, Runnable::run);
    }

    private static String p(String name) {
        return Path.of(name).toString();
    }

    @Test
    void deferUnderLoadDoesNotSpin() {
        Fake f = new Fake();
        f.defer = true;
        BackupVerifyScheduler s = sched(f);
        s.enqueue(p("a.zip"));
        assertTrue(f.deferCalls <= 2, "one attempt per kick, got " + f.deferCalls);
        assertTrue(f.checks.isEmpty());
        assertEquals(Set.of(p("a.zip")), s.activeSnapshot(), "deferred path stays queued");
        // Load drops: the next scan kicks and the check runs.
        f.defer = false;
        s.runLightVerifyNow(p("a.zip"));
        assertEquals(List.of(p("a.zip")), f.checks);
        assertTrue(s.activeSnapshot().isEmpty());
    }

    @Test
    void scanDuringLongCheckQueuesOnce() {
        Fake f = new Fake();
        BackupVerifyScheduler s = sched(f);
        String a = p("a.zip");
        f.onCheck = path -> {
            s.enqueueFromScan(a);
            s.enqueueFromScan(a);
        };
        s.enqueue(a);
        assertEquals(List.of(a), f.checks, "checked once");
        assertTrue(s.activeSnapshot().isEmpty());
    }

    @Test
    void scanAfterFinishDoesNotRecheck() {
        Fake f = new Fake();
        BackupVerifyScheduler s = sched(f);
        String a = p("a.zip");
        s.enqueue(a);
        s.enqueueFromScan(a);
        assertEquals(List.of(a), f.checks);
    }

    @Test
    void stoppedStorageWritesNothing(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("w.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Fake h = new Fake() {
            @Override public JsonObject check(Path file, BooleanSupplier stop) {
                checks.add(file.toString());
                return BackupVerifier.lightVerify(file, this::worldStopped);
            }
        };
        h.stopped = true;
        BackupVerifyScheduler s = sched(h);
        s.enqueue(zip.toString());
        assertEquals(1, h.checks.size());
        assertTrue(h.saves.isEmpty(), "a stopped world saves nothing");
        assertTrue(s.activeSnapshot().isEmpty());

        // The check finishes but the storage handle refuses the write: nothing saved, active cleared.
        Fake g = new Fake();
        g.saver = path -> { throw new IllegalStateException(SwappableStores.STOPPED_MESSAGE); };
        BackupVerifyScheduler s2 = sched(g);
        s2.enqueue(p("b.zip"));
        assertTrue(g.saves.isEmpty() && g.verified.isEmpty());
        assertTrue(s2.activeSnapshot().isEmpty());
    }

    @Test
    void activeClearedOnEveryExit() {
        Fake f = new Fake();
        BackupVerifyScheduler s = sched(f);
        // success
        s.enqueue(p("ok.zip"));
        assertTrue(s.activeSnapshot().isEmpty(), "success");
        // stop
        f.checker = path -> { throw new BackupVerifier.VerifyStoppedException(); };
        s.enqueue(p("stop.zip"));
        assertTrue(s.activeSnapshot().isEmpty(), "stop");
        // stopped storage
        f.checker = path -> new JsonObject();
        f.saver = path -> { throw new IllegalStateException(SwappableStores.STOPPED_MESSAGE); };
        s.enqueue(p("stopped.zip"));
        assertTrue(s.activeSnapshot().isEmpty(), "stopped storage");
        // other exception
        f.saver = path -> { throw new IllegalArgumentException("boom"); };
        s.enqueue(p("fail.zip"));
        assertTrue(s.activeSnapshot().isEmpty(), "failure");
        // out of policy
        s.enqueue("/outside/x.zip");
        assertTrue(s.activeSnapshot().isEmpty(), "out of policy");
        // an Error still leaves the set clean
        f.saver = path -> { };
        f.checker = path -> { throw new AssertionError("err"); };
        try {
            s.enqueue(p("err.zip"));
        } catch (AssertionError expected) {
            // the drain's caller sees it; the set must still be clean
        }
        assertTrue(s.activeSnapshot().isEmpty(), "error");
    }
}
