package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupVerifySchedulerBootTest {

    @TempDir
    Path temp;

    @Test
    void bootSettlesARunningTestRestoreAsInterrupted() throws Exception {
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j1", "a.zip", "d"));

        BackupVerifyScheduler.settleInterruptedRestore(state);

        JsonObject job = StateManager.getBackupTestRestore(state);
        assertEquals("interrupted", job.get("status").getAsString());
        assertEquals("The server stopped during the test restore.", job.get("error").getAsString());
    }

    @Test
    void aJobStartedAfterBootIsNotSettled() throws Exception {
        // RC A8 (tidy-up L322): a test restore started just after bind must not be marked interrupted by the boot settle.
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        java.time.Instant boot = java.time.Instant.now().minusSeconds(5);
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j3", "c.zip", "d"));

        BackupVerifyScheduler.settleInterruptedRestore(state, boot);

        assertEquals("running", StateManager.getBackupTestRestore(state).get("status").getAsString());
    }

    @Test
    @org.junit.jupiter.api.Timeout(60)
    void settleHoldsTheStateLockFromReadToWrite() throws Exception {
        // RC A8 review: a restore written between the settle's read and its write was overwritten. The settle
        // must take the state-file lock before it reads, so a writer holding that lock keeps the settle waiting.
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j5", "e.zip", "d"));
        java.time.Instant boot = java.time.Instant.now().minusSeconds(5);
        // Warm up: load every class on the settle path here, so the settle thread below cannot be seen
        // blocked on a class-init lock. The job started after boot, so this call leaves it alone.
        BackupVerifyScheduler.settleInterruptedRestore(state, boot);
        Object lock = dev.mcstatus.watchtower.core.util.WatchtowerPathLocks.lockFor(state);
        String lockName = lock.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(lock));
        java.lang.management.ThreadMXBean threads = java.lang.management.ManagementFactory.getThreadMXBean();
        Thread settle = new Thread(() -> {
            try {
                BackupVerifyScheduler.settleInterruptedRestore(state, boot);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, "a8-settle-under-test");
        boolean waitedOnTheStateLock = false;
        synchronized (lock) {
            settle.start();
            // No time cap here: @Timeout ends a hang. Stop once the thread waits on this lock or has ended.
            while (settle.isAlive()) {
                java.lang.management.ThreadInfo info = threads.getThreadInfo(settle.threadId());
                if (info != null && info.getThreadState() == Thread.State.BLOCKED
                        && lockName.equals(info.getLockName())
                        && info.getLockOwnerId() == Thread.currentThread().threadId()) {
                    waitedOnTheStateLock = true;
                    break;
                }
                Thread.onSpinWait();
            }
        }
        settle.join();
        assertTrue(waitedOnTheStateLock, "the settle read the job without waiting on the state-file lock");
        assertEquals("running", StateManager.getBackupTestRestore(state).get("status").getAsString());
    }

    @Test
    void aJobFromBeforeBootIsStillSettled() throws Exception {
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j4", "d.zip", "d"));
        java.time.Instant boot = java.time.Instant.now().plusSeconds(5);

        BackupVerifyScheduler.settleInterruptedRestore(state, boot);

        assertEquals("interrupted", StateManager.getBackupTestRestore(state).get("status").getAsString());
    }

    @Test
    void bindSettlesOnTheSchedulersOwnThreadNotTheCaller() throws Exception {
        // R49 T4a: named rewrite. The sleep-and-poll loop and the source pin are replaced by a test Jobs: the settle
        // is queued as a job by bind (so it has not run on the caller when bind returns) and runs on runAll().
        Path state = WatchtowerPaths.statePath(new ModMutateRunnerTest.FakeServer(temp));
        Files.createDirectories(state.getParent());
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j2", "b.zip", "d"));
        dev.mcstatus.watchtower.runtime.TestJobExecutors exec = new dev.mcstatus.watchtower.runtime.TestJobExecutors();
        // T4c fix round 1 (D12 item 5): boot is one second after the saved job started, on a fixed clock. With the
        // system clock the two instants could be equal, and a job "started at or after boot" is rightly left alone.
        java.time.Instant started = java.time.Instant.parse(
                StateManager.getBackupTestRestore(state).get("started_at").getAsString());
        java.time.Clock boot = java.time.Clock.fixed(started.plusSeconds(1), java.time.ZoneOffset.UTC);
        try (AutoCloseable ignored = JobsTestKit.bound(JobsTestKit.jobs(exec))) {
            BackupVerifyScheduler.get().bind(new ModMutateRunnerTest.FakeServer(temp), boot);
            try {
                assertEquals("running", StateManager.getBackupTestRestore(state).get("status").getAsString(),
                        "bind must not settle on the caller's thread");
                assertTrue(exec.events().contains("submit:watchtower-backup-verify"), exec.events().toString());
                exec.runAll();
                assertEquals("interrupted", StateManager.getBackupTestRestore(state).get("status").getAsString(),
                        "bind settles the saved job");
            } finally {
                BackupVerifyScheduler.get().unbind();
            }
        }
    }

    @Test
    void verifyAndRestoreShareOneQueueAndUnbindLeavesNothingRunning() throws Exception {
        dev.mcstatus.watchtower.runtime.TestJobExecutors exec = new dev.mcstatus.watchtower.runtime.TestJobExecutors();
        java.util.List<String> order = new java.util.ArrayList<>();
        try (AutoCloseable ignored = JobsTestKit.bound(JobsTestKit.jobs(exec))) {
            BackupVerifyScheduler.get().bind(new ModMutateRunnerTest.FakeServer(temp));
            try {
                BackupVerifyScheduler.get().submitRestore(() -> order.add("restore"));
                assertTrue(BackupVerifyScheduler.get().isRestoreBusy());
                exec.runAll();
                assertEquals(java.util.List.of("restore"), order, "the restore ran after the boot settle");
                assertTrue(!BackupVerifyScheduler.get().isRestoreBusy());
                assertEquals(0, exec.pending(), "one drain job, ended");
            } finally {
                BackupVerifyScheduler.get().unbind();
            }
        }
    }

    @Test
    void bootLeavesNoJobAlone() throws Exception {
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());

        BackupVerifyScheduler.settleInterruptedRestore(state);

        assertEquals(0, StateManager.getBackupTestRestore(state).entrySet().size());
    }
}
