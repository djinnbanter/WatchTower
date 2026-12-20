package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.StopReport;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 D10: a mod swap is never cut halfway at world stop. Interrupts are read between steps only. */
class ModMutateStopTest {

    @TempDir
    Path serverDir;

    @AfterEach
    void tearDown() {
        ModMutateRunner.onStepInterruptForTests = null;
        ModMutateRunner.onStepStartForTests = null;
        ModJarMetadataCacheScheduler.stop();
        Thread.interrupted(); // never leak an interrupt into the next test
        ModRuntime.clear();
    }

    private static WatchtowerRuntimeState stateOn(Jobs jobs) {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        return state;
    }

    @Test
    void aStartedFileStepRunsToItsEndWhenTheWorldStops() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(jobs);
        CountDownLatch inStep = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean stepFinished = new AtomicBoolean();
        AtomicBoolean interruptDeferred = new AtomicBoolean();
        AtomicBoolean interruptKept = new AtomicBoolean();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        ModMutateRunner.onStepInterruptForTests = release::countDown; // the stop's interrupt arrived mid-step

        jobs.once("mod-mutate-test", Owner.WORLD, () -> {
            try {
                ModMutateRunner.wholeStep(state, () -> {
                    inStep.countDown();
                    release.await();
                    stepFinished.set(true);
                    return null;
                });
            } catch (Throwable t) {
                failed.set(t);
            }
            // Fix round 2 (N1): the stop is held, not re-set, until the job's bookkeeping is written.
            interruptDeferred.set(!Thread.currentThread().isInterrupted() && ModMutateRunner.stopAsked());
            ModMutateRunner.restoreDeferredInterrupt();
            interruptKept.set(Thread.currentThread().isInterrupted());
        });
        assertTrue(inStep.await(5, TimeUnit.SECONDS), "the step began");

        StopReport report = jobs.stopWorld(Duration.ofSeconds(5));

