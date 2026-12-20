package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.StopReport;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 T5 (spec 3.3): what the tick may and may not do, on the common side. */
class TickSafetyTest {

    @TempDir
    Path serverDir;

    private final java.util.Set<Long> childrenBefore = new java.util.HashSet<>();

    @org.junit.jupiter.api.BeforeEach
    void rememberChildren() {
        ProcessHandle.current().children().forEach(h -> childrenBefore.add(h.pid()));
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        ServerThread.unbind();
        PlayerRosterService.clearForTest();
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("TickSafetyTest"));
        LiveMetricsService.get().registerWorldStop(jobs);
        jobs.stopWorld(Duration.ZERO);
        assertTrue(waitForTickJobs(Duration.ofSeconds(15)).clean(),
                "a tick job still runs after 15 s: see waitForTickJobs");
        // A tick also hands writes to the disk writer (live history, rollups when a minute closes). Drain it, or a
        // queued write can create watchtower/.watchtower-state.json after JUnit starts deleting the folder (seen
        // twice in the 12 Dec gate on Windows, only in full runs).
        assertTrue(WatchtowerDiskWriter.flush(Duration.ofSeconds(10)), "the disk writer did not drain in 10 s");
        // A du or df forked by a job must be gone before JUnit deletes the folder; name it if one is not.
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        List<Long> leaked;
        do {
            leaked = ProcessHandle.current().children()
                    .filter(h -> !childrenBefore.contains(h.pid()) && h.isAlive()).map(ProcessHandle::pid).toList();
            if (!leaked.isEmpty()) {
                Thread.sleep(50);
            }
        } while (!leaked.isEmpty() && System.nanoTime() < deadline);
        assertTrue(leaked.isEmpty(), "a child process outlived the world stop: " + leaked);
    }

    /**
     * A tick starts live-storage and live-system jobs on the shared Jobs (they scan this test's server folder on a
     * real thread). JUnit deletes the folder right after tearDown, and on Windows a scan still holding the folder
     * makes that delete fail with an IOException. Under load the scan is slower than the test, which is why this
     * showed up only in full runs. So stop the shared world jobs and wait for them (15 s is far above a scan of an
     * empty folder; a job that outlasts it is a real leak and fails the test), then let jobs start again for the
     * next test.
     */
    private static StopReport waitForTickJobs(Duration wait) {
        // The tick starts its jobs on CurrentJobs.get(), which is this same lookup.
        Jobs shared = WatchtowerRuntimeState.jobsOf(ModRuntime.state());
        StopReport report = shared.stopWorld(wait);
        shared.start();
        return report;
    }

    private static WatchtowerSample.Sample sampleWith(String modId) {
        return new WatchtowerSample.Sample(50.0, 20.0, 0, 0, 0, 1, List.of(), null, null, List.of(),
                List.of(new WatchtowerSample.ModSample(modId, "1.0", modId)));
    }

    @Test
    void offThreadReadsLastSample() {
        AtomicInteger full = new AtomicInteger();
        FakeServerContext server = new FakeServerContext(serverDir) {
            @Override
            public WatchtowerSample.Sample collectSample() {
                full.incrementAndGet();
                return sampleWith("from-the-server");
            }
        };
        WatchtowerSample.Sample last = sampleWith("the-last-one");
        LiveMetricsService.get().recordSample(last);

        assertSame(last, OpsScanService.sampleForThisThread(server));
        assertEquals(0, full.get(), "off the server thread the server is not sampled");

        ServerThread.bind(Thread.currentThread());
        OpsScanService.sampleForThisThread(server);
        assertEquals(1, full.get(), "on the server thread it is");
    }

    @Test
    void tickCatchesLinkageError() throws Exception {
        FakeServerContext server = new FakeServerContext(serverDir) {
            @Override
            public WatchtowerSample.Sample collectSample() {
                throw new NoClassDefFoundError("spark/Missing");
            }
        };
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        int ticks = Math.max(20, ModRuntime.config().sampleIntervalSeconds() * 20);

        // This test is about absorbing the error, so the live scans the tick starts must not fork du or df.
        try (AutoCloseable ignored = JobsTestKit.bound(JobsTestKit.jobs(new TestJobExecutors()))) {
            for (int i = 0; i < ticks; i++) {
                scheduler.onServerTick(server, state, () -> { });
            }
        }

        assertEquals(1, scheduler.tickFailures(), "the error was absorbed and counted, not thrown into the game");
        scheduler.onServerTick(server, state, () -> { });
    }

    @Test
    void rosterReadOnTick() throws Exception {
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        AtomicInteger reads = new AtomicInteger();
        FakeServerContext server = new FakeServerContext(serverDir) {
            @Override
            public List<OnlinePlayerView> onlinePlayers() {
                reads.incrementAndGet();
                return List.of(new OnlinePlayerView("Alice", "00000000-0000-0000-0000-000000000001", 12, "overworld"));
            }
        };

        ServerThread.bind(Thread.currentThread());
        PlayerRosterService.recordOnline(server);
        assertEquals(1, reads.get(), "the tick reads the live player list");
        ServerThread.unbind();

        JsonObject roster = PlayerRosterService.get().getRoster(server);

        assertEquals(1, reads.get(), "off the tick the roster uses the list the tick kept");
        assertTrue(roster.toString().contains("Alice"), "and still shows who was online");
    }

    @Test
    void aSecondSupportComposeIsRefusedAndTheFirstKeepsItsLock() {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginReport(), "the first report takes the lock");
        List<String> said = new ArrayList<>();

        SupportComposeRunner.runAsync(null, state, said::add, false).join();

        assertEquals(List.of("A report is already running. Try again when it finishes."), said);
        assertTrue(state.isReportRunning(), "the refused call leaves the first report's lock held");
        assertTrue(!state.tryBeginReport(), "and nobody else can take it");
    }

    /** A world job holds a file open in the server folder; the wait must end it before the folder is deleted. */
    @Test
    void theWaitEndsAJobThatHoldsAFileInTheServerFolder() throws Exception {
        Path held = serverDir.resolve("held.bin");
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean closed = new AtomicBoolean();
        WatchtowerRuntimeState.jobsOf(ModRuntime.state()).once("hold-test", Owner.WORLD, () -> {
            try (FileChannel ch = FileChannel.open(held, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                started.countDown();
                new CountDownLatch(1).await();
            } catch (Exception e) {
                // the stop interrupts the wait; leaving the try closes the channel
            } finally {
                closed.set(true);
            }
        });
        assertTrue(started.await(10, TimeUnit.SECONDS), "the job opened its file");

        StopReport report = waitForTickJobs(Duration.ofSeconds(15));

        assertTrue(report.clean(), "the job stopped inside the wait: " + report.stillRunning());
        assertTrue(closed.get(), "the wait returned only after the job closed its file");
        Files.delete(held);
    }

    /** A job that ignores the stop is named, and the wait reports it instead of passing. */
    @Test
    void aJobThatIgnoresTheStopIsNamedNotHidden() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WatchtowerRuntimeState.jobsOf(ModRuntime.state()).once("stubborn-test", Owner.WORLD, () -> {
            started.countDown();
            boolean done = false;
            while (!done) {
                try {
                    release.await();
                    done = true;
                } catch (InterruptedException ignored) {
                    // keeps waiting on purpose
                }
            }
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        try {
            StopReport report = waitForTickJobs(Duration.ofMillis(200));

            assertTrue(!report.clean(), "a job that outlasts the wait is reported");
            assertTrue(report.stillRunning().toString().contains("stubborn-test"), "and named: " + report.stillRunning());
        } finally {
            release.countDown();
        }
    }
}
