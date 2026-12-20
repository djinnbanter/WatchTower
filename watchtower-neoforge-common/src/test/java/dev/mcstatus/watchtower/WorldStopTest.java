package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.StopReport;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R49 T4a: what a world stop clears, and what may not start again after a stop (plan Task 4, WorldStopTest).
 * The plan's {@code releaseRunningLocksClearsScanAndMutate} and {@code composeFinishesOnce} live in T4b's
 * {@link LocksAndRunnersTest} ({@code releaseRunningLocksClearsScanAndMutate}, {@code composeFinishOnTheServerThreadRunsOnce}).
 * T4c adds the stop of a running mods-deep, activity-gap and mod-jar-meta run on real threads.
 */
class WorldStopTest {

    @TempDir
    Path dir;

    @AfterEach
    void tearDown() {
        ModsDeepJobScheduler.stop();
        ActivityGapBackfillScheduler.stop();
        ModJarMetadataCacheScheduler.stop();
        // A test stop must not leave the next test with refusing schedulers.
        ModsDeepJobScheduler.startBootSeed(null);
        ActivityGapBackfillScheduler.startBootCatchup(null);
        ModJarMetadataCacheScheduler.startBootWarm(null);
        WatchtowerDiskWriter.stop();
        WatchtowerDiskWriter.start();
    }

    @Test
    void overrideClearedOnWorldStop() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        scheduler.bindJobs(jobs);
        scheduler.applyScheduleFromConf(ReportSchedule.interval(30));
        scheduler.setReportSchedule(ReportSchedule.interval(5));
        assertEquals(ReportSchedule.interval(5), scheduler.effectiveSchedule());

        jobs.stopWorld(Duration.ofSeconds(1));