        assertEquals(null, failed.get());
        assertTrue(stepFinished.get(), "the file step ran to its end");
        assertTrue(interruptDeferred.get(), "after the step the stop is held, and the flag is clear for the writes");
        assertTrue(interruptKept.get(), "the interrupt is set again once the job is done");
        assertTrue(report.stopped().contains("mod-mutate-test"), report.toString());
        assertTrue(report.stillRunning().isEmpty(), report.toString());
        jobs.stopAll(Duration.ofSeconds(5));
    }

    @Test
    void aFileStepPastTheBudgetShowsInTheStopReport() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(jobs);
        CountDownLatch inStep = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean stepFinished = new AtomicBoolean();

        jobs.once("mod-mutate-test", Owner.WORLD, () -> {
            try {
                ModMutateRunner.wholeStep(state, () -> {
                    inStep.countDown();
                    release.await();
                    stepFinished.set(true);
                    return null;
                });
            } catch (Exception ignored) {
            }
        });
        assertTrue(inStep.await(5, TimeUnit.SECONDS), "the step began");

        StopReport report = jobs.stopWorld(Duration.ofMillis(200)); // the step outlives the budget

        assertTrue(report.stillRunning().contains("mod-mutate-test"), report.toString());
        assertFalse(stepFinished.get(), "the step was not cut: it is still going");
        release.countDown();
        jobs.stopAll(Duration.ofSeconds(5));
        assertTrue(stepFinished.get(), "and it still ends whole");
    }

    @Test
    void aQuarantineAskedToStopBeforeItsMoveLeavesTheJarAlone() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(jobs);
        Path jar = seedJar();
        ModMutateJob job = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        assertTrue(state.tryBeginMutate(job));
        ModMutateRunner.continueAfterBegin(new FakeServerContext(serverDir), state, job, null, null);

        Thread.currentThread().interrupt(); // the world stop's interrupt, before the file step
        exec.runAll();
        Thread.interrupted();

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("server_stopped", job.error_code);
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, job.error);
        assertTrue(Files.isRegularFile(jar), "the jar was not moved");
    }

    @Test
    void aQuarantineWithNoStopMovesTheJar() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(jobs);
        Path jar = seedJar();
        ModMutateJob job = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        assertTrue(state.tryBeginMutate(job));
        ModMutateRunner.continueAfterBegin(new FakeServerContext(serverDir), state, job, null, null);

        exec.runAll();

        assertEquals(ModMutateJob.STATE_DONE, job.state, String.valueOf(job.error));
        assertFalse(Files.exists(jar), "the jar went to quarantine");
    }

    // --- Fix round 2 (D13) ---

    @Test
    void aStopDuringTheMoveStillWritesTheRestartNudge() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(jobs);
        Path jar = seedJar();
        AtomicBoolean stepRan = new AtomicBoolean();
        java.util.List<Boolean> interruptedDuringWrites = new java.util.concurrent.CopyOnWriteArrayList<>();
        // Each bookkeeping write after the move asks for the server folder on the mutate thread: record whether
        // that thread then carries the stop's interrupt, which would make its file writes fail.
        FakeServerContext server = new FakeServerContext(serverDir) {
            @Override
            public Path serverDirectory() {
                if (stepRan.get() && !Thread.currentThread().getName().contains(ModMutateRunner.APPLY_JOB)) {
                    interruptedDuringWrites.add(Thread.currentThread().isInterrupted());
                }
                return super.serverDirectory();
            }
        };
        CountDownLatch inStep = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModMutateRunner.onStepStartForTests = () -> {
            stepRan.set(true);
            inStep.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        ModMutateRunner.onStepInterruptForTests = release::countDown; // the stop lands mid-move
        ModMutateJob job = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        assertTrue(state.tryBeginMutate(job));

        java.util.concurrent.CompletableFuture<Void> run =
                ModMutateRunner.continueAfterBegin(server, state, job, null, null);
        assertTrue(inStep.await(5, TimeUnit.SECONDS), "the move began");
        StopReport report = jobs.stopWorld(Duration.ofSeconds(5));
        run.get(5, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_DONE, job.state, String.valueOf(job.error));
        assertFalse(Files.exists(jar), "the move finished");
        com.google.gson.JsonObject pending = dev.mcstatus.watchtower.core.report.state.StateManager
                .getModRestartPending(WatchtowerPaths.statePath(server));
        assertTrue(pending != null && pending.toString().contains("foo-1.0.jar"),
                "the restart nudge was written while the server stopped: " + pending);
        assertFalse(interruptedDuringWrites.isEmpty(), "the bookkeeping ran after the move");
        assertFalse(interruptedDuringWrites.contains(Boolean.TRUE),
                "the bookkeeping ran with the stop's interrupt set: " + interruptedDuringWrites);
        assertTrue(report.stopped().contains(ModMutateRunner.JOB), report.toString());
        jobs.stopAll(Duration.ofSeconds(5));
    }

    @Test
    void jobsStoppedBeforeTheFirstMoveCancelsTheStepsNotStarted() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs running = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("ModMutateStopTest"));
        WatchtowerRuntimeState state = stateOn(running);
        Path foo = seedJar();
        Path bar = Files.write(serverDir.resolve("mods").resolve("bar-1.0.jar"), new byte[] {4, 5, 6});
        byte[] fooBytes = ModMutateRunnerTest.modJar("foo");
        byte[] barBytes = ModMutateRunnerTest.modJar("bar");
        var digest = java.security.MessageDigest.getInstance("SHA-512");
        String fooSha = java.util.HexFormat.of().formatHex(digest.digest(fooBytes));
        String barSha = java.util.HexFormat.of().formatHex(digest.digest(barBytes));
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner",
                java.util.List.of(step("foo", "foo-1.0.jar", "v_foo", fooSha), step("bar", "bar-1.0.jar", "v_bar", barSha)), "fp1", false);
        assertTrue(state.tryBeginMutate(job));
        String fooVer = "{\"project_id\": \"proj\", \"loaders\": [\"neoforge\"], \"game_versions\": [\"1.21.1\"], \"version_number\": \"2.0\", \"files\": [{"
                + "\"primary\": true, \"url\": \"https://cdn.modrinth.com/data/proj/versions/v_foo/foo-2.0.jar\", "
                + "\"filename\": \"foo-2.0.jar\", \"hashes\": {\"sha512\": \"" + fooSha + "\"}}]}";
        String barVer = "{\"project_id\": \"proj\", \"loaders\": [\"neoforge\"], \"game_versions\": [\"1.21.1\"], \"version_number\": \"2.0\", \"files\": [{"
                + "\"primary\": true, \"url\": \"https://cdn.modrinth.com/data/proj/versions/v_bar/bar-2.0.jar\", "
                + "\"filename\": \"bar-2.0.jar\", \"hashes\": {\"sha512\": \"" + barSha + "\"}}]}";
        ModMutateRunner.continueAfterBegin(new FakeServerContext(serverDir), state, job,
                new dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher(url -> url.toString().contains("foo") ? fooBytes : barBytes),
                url -> url.contains("v_foo") ? fooVer : barVer);
        // The file-step thread can no longer be had: the jobs it comes from have stopped.
        Jobs stopped = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModMutateStopTest"));
        stopped.stopAll(Duration.ZERO);
        state.bindJobs(stopped);

        exec.runAll();

        assertEquals("server_stopped", job.error_code, String.valueOf(job.error));
        for (ModMutateJob.Step s : job.steps) {
            assertEquals(ModMutateJob.STATE_CANCELLED, s.state, s.mod_id);
            assertEquals("server_stopped", s.error_code, s.mod_id);
        }
        assertTrue(Files.isRegularFile(foo) && Files.isRegularFile(bar), "no jar was moved");
    }

    private static ModMutateJob.Step step(String modId, String jar, String versionId, String sha) {
        ModMutateJob.Step s = new ModMutateJob.Step();
        s.mod_id = modId;
        s.jar_basename = jar;
        s.project_id = "proj";
        s.version_id = versionId;
        s.expected_sha512 = sha;
        return s;
    }

    private Path seedJar() throws Exception {
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        ModMutateRunnerTest.writeSnapshot(serverDir, "1.21.1");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        return Files.write(mods.resolve("foo-1.0.jar"), new byte[] {1, 2, 3});
    }
}
