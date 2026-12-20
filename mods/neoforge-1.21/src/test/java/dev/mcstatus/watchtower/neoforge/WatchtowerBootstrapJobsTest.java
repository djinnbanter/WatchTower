package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.JobsStopped;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.StopReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R49 T4c: the loader's start and stop of one server's {@code Jobs} (the seam under the NeoForge events). */
class WatchtowerBootstrapJobsTest {

    private final List<String> infos = Collections.synchronizedList(new ArrayList<>());
    private final List<String> warns = Collections.synchronizedList(new ArrayList<>());
    private final WatchtowerBootstrap.JobsLifecycle.StopLog log = new WatchtowerBootstrap.JobsLifecycle.StopLog() {
        @Override
        public void info(String line) {
            infos.add(line);
        }

        @Override
        public void warn(String line) {
            warns.add(line);
        }
    };

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
        WatchtowerRuntimeState.bindServerJobs(null);
    }

    @Test
    void bindMakesTheJobsTheOneHolderAndRegistersTheScheduler() {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        Jobs jobs = WatchtowerBootstrap.JobsLifecycle.bind(state, scheduler, Runnable::run, Clock.systemUTC(),
                JobExecutorFactory.real());

        assertSame(jobs, state.jobs(), "the state answers this start's Jobs");
        scheduler.applyScheduleFromConf(ReportSchedule.interval(30));
        scheduler.setReportSchedule(ReportSchedule.interval(5));
        jobs.stopWorld(Duration.ofSeconds(1));
        assertEquals(ReportSchedule.interval(30), scheduler.effectiveSchedule(),
                "the scheduler's world-stop step is on this Jobs");

        Jobs next = WatchtowerBootstrap.JobsLifecycle.bind(state, scheduler, Runnable::run, Clock.systemUTC(),
                JobExecutorFactory.real());
        assertFalse(next == jobs, "each server start gets its own Jobs");
        assertSame(next, state.jobs());
    }

    @Test
    void beginHandoffsRunOnceTheServerIsBound() {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger released = new AtomicInteger();
        ServerThread.bind(Thread.currentThread());

        assertFalse(state.handOff("modrinth-scan", ran::incrementAndGet, released::incrementAndGet),
                "unbound: the begin route answers 503");
        assertEquals(1, released.get());

        WatchtowerBootstrap.JobsLifecycle.bind(state, new WatchtowerScheduler(), Runnable::run, Clock.systemUTC(),
                JobExecutorFactory.real());
        assertTrue(state.handOff("modrinth-scan", ran::incrementAndGet, released::incrementAndGet),
                "bound: the begin route's work reaches the server thread");
        assertEquals(1, ran.get(), "the work ran on the server thread");
        assertEquals(1, released.get(), "nothing was released");
    }

    @Test
    void stopEndsARunningJobAndLogsOneLine() throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        Jobs jobs = WatchtowerBootstrap.JobsLifecycle.bind(state, new WatchtowerScheduler(), Runnable::run,
                Clock.systemUTC(), JobExecutorFactory.real());
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        jobs.<Void>singleFlight("mods-deep", Owner.WORLD).start(() -> {
            inside.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return null;
        });
        assertTrue(inside.await(10, TimeUnit.SECONDS));

        StopReport report = WatchtowerBootstrap.JobsLifecycle.stop(jobs, Clock.systemUTC(), log);

        assertTrue(interrupted.await(0, TimeUnit.SECONDS), "the stop interrupted the run");
        assertTrue(report.clean(), report::toString);
        assertTrue(report.stopped().contains("mods-deep"), report::toString);
        assertEquals(1, infos.size(), infos::toString);
        assertTrue(infos.get(0).matches("WatchTower stopped \\d+ jobs in \\d+ ms\\."), infos.get(0));
        assertEquals(List.of(), warns);
        assertThrows(JobsStopped.class, () -> jobs.once("late", Owner.SERVER, () -> { }),
                "the stopped Jobs refuses new work until the next start");
        assertSame(jobs, state.jobs(), "it stays bound, so late callers are refused, not started");
        assertFalse(state.handOff("modrinth-scan", () -> { }, null), "no handoff after the stop");
        assertSame(jobs, WatchtowerRuntimeState.jobsOf(null),
                "a caller after ModRuntime.clear() reads this stopped Jobs, not the unbound one");
        assertThrows(JobsStopped.class, () -> WatchtowerRuntimeState.jobsOf(null).once("late", Owner.WORLD, () -> { }));
    }

    @Test
    void stopNamesAJobThatOutlivesTheBudget() {
        StuckExecutors stuck = new StuckExecutors();
        Jobs jobs = WatchtowerBootstrap.JobsLifecycle.bind(new WatchtowerRuntimeState(), new WatchtowerScheduler(),
                Runnable::run, stuck.clock, stuck);
        jobs.once("spark-auto-capture", Owner.WORLD, () -> { });
        Instant before = stuck.clock.instant();

        StopReport report = WatchtowerBootstrap.JobsLifecycle.stop(jobs, stuck.clock, log);

        assertEquals(WatchtowerBootstrap.JobsLifecycle.STOP_BUDGET, Duration.between(before, stuck.clock.instant()),
                "the stop waits the 10 s budget and no longer");
        assertEquals(List.of("spark-auto-capture"), report.stillRunning());
        assertEquals(List.of(), infos);
        assertEquals(1, warns.size(), warns::toString);
        assertEquals("WatchTower stopped 0 jobs in 10000 ms. Still running after the limit, left to end on their own"
                + " (1): spark-auto-capture.", warns.get(0));
    }

    // Fix round 2 (review I1): a step that throws is logged with its name, and the later steps still run.
    @Test
    void aThrowingStopStepDoesNotSkipStorageClose() {
        List<String> ran = new ArrayList<>();
        WatchtowerBootstrap.JobsLifecycle.runSteps(log,
                WatchtowerBootstrap.JobsLifecycle.step("locks", () -> ran.add("locks")),
                WatchtowerBootstrap.JobsLifecycle.step("dashboard stop", () -> {
                    throw new IllegalStateException("pool would not shut");
                }),
                WatchtowerBootstrap.JobsLifecycle.step("auth shutdown", () -> {
                    throw new NoClassDefFoundError("gone");
                }),
                WatchtowerBootstrap.JobsLifecycle.step("storage close", () -> ran.add("storage close")));

        assertEquals(List.of("locks", "storage close"), ran, "storage still closes");
        assertEquals(2, warns.size(), warns::toString);
        assertTrue(warns.get(0).contains("dashboard stop") && warns.get(0).contains("pool would not shut"), warns.get(0));
        assertTrue(warns.get(1).contains("auth shutdown"), warns.get(1));
    }

    @Test
    void everyStopStepAfterTheBudgetGoesThroughTheHelper() throws Exception {
        String text = Files.readString(Path.of(
                "src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java"), StandardCharsets.UTF_8);
        String stop = between(text, "public static void onServerStopping", "static final class JobsLifecycle");
        int steps = stop.indexOf("JobsLifecycle.runSteps(");
        assertTrue(steps > stop.indexOf("JobsLifecycle.stop("), "the steps come after the jobs budget");
        List<String> calls = List.of("STATE.releaseRunningLocksOnStop()", "HTTP.stop()", "RulebookScheduler.get().stop()",
                "OpsPollScheduler.get().unbind()", "AlwaysOnOpsLogScheduler.get().unbind()",
                "BackupPollScheduler.get().unbind()", "BackupVerifyScheduler.get().unbind()",
                "PlayerDirectoryPollScheduler.get().unbind()", "BootStartupProfileScheduler.stop()",
                "ExternalKillPostmortemScheduler.stop()", "HangWatchdog.stop()", "ModsDeepJobScheduler.stop()",
                "LiveHostSampler.stop()", "ModJarMetadataCacheScheduler.stop()", "ActivityGapBackfillScheduler.stop()",
                "DashboardAuthServices.shutdown()", "WatchtowerDiskWriter.stop()", "SCHEDULER.sampleNow(ctx)",
                "LiveMetricsService.get().unbindServer()", "WatchtowerBootStorage.close()");
        String[] segments = stop.substring(steps).split("JobsLifecycle\\.step\\(\"");
        for (String call : calls) {
            assertTrue(stop.indexOf(call) > steps, call + " runs inside runSteps");
            List<String> holding = java.util.Arrays.stream(segments).skip(1).filter(g -> g.contains(call)).toList();
            assertEquals(1, holding.size(), call + " is in exactly one named step");
            assertEquals(1, calls.stream().filter(c -> holding.get(0).contains(c)).count(),
                    call + " has its step to itself");
        }
    }

    @Test
    void loaderOrderIsBindFirstAndStopAllFirst() throws Exception {
        String text = Files.readString(Path.of(
                "src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java"), StandardCharsets.UTF_8);
        String start = between(text, "public static void onServerStarted", "public static void onServerTick");
        int bindThread = start.indexOf("ServerThread.bind(");
        int writer = start.indexOf("WatchtowerDiskWriter.start()");
        int bindJobs = start.indexOf("JobsLifecycle.bind(");
        int services = start.indexOf("ModRuntime.bindServices(");
        int firstScheduler = start.indexOf("LiveMetricsService.get().bindServer(ctx)");
        assertTrue(bindThread >= 0 && writer > bindThread && bindJobs > writer && services > bindJobs,
                "thread, then disk writer, then Jobs, then services");
        assertTrue(firstScheduler > services, "Jobs is bound before any scheduler starts");
        assertTrue(start.indexOf("WatchtowerSetup.ensureReady") > bindJobs, "and before setup or storage open");

        String stop = between(text, "public static void onServerStopping", "static final class JobsLifecycle");
        int stopAll = stop.indexOf("JobsLifecycle.stop(");
        int locks = stop.indexOf("STATE.releaseRunningLocksOnStop()");
        int writerStop = stop.indexOf("WatchtowerDiskWriter.stop()");
        int close = stop.indexOf("WatchtowerBootStorage.close()");
        int fin = stop.indexOf("} finally {");
        int unbind = stop.indexOf("ServerThread.unbind()");
        assertTrue(stopAll >= 0 && locks > stopAll && writerStop > stopAll && close > writerStop,
                "jobs stop first; the writer stop and storage close come after the budget");
        assertTrue(fin > close && unbind > fin, "the server thread is unbound in a finally");
    }

    private static String between(String text, String from, String to) {
        int a = text.indexOf(from);
        assertTrue(a >= 0, from);
        int b = text.indexOf(to, a);
        assertTrue(b > a, to);
        return text.substring(a, b);
    }

    /** Work never runs and never ends; waiting for it spends the whole wait on a clock that only the wait moves. */
    private static final class StuckExecutors implements JobExecutorFactory {
        final MovingClock clock = new MovingClock();

        @Override
        public Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate, Runnable work) {
            return stuck();
        }

        @Override
        public Running submit(String threadName, Duration delay, Runnable work) {
            return stuck();
        }

        @Override
        public OwnThread newThread(String threadName, Runnable body) {
            throw new UnsupportedOperationException("not used");
        }

        private Running stuck() {
            return new Running() {
                @Override
                public void cancel() {
                }

                @Override
                public boolean awaitDone(Duration wait) {
                    clock.advance(wait.isNegative() ? Duration.ZERO : wait);
                    return false;
                }

                @Override
                public boolean isDone() {
                    return false;
                }
            };
        }
    }

    private static final class MovingClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-13T12:00:00Z");

        synchronized void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
