package dev.mcstatus.watchtower.runtime;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobsTest {

    private static final Duration BUDGET = Duration.ofSeconds(10);

    private final TestJobExecutors ex = new TestJobExecutors();
    private final RecordingLog log = new RecordingLog();
    private final Jobs jobs = new Jobs(ex.clock(), ex, log.logger());

    @AfterEach
    void clearFlags() {
        System.clearProperty("watchtower.testBuild");
        System.clearProperty("watchtower.fault.job");
    }

    @Test
    void periodicRunsOnRunAll() {
        AtomicInteger runs = new AtomicInteger();
        JobHandle h = jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ofSeconds(5), runs::incrementAndGet);

        assertEquals(0, runs.get(), "nothing runs before runAll");
        ex.runAll();
        ex.runAll();

        assertEquals(2, runs.get());
        assertTrue(h.isActive());
        assertEquals(List.of("schedule:watchtower-ops-poll"), ex.events());
        JobStatus s = only("ops-poll");
        assertEquals(Owner.WORLD, s.owner());
        assertEquals(JobStatus.Kind.PERIODIC, s.kind());
        assertEquals(JobStatus.State.WAITING, s.state());
        assertEquals(2, s.runs());
        assertEquals(0, s.failures());
    }

    @Test
    void singleFlightSecondStartAlreadyRunning() throws Exception {
        SingleFlight<String> scan = jobs.singleFlight("modrinth-scan", Owner.WORLD);

        SingleFlight.Start<String> first = scan.start(() -> "done");
        SingleFlight.Start<String> second = scan.start(() -> "second");

        SingleFlight.Started<?> started = assertInstanceOf(SingleFlight.Started.class, first);
        assertInstanceOf(SingleFlight.AlreadyRunning.class, second);
        assertTrue(scan.isRunning());
        assertEquals(JobStatus.State.RUNNING, only("modrinth-scan").state());
        assertEquals(1, ex.pending(), "the second start queued nothing");

        ex.runAll();

        assertEquals("done", started.result().get(1, TimeUnit.SECONDS));
        assertFalse(scan.isRunning());
        assertInstanceOf(SingleFlight.Started.class, scan.start(() -> "third"));
        assertSame(scan, jobs.singleFlight("modrinth-scan", Owner.WORLD), "same name gives the same guard");
    }

    @Test
    void throwReleasesSingleFlight() {
        SingleFlight<String> compose = jobs.singleFlight("support-compose", Owner.WORLD);

        SingleFlight.Started<?> started = assertInstanceOf(SingleFlight.Started.class,
                compose.start(() -> {
                    throw new IOException("disk full");
                }));
        ex.runAll();

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> started.result().get(1, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, thrown.getCause());
        assertFalse(compose.isRunning(), "a run that threw releases the flight");
        assertInstanceOf(SingleFlight.Started.class, compose.start(() -> "next"));
        assertEquals(1, only("support-compose").failures());
    }

    @Test
    void refusedSubmitReleasesSingleFlight() {
        SingleFlight<String> compose = jobs.singleFlight("support-compose", Owner.WORLD);
        ex.rejectSubmits(true);

        assertThrows(RejectedExecutionException.class, () -> compose.start(() -> "x"));

        assertFalse(compose.isRunning(), "a refused submit releases the flight");
        ex.rejectSubmits(false);
        assertInstanceOf(SingleFlight.Started.class, compose.start(() -> "x"));
    }

    @Test
    void stopWorldStopsWorldOnly() {
        AtomicInteger world = new AtomicInteger();
        AtomicInteger server = new AtomicInteger();
        AtomicInteger cleared = new AtomicInteger();
        JobHandle w = jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, world::incrementAndGet);
        JobHandle s = jobs.periodic("auth-sweep", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, server::incrementAndGet);
        jobs.onWorldStop("schedule-override", cleared::incrementAndGet);

        StopReport report = jobs.stopWorld(BUDGET);
        ex.runAll();

        assertEquals(List.of("ops-poll"), report.stopped());
        assertTrue(report.clean());
        assertEquals(0, world.get());
        assertEquals(1, server.get());
        assertFalse(w.isActive());
        assertTrue(s.isActive());
        assertEquals(1, cleared.get(), "world caches are cleared on world stop");
        assertEquals(List.of("auth-sweep"), names());
        assertThrows(JobsStopped.class,
                () -> jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, world::incrementAndGet));
        jobs.once("server-later", Owner.SERVER, () -> { });

        jobs.start();
        jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, world::incrementAndGet);
        ex.runAll();
        assertEquals(1, world.get(), "the next world's job runs after start");
    }

    @Test
    void stopAllOrder() {
        jobs.periodic("w1", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        jobs.once("w2", Owner.WORLD, Duration.ofSeconds(5), () -> { });
        jobs.periodic("s1", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        ThreadFactory pool = jobs.poolThreadFactory("http");
        pool.newThread(() -> { });
        jobs.periodic("s2", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        jobs.onWorldStop("census", () -> ex.record("clear-world-caches"));

        StopReport report = jobs.stopAll(BUDGET);

        List<String> order = ex.events().stream()
                .filter(e -> e.startsWith("cancel:") || e.equals("clear-world-caches"))
                .toList();
        assertEquals(List.of(
                "cancel:watchtower-w2", "cancel:watchtower-w1",
                "clear-world-caches",
                "cancel:watchtower-s2", "cancel:watchtower-s1",
                "cancel:watchtower-http"), order);
        assertEquals(List.of("w2", "w1", "s2", "s1", "http"), report.stopped());
        assertTrue(report.clean());
        assertEquals(List.of(), names());
    }

    @Test
    void stubbornJobReportedNotAwaited() {
        jobs.once("spark-capture", Owner.WORLD, () -> { });
        jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        jobs.periodic("auth-sweep", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        ex.holdRunning("watchtower-spark-capture");
        ex.holdRunning("watchtower-auth-sweep");
        Instant before = ex.clock().instant();

        StopReport report = jobs.stopAll(BUDGET);

        assertEquals(BUDGET, Duration.between(before, ex.clock().instant()),
                "two stubborn jobs share one 10 s budget");
        assertEquals(List.of("spark-capture", "auth-sweep"), report.stillRunning());
        assertEquals(List.of("ops-poll"), report.stopped());
        assertFalse(report.clean());
    }

    @Test
    void refusedAfterStop() {
        SingleFlight<String> scan = jobs.singleFlight("modrinth-scan", Owner.WORLD);
        ThreadFactory writer = jobs.threadFactory("live-host", Owner.WORLD);
        jobs.stopAll(BUDGET);
        int eventsAtStop = ex.events().size();

        assertThrows(JobsStopped.class, () -> jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { }));
        assertThrows(JobsStopped.class, () -> jobs.periodic("auth-sweep", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, () -> { }));
        assertThrows(JobsStopped.class, () -> jobs.once("boot-profile", Owner.WORLD, () -> { }));
        assertThrows(JobsStopped.class, () -> scan.start(() -> "x"));
        assertThrows(JobsStopped.class, () -> writer.newThread(() -> { }));

        assertEquals(eventsAtStop, ex.events().size(), "nothing reached the executor after stop");
        assertEquals(0, ex.pending());
        assertFalse(scan.isRunning());

        jobs.start();
        jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        assertInstanceOf(SingleFlight.Started.class, scan.start(() -> "x"), "a held guard works again after start");
    }

    @Test
    void statusCountsFailures() {
        AtomicInteger calls = new AtomicInteger();
        Instant t0 = ex.clock().instant();
        jobs.periodic("backup-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("no backup folder");
            }
        });
        jobs.once("boot-profile", Owner.WORLD, () -> {
            throw new IllegalArgumentException("bad profile");
        });

        ex.runAll();
        ex.advance(Duration.ofMinutes(1));
        ex.runAll();

        JobStatus poll = only("backup-poll");
        assertEquals(2, poll.runs());
        assertEquals(1, poll.failures());
        assertTrue(poll.failedSinceStart());
        assertEquals("IllegalStateException: no backup folder", poll.lastError());
        assertEquals(t0, poll.lastErrorAt());
        assertEquals(t0.plus(Duration.ofMinutes(1)), poll.lastOkAt());
        JobStatus boot = only("boot-profile");
        assertEquals(1, boot.runs());
        assertEquals(1, boot.failures());
        assertNull(boot.lastOkAt());
        assertEquals(JobStatus.Kind.ONCE, boot.kind());
    }

    @Test
    void failureCountsStartAgainAtNextServerStart() {
        SingleFlight<String> scan = jobs.singleFlight("modrinth-scan", Owner.WORLD);
        scan.start(() -> {
            throw new IOException("offline");
        });
        ex.runAll();
        assertEquals(1, only("modrinth-scan").failures());

        jobs.stopWorld(BUDGET);
        jobs.start();
        assertEquals(1, only("modrinth-scan").failures(), "a world stop is not a server start");

        jobs.stopAll(BUDGET);
        assertEquals(JobStatus.State.STOPPED, only("modrinth-scan").state());
        jobs.start();
        JobStatus fresh = only("modrinth-scan");
        assertEquals(0, fresh.failures(), "failed recently means since this server start");
        assertEquals(0, fresh.runs());
        assertNull(fresh.lastError());
        assertEquals(JobStatus.State.WAITING, fresh.state());
    }

    @Test
    void failureLogsOnceWithName() {
        AtomicBoolean fail = new AtomicBoolean(true);
        jobs.periodic("backup-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> {
            if (fail.get()) {
                throw new IllegalStateException("no backup folder");
            }
        });

        ex.runAll();
        ex.runAll();
        ex.runAll();
        assertEquals(1, log.warnings().size(), "a job failing again and again warns once");
        assertEquals(RulebookText.say("text.common.job_failed",
                        RulebookText.values("job", "backup-poll", "error", "IllegalStateException: no backup folder")),
                log.warnings().get(0));
        assertTrue(log.warnings().get(0).contains("backup-poll"));

        fail.set(false);
        ex.runAll();
        fail.set(true);
        ex.runAll();
        assertEquals(2, log.warnings().size(), "a failure after a good run warns again");
    }

    @Test
    void periodicSameNameReplaces() {
        AtomicInteger oldRuns = new AtomicInteger();
        AtomicInteger newRuns = new AtomicInteger();
        JobHandle old = jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, oldRuns::incrementAndGet);
        JobHandle replaced = jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(5), Duration.ZERO, newRuns::incrementAndGet);

        ex.runAll();

        assertFalse(old.isActive());
        assertTrue(replaced.isActive());
        assertEquals(0, oldRuns.get());
        assertEquals(1, newRuns.get());
        assertEquals(List.of("ops-poll"), names());
    }

    @Test
    void cancelStopsOneJob() {
        AtomicInteger runs = new AtomicInteger();
        JobHandle h = jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, runs::incrementAndGet);
        h.cancel();
        ex.runAll();
        assertEquals(0, runs.get());
        assertFalse(h.isActive());
        assertEquals(List.of(), names());
    }

    @Test
    void serverGoneReleasesLock() {
        AtomicInteger released = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        jobs.singleFlight("modrinth-scan", Owner.WORLD);

        assertFalse(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet),
                "no server bound");
        assertEquals(1, released.get());

        jobs.bindServerExecutor(task -> {
            throw new RejectedExecutionException("server gone");
        });
        assertFalse(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet));
        assertEquals(2, released.get(), "execute throwing releases the caller's lock");
        assertEquals(0, ran.get());
        assertEquals(1, only("modrinth-scan").failures(), "the throw counts on the existing line");

        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        jobs.stopAll(BUDGET);
        assertFalse(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet),
                "a handoff after stop is refused");
        assertEquals(3, released.get(), "and releases the lock once");
        assertEquals(List.of(), serverQueue, "nothing was queued on the server");
    }

    @Test
    void handoffFailureWithNoLineWarnsOncePerName() {
        jobs.bindServerExecutor(task -> {
            throw new RejectedExecutionException("server gone");
        });
        jobs.onServerThread("compose-step", () -> { }, () -> { });
        jobs.onServerThread("compose-step", () -> { }, () -> { });
        assertEquals(1, log.warnings().size(), "a handoff failing again and again warns once");
        assertTrue(log.warnings().get(0).contains("compose-step"));

        jobs.onServerThread("other-step", () -> { }, () -> { });
        assertEquals(2, log.warnings().size(), "another name warns on its own");

        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        ServerThread.bind(Thread.currentThread());
        try {
            jobs.onServerThread("compose-step", () -> { }, () -> { });
            serverQueue.get(0).run();
        } finally {
            ServerThread.unbind();
        }
        jobs.bindServerExecutor(task -> {
            throw new RejectedExecutionException("server gone");
        });
        jobs.onServerThread("compose-step", () -> { }, () -> { });
        assertEquals(3, log.warnings().size(), "a failure after a good run warns again");
        assertEquals(List.of(), names());
    }

    @Test
    void refusedExecutorIsShutDown() {
        jobs.stopAll(BUDGET);
        ThreadPoolExecutor late = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        ThreadPoolExecutor latePool = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>());

        assertThrows(JobsStopped.class, () -> jobs.executor("live-host", Owner.WORLD, late));
        assertThrows(JobsStopped.class, () -> jobs.poolExecutor("http", latePool));

        assertTrue(late.isShutdown(), "a refused executor is not left running");
        assertTrue(latePool.isShutdown());
    }

    @Test
    void handoffRunsOnceOnTheServerThread() {
        AtomicInteger released = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        ServerThread.bind(Thread.currentThread());
        try {
            assertTrue(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet));
            serverQueue.get(0).run();
            serverQueue.get(0).run();
        } finally {
            ServerThread.unbind();
        }
        assertEquals(1, ran.get(), "a handoff runs once, even if the task is run twice");
        assertEquals(0, released.get());
    }

    @Test
    void handoffRunInlineOffTheServerThreadIsRefused() {
        AtomicInteger released = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        jobs.bindServerExecutor(Runnable::run);

        assertFalse(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet),
                "a stopped MinecraftServer runs execute() inline on the caller's thread");

        assertEquals(0, ran.get(), "world work never runs off the server thread");
        assertEquals(1, released.get());
    }

    @Test
    void handoffQueuedThenDroppedAtStopReleasesOnce() {
        AtomicInteger released = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        ServerThread.bind(Thread.currentThread());
        try {
            assertTrue(jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet));

            jobs.stopAll(BUDGET);
            assertEquals(1, released.get(), "a stop refuses the handoff the server never drained");

            serverQueue.get(0).run();
        } finally {
            ServerThread.unbind();
        }
        assertEquals(0, ran.get(), "a task that runs after the stop does nothing");
        assertEquals(1, released.get(), "and does not release a second time");
    }

    @Test
    void handoffWhenTheServerStopsBetweenCheckAndExecuteDoesNotRunInline() {
        AtomicInteger released = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        ServerThread.bind(Thread.currentThread());
        try {
            jobs.bindServerExecutor(task -> {
                jobs.stopAll(BUDGET);
                task.run();
            });

            jobs.onServerThread("modrinth-scan", ran::incrementAndGet, released::incrementAndGet);
        } finally {
            ServerThread.unbind();
        }
        assertEquals(0, ran.get(), "after stop, the work does not run inline");
        assertEquals(1, released.get(), "released exactly once");
    }

    @Test
    void handoffThatThrowsOwnsItsRelease() {
        AtomicInteger released = new AtomicInteger();
        jobs.singleFlight("modrinth-scan", Owner.WORLD);
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        ServerThread.bind(Thread.currentThread());
        try {
            assertTrue(jobs.onServerThread("modrinth-scan", () -> {
                throw new IllegalStateException("boom");
            }, released::incrementAndGet));
            serverQueue.get(0).run();
        } finally {
            ServerThread.unbind();
        }
        assertEquals(0, released.get(), "work that ran and threw owns its own release");
        JobStatus line = only("modrinth-scan");
        assertEquals(1, line.failures());
        assertEquals("IllegalStateException: boom", line.lastError());
    }

    @Test
    void handoffDoesNotClaimTheJobName() {
        List<Runnable> serverQueue = new ArrayList<>();
        assertFalse(jobs.onServerThread("modrinth-scan", () -> { }, () -> { }));
        assertEquals(List.of(), names(), "a refused handoff leaves no status line");

        jobs.bindServerExecutor(serverQueue::add);
        assertTrue(jobs.onServerThread("modrinth-scan", () -> { }, () -> { }));
        assertTrue(jobs.onServerThread("ops-poll", () -> { }, () -> { }));
        assertTrue(jobs.onServerThread("live-host", () -> { }, () -> { }));
        assertEquals(List.of(), names(), "a handoff makes no line of its own");

        jobs.singleFlight("modrinth-scan", Owner.WORLD);
        jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { });
        jobs.threadFactory("live-host", Owner.WORLD);

        assertTrue(jobs.onServerThread("modrinth-scan", () -> { }, () -> { }), "and the other order works too");
        assertTrue(jobs.onServerThread("ops-poll", () -> { }, () -> { }));
        assertEquals(List.of("modrinth-scan", "ops-poll"), names());
    }

    @Test
    void stopShutsDownARegisteredPoolInsideTheBudget() throws Exception {
        Jobs real = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), log.logger());
        ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                real.poolThreadFactory("http"));
        pool.prestartAllCoreThreads();
        assertSame(pool, real.poolExecutor("http", pool));
        ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                real.threadFactory("live-host", Owner.WORLD));
        writer.prestartAllCoreThreads();
        real.executor("live-host", Owner.WORLD, writer);

        StopReport report = real.stopAll(Duration.ofSeconds(2));

        assertTrue(report.clean(), () -> "idle pools end inside the budget; still running: " + report.stillRunning());
        assertEquals(List.of("live-host", "http"), report.stopped());
        assertTrue(pool.isTerminated());
        assertTrue(writer.isTerminated());
        assertThrows(JobsStopped.class, () -> real.executor("late", Owner.SERVER, writer));
    }

    @Test
    void diskWriterIsNotAJob() {
        assertThrows(IllegalArgumentException.class, () -> jobs.threadFactory("disk-writer", Owner.WORLD),
                "D-52: the disk writer's flush runs after the jobs budget, outside Jobs");
        assertThrows(IllegalArgumentException.class, () -> jobs.once("disk-writer", Owner.WORLD, () -> { }));
        assertThrows(IllegalArgumentException.class,
                () -> jobs.executor("disk-writer", Owner.WORLD, new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>())));
        assertEquals(List.of(), names());
    }

    @Test
    void errorOnSubmitReleasesSingleFlight() {
        SingleFlight<String> compose = jobs.singleFlight("support-compose", Owner.WORLD);
        ex.throwOnSubmit(new OutOfMemoryError("unable to create native thread"));

        assertThrows(OutOfMemoryError.class, () -> compose.start(() -> "x"));

        assertFalse(compose.isRunning(), "an Error from thread start releases the flight");
        ex.throwOnSubmit(null);
        assertInstanceOf(SingleFlight.Started.class, compose.start(() -> "x"));
    }

    @Test
    void threadFactoryThreadsStopWithOwner() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread t = jobs.threadFactory("live-host", Owner.WORLD).newThread(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        });
        assertEquals("watchtower-live-host", t.getName());
        assertTrue(t.isDaemon());
        t.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertEquals(JobStatus.Kind.THREAD, only("live-host").kind());

        StopReport report = jobs.stopWorld(BUDGET);

        assertEquals(List.of("live-host"), report.stopped());
        assertTrue(interrupted.get());
        assertFalse(t.isAlive());
    }

    @Test
    void faultSwitchFailsTheNamedJobOnlyInATestBuild() {
        AtomicInteger poll = new AtomicInteger();
        AtomicInteger sweep = new AtomicInteger();
        jobs.periodic("ops-poll", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, poll::incrementAndGet);
        jobs.periodic("auth-sweep", Owner.SERVER, Duration.ofMinutes(1), Duration.ZERO, sweep::incrementAndGet);

        System.setProperty("watchtower.fault.job", "ops-poll");
        ex.runAll();
        assertEquals(0, only("ops-poll").failures(), "the fault flag alone does nothing");
        assertEquals(1, poll.get());

        System.setProperty("watchtower.testBuild", "true");
        ex.runAll();
        JobStatus faulted = only("ops-poll");
        assertEquals(1, faulted.failures());
        assertTrue(faulted.lastError().contains("watchtower.fault.job"));
        assertEquals(1, poll.get(), "a faulted run does not run the work");
        assertEquals(0, only("auth-sweep").failures());
        assertEquals(2, sweep.get());
    }

    @Test
    void testBuildWarnsWhenJobsStart() {
        assertEquals(List.of(), log.warnings(), "no warning in a normal build");

        System.setProperty("watchtower.testBuild", "true");
        RecordingLog testLog = new RecordingLog();
        new Jobs(ex.clock(), ex, testLog.logger());

        assertEquals(List.of(RulebookText.say("text.common.test_build_on", RulebookText.values())), testLog.warnings());
    }

    @Test
    void badNamesRefused() {
        assertThrows(IllegalArgumentException.class, () -> jobs.once("", Owner.WORLD, () -> { }));
        assertThrows(IllegalArgumentException.class, () -> jobs.once("Ops Poll", Owner.WORLD, () -> { }));
        jobs.singleFlight("modrinth-scan", Owner.WORLD);
        assertThrows(IllegalArgumentException.class, () -> jobs.singleFlight("modrinth-scan", Owner.SERVER),
                "one name, one owner");
        assertThrows(IllegalArgumentException.class,
                () -> jobs.periodic("modrinth-scan", Owner.WORLD, Duration.ofMinutes(1), Duration.ZERO, () -> { }),
                "one name, one kind");
    }

    @Test
    void realExecutorsRunAndStop() throws Exception {
        Jobs real = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), log.logger());
        CountDownLatch ran = new CountDownLatch(2);
        real.once("boot-profile", Owner.WORLD, ran::countDown);
        real.periodic("ops-poll", Owner.WORLD, Duration.ofHours(1), Duration.ZERO, ran::countDown);
        assertTrue(ran.await(5, TimeUnit.SECONDS));

        StopReport report = real.stopAll(BUDGET);

        assertTrue(report.clean(), () -> "still running: " + report.stillRunning());
        assertTrue(report.stopped().contains("ops-poll"));
    }

    @Test
    void realExecutorsNameAJobThatIgnoresInterrupt() throws Exception {
        Jobs real = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), log.logger());
        AtomicBoolean release = new AtomicBoolean();
        CountDownLatch inside = new CountDownLatch(1);
        real.once("stubborn", Owner.WORLD, () -> {
            inside.countDown();
            while (!release.get()) {
                Thread.onSpinWait();
            }
        });
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        try {
            StopReport report = real.stopAll(Duration.ofMillis(200));
            assertEquals(List.of("stubborn"), report.stillRunning());
        } finally {
            release.set(true);
        }
    }

    // T4c carry M2: a run that ends because the stop interrupted it is a stop, not a failure.
    @Test
    void stopInterruptIsNotAFailure() throws Exception {
        Jobs real = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), log.logger());
        SingleFlight<Void> scan = real.singleFlight("mods-deep", Owner.WORLD);
        CountDownLatch inside = new CountDownLatch(2);
        CountDownLatch never = new CountDownLatch(1);
        scan.start(() -> {
            inside.countDown();
            never.await();
            return null;
        });
        real.once("activity-gap", Owner.WORLD, () -> {
            inside.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                // How a file read cut by the interrupt looks to the job.
                throw new java.io.UncheckedIOException(new java.nio.channels.ClosedByInterruptException());
            }
        });
        assertTrue(inside.await(5, TimeUnit.SECONDS));

        StopReport report = real.stopAll(BUDGET);

        assertTrue(report.clean(), () -> "still running: " + report.stillRunning());
        JobStatus line = real.status().stream().filter(s -> s.name().equals("mods-deep")).findFirst().orElseThrow();
        assertEquals(0, line.failures(), "an interrupt from the stop is not a failure");
        assertNull(line.lastError());
        assertEquals(List.of(), log.warnings(), "a normal stop writes no job-failed line");
    }

    @Test
    void interruptOutsideAStopIsStillAFailure() {
        SingleFlight<String> scan = jobs.singleFlight("modrinth-scan", Owner.WORLD);
        scan.start(() -> {
            throw new InterruptedException("cut by something else");
        });
        ex.runAll();
        assertEquals(1, only("modrinth-scan").failures());
    }

    // T4c carry M3: a run left over from the last cycle keeps its line, and its late finish counts nowhere.
    @Test
    void leftOverJobKeepsAStoppedLineUntilItEnds() {
        jobs.once("spark-capture", Owner.WORLD, () -> { });
        ex.holdRunning("watchtower-spark-capture");

        StopReport report = jobs.stopAll(BUDGET);

        assertEquals(List.of("spark-capture"), report.stillRunning());
        assertEquals(JobStatus.State.STOPPED, only("spark-capture").state());
        jobs.start();
        assertEquals(JobStatus.State.STOPPED, only("spark-capture").state(),
                "a run left from the last server start is not this start's job");
        ex.release("watchtower-spark-capture");
        ex.runAll();
        assertEquals(List.of(), names(), "the line goes once the left-over run ends");
    }

    @Test
    void lateFinishFromTheLastServerStartIsNotCounted() {
        SingleFlight<String> scan = jobs.singleFlight("modrinth-scan", Owner.WORLD);
        ex.holdRunning("watchtower-modrinth-scan");
        scan.start(() -> {
            throw new IOException("offline");
        });
        StopReport report = jobs.stopAll(BUDGET);
        assertEquals(List.of("modrinth-scan"), report.stillRunning());
        jobs.start();

        ex.release("watchtower-modrinth-scan");
        ex.runAll();

        JobStatus line = only("modrinth-scan");
        assertEquals(0, line.failures(), "failed recently means since this server start");
        assertEquals(0, line.runs());
        assertNull(line.lastError());
        assertFalse(scan.isRunning(), "the guard is free once the left-over run ends");
    }

    private JobStatus only(String name) {
        List<JobStatus> hits = jobs.status().stream().filter(s -> s.name().equals(name)).toList();
        assertEquals(1, hits.size(), () -> "status lines for " + name + ": " + jobs.status());
        return hits.get(0);
    }

    private List<String> names() {
        return jobs.status().stream().map(JobStatus::name).toList();
    }

    /** An SLF4J logger that keeps WARN messages and drops the rest. */
    static final class RecordingLog {
        private final List<String> warnings = Collections.synchronizedList(new ArrayList<>());

        Logger logger() {
            return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] {Logger.class},
                    (proxy, method, args) -> {
                        String m = method.getName();
                        if (m.equals("warn") && args != null && args.length > 0 && args[0] instanceof String s) {
                            warnings.add(s);
                        }
                        if (method.getReturnType() == boolean.class) {
                            return true;
                        }
                        if (m.equals("getName")) {
                            return "test";
                        }
                        return null;
                    });
        }

        List<String> warnings() {
            return List.copyOf(warnings);
        }
    }
}