        assertNull(scheduler.schedule().override(), "the next world must not inherit this world's override");
        assertEquals(ReportSchedule.interval(30), scheduler.effectiveSchedule(), "the conf schedule stays");
    }

    @Test
    void censusCacheClearedOnWorldStop() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        LiveMetricsService live = new LiveMetricsService(new InMemoryMetricsStore());
        live.registerWorldStop(jobs);
        JsonObject census = new JsonObject();
        census.addProperty("census_at", "2026-11-13T12:00:00Z");
        live.publishEntityScanForTest(120, 40, census, true);
        live.recordSample(JobsTestKit.sample(30.0));
        JsonObject storage = new JsonObject();
        storage.addProperty("world_mb", 512);
        live.publishStorageForTest(storage);

        jobs.stopWorld(Duration.ofSeconds(1));

        assertNull(live.latestWorldCensus(), "census");
        assertEquals(-1, live.entitySnapshot().entities(), "entity scan");
        assertNull(live.lastSample(), "last tick sample");
        assertEquals(0, live.storageForTest().size(), "storage scan");
    }

    @Test
    void trioDoesNotReviveAfterStop() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        ServerContext server = JobsTestKit.server(dir, null);
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            ModsDeepJobScheduler.stop();
            ActivityGapBackfillScheduler.stop();
            ModJarMetadataCacheScheduler.stop();

            ModsDeepJobScheduler.enqueue(server, "late");
            ActivityGapBackfillScheduler.enqueue(server, "late");
            ModJarMetadataCacheScheduler.requestRebuild(server, "late");

            assertEquals(0, exec.pending(), "a stopped scheduler must not start a new run");
            assertFalse(ModsDeepJobScheduler.isRunning());
            assertFalse(ActivityGapBackfillScheduler.isRunning());
            assertFalse(ModJarMetadataCacheScheduler.isRunning());
        }
    }

    @Test
    void trioRefusesAfterAWorldStopWithoutThrowing() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        ServerContext server = JobsTestKit.server(dir, null);
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            jobs.stopWorld(Duration.ofSeconds(1));

            ModsDeepJobScheduler.enqueue(server, "late");
            ActivityGapBackfillScheduler.enqueue(server, "late");
            ModJarMetadataCacheScheduler.requestRebuild(server, "late");

            assertEquals(0, exec.pending());
            assertFalse(ModsDeepJobScheduler.isRunning());
            assertFalse(ActivityGapBackfillScheduler.isRunning());
            assertFalse(ModJarMetadataCacheScheduler.isRunning());
        }
    }

    @Test
    void trioStartsAgainOnTheNextBoot() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        ServerContext server = JobsTestKit.server(dir, null);
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            ModsDeepJobScheduler.stop();
            ModsDeepJobScheduler.startBootSeed(server);
            ModsDeepJobScheduler.enqueue(server, "next-world");
            assertTrue(ModsDeepJobScheduler.isRunning(), "a new boot lets runs start again");
            exec.runAll();
            assertFalse(ModsDeepJobScheduler.isRunning());
        }
    }

    @Test
    void diskWriterFlushIsNotStop() throws Exception {
        Path target = dir.resolve("flushed.txt");
        assertTrue(WatchtowerDiskWriter.submit("first", () -> Files.writeString(target, "one")));
        assertTrue(WatchtowerDiskWriter.flush(Duration.ofSeconds(10)));
        assertEquals("one", Files.readString(target), "flush waits for queued writes");
        assertTrue(WatchtowerDiskWriter.isRunning(), "flush keeps the writer");
        AtomicInteger after = new AtomicInteger();
        assertTrue(WatchtowerDiskWriter.submit("after", after::incrementAndGet));
        assertTrue(WatchtowerDiskWriter.flush(Duration.ofSeconds(10)));
        assertEquals(1, after.get());

        WatchtowerDiskWriter.stop();
        assertFalse(WatchtowerDiskWriter.submit("late", after::incrementAndGet), "stop means stop");
        assertFalse(WatchtowerDiskWriter.isRunning());
        WatchtowerDiskWriter.start();
        assertTrue(WatchtowerDiskWriter.submit("next", after::incrementAndGet));
        assertTrue(WatchtowerDiskWriter.flush(Duration.ofSeconds(10)));
        assertEquals(2, after.get());
    }

    @Test
    void slowLiveScansAreWorldJobsAndARefusalFreesTheirFlag() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        LiveMetricsService live = new LiveMetricsService(new InMemoryMetricsStore());
        ServerContext server = JobsTestKit.server(dir, JobsTestKit.sample(20.0));
        live.registerWorldStop(jobs);
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            live.refreshSlowMetricsForTest(server, 1_000_000L);
            assertTrue(exec.events().containsAll(java.util.List.of("submit:watchtower-live-storage",
                    "submit:watchtower-live-thermal", "submit:watchtower-live-system")), exec.events().toString());
            jobs.stopWorld(Duration.ofSeconds(1));
            live.refreshSlowMetricsForTest(server, 2_000_000L);
            assertEquals(0, exec.pending(), "a stopped world starts no scan");
            jobs.start();
            int before = exec.events().size();
            live.refreshSlowMetricsForTest(server, 3_000_000L);
            assertEquals(3, exec.events().subList(before, exec.events().size()).stream()
                    .filter(e -> e.startsWith("submit:watchtower-live-")).count(),
                    "a refused scan must not leave its running flag set");
        }
    }

    // T4c (T4a review carry 1): a run in progress ends at the server stop, not on its own daemon thread.
    @Test
    void stopAllInterruptsARunningModsDeepRun() throws Exception {
        assertRunInterruptedByStop("mods-deep", server -> ModsDeepJobScheduler.enqueue(server, "test"),
                ModsDeepJobScheduler::isRunning);
    }

    @Test
    void stopAllInterruptsARunningActivityGapRun() throws Exception {
        assertRunInterruptedByStop("activity-gap", server -> ActivityGapBackfillScheduler.enqueue(server, "test"),
                ActivityGapBackfillScheduler::isRunning);
    }

    @Test
    void stopAllInterruptsARunningModJarMetaRun() throws Exception {
        assertRunInterruptedByStop("mod-jar-meta", server -> ModJarMetadataCacheScheduler.requestRebuild(server, "test"),
                ModJarMetadataCacheScheduler::isRunning);
    }

    /**
     * Starts {@code job} on a real-thread {@code Jobs} with a server whose folder read blocks until interrupted,
     * then stops everything: the run must see the interrupt, end inside the budget and free its guard.
     */
    private void assertRunInterruptedByStop(String job, java.util.function.Consumer<ServerContext> begin,
                                            java.util.function.BooleanSupplier running) throws Exception {
        Jobs jobs = new Jobs(java.time.Clock.systemUTC(), JobExecutorFactory.real(),
                org.slf4j.LoggerFactory.getLogger("watchtower-test"));
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        ServerContext server = blockingServer(inside, interrupted);
        // Another class in this JVM may have stopped the schedulers; a boot call lets runs start again.
        ModsDeepJobScheduler.startBootSeed(null);
        ActivityGapBackfillScheduler.startBootCatchup(null);
        ModJarMetadataCacheScheduler.startBootWarm(null);
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            begin.accept(server);
            assertTrue(inside.await(10, TimeUnit.SECONDS), job + " run reached its first folder read");
            assertTrue(running.getAsBoolean(), job + " is running before the stop");

            StopReport report = jobs.stopAll(Duration.ofSeconds(10));

            assertTrue(interrupted.await(0, TimeUnit.SECONDS), job + " run was interrupted by the stop");
            assertTrue(report.stopped().contains(job), () -> job + " not stopped: " + report);
            assertFalse(report.stillRunning().contains(job), () -> job + " still running: " + report);
            assertFalse(running.getAsBoolean(), job + " guard is free after the stop");
        }
    }

    /** A server whose {@code serverDirectory()} waits until the calling thread is interrupted. */
    private ServerContext blockingServer(CountDownLatch inside, CountDownLatch interrupted) {
        ServerContext plain = JobsTestKit.server(dir, null);
        CountDownLatch never = new CountDownLatch(1);
        return (ServerContext) java.lang.reflect.Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> {
                    if (method.getName().equals("serverDirectory")) {
                        inside.countDown();
                        try {
                            never.await();
                        } catch (InterruptedException e) {
                            interrupted.countDown();
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("stopped");
                        }
                    }
                    return method.invoke(plain, args);
                });
    }

    // T4c fix round 1 (D12 item 2): after a server start has bound its Jobs, a caller that comes after
    // ModRuntime.clear() gets that stopped Jobs, which refuses; it does not get the shared unbound one.
    @Test
    void lateCallerAfterTheServerStopIsRefused() {
        dev.mcstatus.watchtower.runtime.ServerContext ctxBefore = dev.mcstatus.watchtower.runtime.ModRuntime.context();
        WatchtowerRuntimeState stateBefore = dev.mcstatus.watchtower.runtime.ModRuntime.state();
        WatchtowerScheduler schedulerBefore = dev.mcstatus.watchtower.runtime.ModRuntime.scheduler();
        Jobs unbound = WatchtowerRuntimeState.jobsOf(null);
        Jobs jobs = JobsTestKit.jobs(new TestJobExecutors());
        try {
            WatchtowerRuntimeState state = new WatchtowerRuntimeState();
            state.bindJobs(jobs);
            WatchtowerRuntimeState.bindServerJobs(jobs);
            dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(state, new WatchtowerScheduler());
            jobs.stopAll(Duration.ofSeconds(10));
            dev.mcstatus.watchtower.runtime.ModRuntime.clear();

            assertSame(jobs, CurrentJobs.get(), "a late caller reads the stopped server Jobs");
            assertSame(jobs, WatchtowerRuntimeState.jobsOf(null));
            assertSame(jobs, new WatchtowerRuntimeState().jobs(), "a state with nothing bound reads it too");
            org.junit.jupiter.api.Assertions.assertThrows(dev.mcstatus.watchtower.runtime.JobsStopped.class,
                    () -> CurrentJobs.get().once("late", dev.mcstatus.watchtower.runtime.Owner.WORLD, () -> { }),
                    "no new thread after the stop");
            org.junit.jupiter.api.Assertions.assertThrows(dev.mcstatus.watchtower.runtime.JobsStopped.class,
                    () -> WatchtowerRuntimeState.jobsOf(null).periodic("late-server",
                            dev.mcstatus.watchtower.runtime.Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, () -> { }));
        } finally {
            WatchtowerRuntimeState.bindServerJobs(null);
            dev.mcstatus.watchtower.runtime.ModRuntime.set(ctxBefore, null);
            dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(stateBefore, schedulerBefore);
        }
        assertSame(unbound, WatchtowerRuntimeState.jobsOf(null), "with no server Jobs the test fallback is back");
    }

    // Fix round 2 (review I2): once stopAll has waited for the host sampler's thread and named it, the loader's
    // LiveHostSampler.stop() must not wait for it again (it used to join for up to 5 s after the budget).
    @Test
    void hostSamplerStopAddsNoWaitAfterTheJobsBudget() throws Exception {
        Jobs jobs = new Jobs(java.time.Clock.systemUTC(), JobExecutorFactory.real(),
                org.slf4j.LoggerFactory.getLogger("watchtower-test"));
        CountDownLatch inPass = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean release = new java.util.concurrent.atomic.AtomicBoolean();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            // A pass that ignores the interrupt, like a stuck read.
            LiveHostSampler.setAfterPassForTest(() -> {
                inPass.countDown();
                while (!release.get()) {
                    Thread.onSpinWait();
                }
            });
            LiveHostSampler.start(JobsTestKit.server(dir, null), new InMemoryMetricsStore(), false);
            assertTrue(inPass.await(20, TimeUnit.SECONDS), "the sampler is in its pass");

            StopReport report = jobs.stopAll(Duration.ofMillis(200));
            assertTrue(report.stillRunning().contains("live-host"), report::toString);

            long began = System.nanoTime();
            LiveHostSampler.stop();
            long tookMs = (System.nanoTime() - began) / 1_000_000L;
            assertTrue(tookMs < 2_000, "stop waited " + tookMs + " ms after the budget");
        } finally {
            release.set(true);
            LiveHostSampler.stop();
        }
    }
}
