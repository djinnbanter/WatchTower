package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** R51 m8: the migration drain job, when Jobs cancels it before it starts and when close gives up on it. */
class RulebookRuntimeDrainTest {

    @AfterEach
    void tearDown() {
        WatchtowerRuntimeState.bindServerJobs(null);
        RulebookRuntime.clearForTest();
    }

    private static Jobs jobsOn(JobExecutorFactory executors) {
        return new Jobs(java.time.Clock.systemUTC(), executors, org.slf4j.LoggerFactory.getLogger("drain-test"));
    }

    @Test
    void aDrainCancelledBeforeItStartsDoesNotMakeCloseWait() {
        TestJobExecutors executors = new TestJobExecutors();
        Jobs jobs = jobsOn(executors);
        WatchtowerRuntimeState.bindServerJobs(jobs);
        RulebookRuntime.queueForTest(() -> { });
        jobs.stopAll(Duration.ofSeconds(1));

        long start = System.nanoTime();
        RulebookRuntime.stopMigrations(5_000);
        long tookMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(tookMs < 1_000, "close waited " + tookMs + " ms for a drain that was cancelled before it ran");
    }

    @Test
    void aSecondDrainNeverRunsAlongsideTheOldOne() throws Exception {
        Jobs jobs = jobsOn(JobExecutorFactory.real());
        WatchtowerRuntimeState.bindServerJobs(jobs);
        CountDownLatch firstRunning = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean firstDone = new AtomicBoolean();
        AtomicBoolean secondStartedEarly = new AtomicBoolean();
        List<String> order = new ArrayList<>();

        RulebookRuntime.queueForTest(() -> {
            firstRunning.countDown();
            boolean interrupted = false;
            while (release.getCount() > 0) {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    interrupted = true; // a task that ignores the cancel
                }
            }
            synchronized (order) {
                order.add("first");
            }
            firstDone.set(true);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(firstRunning.await(5, TimeUnit.SECONDS));
        RulebookRuntime.stopMigrations(200); // times out: the first migration is still running

        RulebookRuntime.resetClosingForTest();
        CountDownLatch secondRan = new CountDownLatch(1);
        RulebookRuntime.queueForTest(() -> {
            if (!firstDone.get()) {
                secondStartedEarly.set(true);
            }
            synchronized (order) {
                order.add("second");
            }
            secondRan.countDown();
        });
        Thread.sleep(300);
        assertFalse(secondRan.getCount() == 0 && secondStartedEarly.get(), "the second drain ran alongside the first");
        release.countDown();
        assertTrue(secondRan.await(5, TimeUnit.SECONDS), "the second migration still runs, after the first");
        assertFalse(secondStartedEarly.get(), "the second migration started while the first was running");
        assertEquals(List.of("first", "second"), order);
    }
}
