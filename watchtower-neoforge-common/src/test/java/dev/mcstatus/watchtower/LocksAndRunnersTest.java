package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** R49 T4b (D12): every begin-then-run lock goes through Jobs and is released when its work is refused. */
class LocksAndRunnersTest {

    private TestJobExecutors exec;
    private Jobs jobs;
    private WatchtowerRuntimeState state;

    @BeforeEach
    void setUp() {
        exec = new TestJobExecutors();
        jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("LocksAndRunnersTest"));
        state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
    }

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
    }

    private void bindInlineServerThread() {
        jobs.bindServerExecutor(Runnable::run);
        ServerThread.bind(Thread.currentThread());
    }

    @Test
    void releaseRunningLocksClearsScanAndMutate() {
        assertTrue(state.tryBeginModrinthScan());
        state.setModrinthScanStage("fetch", "Asking Modrinth");
        state.setModrinthScanUnits(3, 9);
        ModMutateJob job = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar",
                "proj", "ver_abc", "sha", "fp1");
        assertTrue(state.tryBeginMutate(job));

        state.releaseRunningLocksOnStop();

        assertFalse(state.isModrinthScanRunning());
        assertEquals("", state.getModrinthStage());
        assertEquals(0, state.getModrinthProgressTotal());
        assertFalse(state.isLastModrinthScanSuccess());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastModrinthScanMessage());
        assertFalse(state.isMutateBusy());
        assertNull(state.getActiveMutateJob());
        ModMutateJob kept = state.getMutateJob(job.id);
        assertNotNull(kept);
        assertEquals(ModMutateJob.STATE_FAILED, kept.state);
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, kept.error);
    }

    @Test
    void releaseRunningLocksLeavesAFinishedMutateJobAlone() {
        ModMutateJob job = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar",
                "proj", "ver_abc", "sha", "fp1");
        assertTrue(state.tryBeginMutate(job));
        assertTrue(job.transition(ModMutateJob.STATE_CANCELLED));

        state.releaseRunningLocksOnStop();

        assertFalse(state.isMutateBusy());
        assertEquals(ModMutateJob.STATE_CANCELLED, state.getMutateJob(job.id).state);
    }

    @Test
    void jobsAreTheBoundOnes() {
        assertTrue(state.jobs() == jobs);
        assertTrue(WatchtowerRuntimeState.jobsOf(state) == jobs);
        assertNotNull(WatchtowerRuntimeState.jobsOf(null));
        assertNotNull(new WatchtowerRuntimeState().jobs());
    }

    @Test
    void handOffWithNoServerRunsReleaseOnceAndNotTheWork() {
        AtomicInteger work = new AtomicInteger();
        AtomicInteger release = new AtomicInteger();

        assertFalse(state.handOff("modrinth-scan", work::incrementAndGet, release::incrementAndGet));

        assertEquals(0, work.get());
        assertEquals(1, release.get());
    }

    @Test
    void handOffWhenExecuteThrowsReleases() {
        jobs.bindServerExecutor(task -> {
            throw new IllegalStateException("server gone");
        });
        AtomicInteger release = new AtomicInteger();

        assertFalse(state.handOff("support-compose", () -> { }, release::incrementAndGet));

        assertEquals(1, release.get());
    }

    @Test
    void handOffRunsOnTheServerThread() {
        bindInlineServerThread();
        AtomicInteger work = new AtomicInteger();
        AtomicInteger release = new AtomicInteger();

        assertTrue(state.handOff("initial-discovery", work::incrementAndGet, release::incrementAndGet));

        assertEquals(1, work.get());
        assertEquals(0, release.get());
    }

    @Test
    void handOffQueuedThenWorldStopReleases() {
        List<Runnable> queued = new ArrayList<>();
        jobs.bindServerExecutor(queued::add);
        AtomicInteger work = new AtomicInteger();
        AtomicInteger release = new AtomicInteger();

        assertTrue(state.handOff("modrinth-scan", work::incrementAndGet, release::incrementAndGet));
        jobs.stopWorld(Duration.ofSeconds(1));
        queued.forEach(Runnable::run);

        assertEquals(0, work.get());
        assertEquals(1, release.get());
    }

    @Test
    void startJobRunsOnAJobsThreadUnderItsName() throws Exception {
        List<String> refused = new ArrayList<>();
        CompletableFuture<String> run = state.startJob("modrinth-scan", () -> "scanned", refused::add);

        assertNotNull(run);
        assertFalse(run.isDone());
        exec.runAll();
        assertEquals("scanned", run.get());
        assertTrue(refused.isEmpty());
        JobStatus line = jobs.status().stream().filter(s -> s.name().equals("modrinth-scan")).findFirst().orElseThrow();
        assertEquals(Owner.WORLD, line.owner());
        assertEquals(JobStatus.Kind.SINGLE_FLIGHT, line.kind());
        assertEquals(1, line.runs());
    }

    @Test
    void startJobAfterStopIsRefusedWithTheStopMessage() {
        jobs.stopAll(Duration.ZERO);
        List<String> refused = new ArrayList<>();

        assertNull(state.startJob("support-compose", () -> "x", refused::add));

        assertEquals(List.of(WatchtowerRuntimeState.STOPPED_MESSAGE), refused);
    }

    @Test
    void startJobWhileTheLastRunIsStillGoingIsRefused() {
        List<String> refused = new ArrayList<>();
        assertNotNull(state.startJob("mod-mutate", () -> "first", refused::add));

        assertNull(state.startJob("mod-mutate", () -> "second", refused::add));

        assertEquals(1, refused.size());
        assertFalse(refused.get(0).isBlank());
        assertFalse(refused.get(0).startsWith("text."), "rulebook text missing: " + refused.get(0));
    }

    @Test
    void startJobWhenTheExecutorRefusesReleases() {
        exec.rejectSubmits(true);
        List<String> refused = new ArrayList<>();

        assertNull(state.startJob("initial-discovery", () -> "x", refused::add));

        assertEquals(List.of(WatchtowerRuntimeState.STOPPED_MESSAGE), refused);
    }

    @Test
    void startJobFailureLooksLikeSupplyAsync() {
        CompletableFuture<String> run = state.startJob("support-compose", () -> {
            throw new IOException("disk full");
        }, msg -> { });
        exec.runAll();

        ExecutionException ex = org.junit.jupiter.api.Assertions.assertThrows(ExecutionException.class, run::get);
        assertInstanceOf(IOException.class, ex.getCause());
        CompletableFuture<String> handled = new CompletableFuture<>();
        run.handle((v, err) -> {
            handled.complete(err.getClass().getSimpleName() + "/" + err.getCause().getMessage());
            return null;
        });
        assertEquals(CompletionException.class.getSimpleName() + "/disk full", handled.join());
    }

    @Test
    void composeFinishRefusedReleasesTheReportLock() {
        assertTrue(state.tryBeginReport());
        Executor finish = SupportComposeRunner.serverThreadFor(state);
        AtomicInteger ran = new AtomicInteger();

        finish.execute(ran::incrementAndGet);

        assertEquals(0, ran.get());
        assertFalse(state.isReportRunning());
        assertFalse(state.isLastReportSuccess());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastReportMessage());
    }

    @Test
    void aFinishFromAnEarlierServerStartIsDroppedAndLeavesTheNewLockAlone() {
        // R49 final review M1: a start-1 finish arriving under start 2's Jobs must not end start 2's lock.
        bindInlineServerThread();
        Jobs begun = jobs;
        TestJobExecutors secondExec = new TestJobExecutors();
        Jobs second = new Jobs(secondExec.clock(), secondExec, org.slf4j.LoggerFactory.getLogger("watchtower-test"));
        second.bindServerExecutor(Runnable::run);
        state.bindJobs(second);
        assertTrue(state.tryBeginReport());
        AtomicInteger ran = new AtomicInteger();

        SupportComposeRunner.serverThreadFor(state, begun).execute(ran::incrementAndGet);

        assertEquals(0, ran.get());
        assertTrue(state.isReportRunning(), "start 2's lock is still held");
        SupportComposeRunner.serverThreadFor(state, second).execute(ran::incrementAndGet);
        assertEquals(1, ran.get());
    }

    @Test
    void composeFinishOnTheServerThreadRunsOnce() {
        bindInlineServerThread();
        assertTrue(state.tryBeginReport());
        AtomicInteger ran = new AtomicInteger();

        SupportComposeRunner.serverThreadFor(state).execute(ran::incrementAndGet);

        assertEquals(1, ran.get());
        assertTrue(state.isReportRunning(), "the finish body ends the lock, not the handoff");
    }

    @Test
    void discoveryFinishRefusedReleasesBothLocks() throws Exception {
        assertTrue(state.tryBeginDiscovery());
        assertTrue(state.tryBeginReport());
        List<String> feedback = new ArrayList<>();

        CompletableFuture<Void> done = InitialDiscoveryRunner.finishOnServerThread(null, state, feedback::add,
                new InitialDiscoveryRunner.Outcome(true, "ok", new com.google.gson.JsonObject(), null));

        assertTrue(done.isDone());
        assertFalse(state.isReportRunning());
        assertFalse(state.isDiscoveryRunning());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastDiscoveryMessage());
        assertEquals(List.of(WatchtowerRuntimeState.STOPPED_MESSAGE), feedback);
    }

    // --- Fix round 1 (D9) ---

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path serverDir;

    /** Runs {@code body} with setup ready and the report engine available, then puts the old values back. */
    private static void withSetupReady(ThrowingRunnable body) throws Exception {
        java.lang.reflect.Field ready = WatchtowerSetup.class.getDeclaredField("ready");
        java.lang.reflect.Field verified = dev.mcstatus.watchtower.core.storage.EngineAvailability.class.getDeclaredField("verified");
        java.lang.reflect.Field available = dev.mcstatus.watchtower.core.storage.EngineAvailability.class.getDeclaredField("available");
        ready.setAccessible(true);
        verified.setAccessible(true);
        available.setAccessible(true);
        boolean oldReady = ready.getBoolean(null);
        boolean oldVerified = verified.getBoolean(null);
        boolean oldAvailable = available.getBoolean(null);
        ready.setBoolean(null, true);
        verified.setBoolean(null, true);
        available.setBoolean(null, true);
        try {
            body.run();
        } finally {
            ready.setBoolean(null, oldReady);
            verified.setBoolean(null, oldVerified);
            available.setBoolean(null, oldAvailable);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static java.util.function.Consumer<String> throwingFeedback() {
        return msg -> {
            throw new IllegalStateException("feedback broke");
        };
    }

    @Test
    void scanBeginThatThrowsOnTheServerThreadEndsTheLock() throws Exception {
        withSetupReady(() -> {
            assertTrue(state.tryBeginModrinthScan());
            CompletableFuture<Void> f = ModrinthScanRunner.continueAfterBegin(new FakeServerContext(serverDir), state,
                    throwingFeedback());
            assertTrue(f.isDone());
            assertFalse(state.isModrinthScanRunning());
            assertEquals("feedback broke", state.getLastModrinthScanMessage());
        });
    }

    @Test
    void composeBeginThatThrowsEndsTheReportLock() throws Exception {
        withSetupReady(() -> {
            assertTrue(state.tryBeginReport());
            CompletableFuture<Void> f = SupportComposeRunner.continueAfterBegin(new FakeServerContext(serverDir), state,
                    throwingFeedback(), false);
            assertTrue(f.isDone());
            assertFalse(state.isReportRunning());
            assertEquals("feedback broke", state.getLastReportMessage());
        });
    }

    @Test
    void discoveryBeginThatThrowsEndsBothLocks() throws Exception {
        withSetupReady(() -> {
            assertTrue(state.tryBeginDiscovery());
            CompletableFuture<Void> f = InitialDiscoveryRunner.continueAfterBegin(new FakeServerContext(serverDir),
                    state, throwingFeedback());
            assertTrue(f.isDone());
            assertFalse(state.isDiscoveryRunning());
            assertFalse(state.isReportRunning(), "the report lock it took is ended too");
            assertEquals("feedback broke", state.getLastDiscoveryMessage());
        });
    }

    @Test
    void discoveryBeginThatThrowsLeavesAnotherRunsReportLockAlone() throws Exception {
        withSetupReady(() -> {
            assertTrue(state.tryBeginReport()); // someone else's compose
            assertTrue(state.tryBeginDiscovery());
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            InitialDiscoveryRunner.continueAfterBegin(new FakeServerContext(serverDir), state, msg -> {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("feedback broke");
                }
            });
            assertFalse(state.isDiscoveryRunning());
            assertTrue(state.isReportRunning(), "the compose still owns the report lock");
        });
    }

    @Test
    void mutateRefusedWhileTheLastRunIsGoingSaysAlreadyRunning() {
        ModMutateJob first = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        assertTrue(state.tryBeginMutate(first));
        ModMutateRunner.continueAfterBegin(null, state, first, null, null);
        ModMutateJob second = ModMutateJob.newQuarantine("acc_1", "owner", "bar", "bar-1.0.jar");

        ModMutateRunner.continueAfterBegin(null, state, second, null, null);

        assertEquals(ModMutateJob.STATE_FAILED, second.state);
        assertEquals("already_running", second.error_code);
        assertTrue(state.isMutateBusy(), "the first job keeps the lock");
    }

    @Test
    void mutateRefusedAfterStopSaysServerStopped() {
        jobs.stopAll(Duration.ZERO);
        ModMutateJob job = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(null, state, job, null, null);

        assertEquals("server_stopped", job.error_code);
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, job.error);
        assertFalse(state.isMutateBusy());
    }

    @Test
    void discoveryFinishRefusedSavesTheFailStatus() throws Exception {
        assertTrue(state.tryBeginDiscovery());
        assertTrue(state.tryBeginReport());
        FakeServerContext server = new FakeServerContext(serverDir);

        InitialDiscoveryRunner.finishOnServerThread(server, state, msg -> { },
                new InitialDiscoveryRunner.Outcome(true, "ok", new com.google.gson.JsonObject(), null));

        java.nio.file.Path status = WatchtowerPaths.watchtowerRoot(server).resolve(InitialDiscoveryRunner.STATUS_FILENAME);
        assertTrue(java.nio.file.Files.isRegularFile(status), "fail status saved");
        com.google.gson.JsonObject saved = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(status))
                .getAsJsonObject();
        assertTrue(saved.toString().contains(WatchtowerRuntimeState.STOPPED_MESSAGE), saved.toString());
    }

    @Test
    void sparkStartRepliesAreRead() {
        assertEquals(Optional.of(ServerContext.SparkOutcome.ALREADY_RUNNING),
                SparkAutoCaptureTrigger.classifyStartReply("[⚡] Profiler is already running!"));
        assertEquals(Optional.of(ServerContext.SparkOutcome.STARTED),
                SparkAutoCaptureTrigger.classifyStartReply("[⚡] Profiler is now running! (async)"));
        assertEquals(Optional.of(ServerContext.SparkOutcome.STARTED),
                SparkAutoCaptureTrigger.classifyStartReply("Allocation Profiler is now running! (built-in java)"));
        assertEquals(Optional.empty(),
                SparkAutoCaptureTrigger.classifyStartReply("[⚡] Starting a new profiler, please wait..."));
        assertEquals(Optional.empty(), SparkAutoCaptureTrigger.classifyStartReply(null));
    }
}
