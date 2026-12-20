package dev.mcstatus.watchtower.neoforge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * R46 T4 (review M2): a save that asks for a refresh while one is queued or running is never lost. The queue below
 * runs nothing until the test calls {@code runAll()}, so the order of events is fixed.
 */
class CommandStatusCacheRefreshTest {

    /** One-shot work waits until {@link #runAll}; records whether a follow-up was pending when work was handed over. */
    private static final class QueueExecutors implements JobExecutorFactory {
        final List<Runnable> queue = new ArrayList<>();
        final List<Boolean> followUpAtSubmit = new ArrayList<>();

        @Override
        public Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate,
                                Runnable work) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Running submit(String threadName, Duration delay, Runnable work) {
            followUpAtSubmit.add(CommandStatusCache.followUpPending());
            boolean[] done = {false};
            queue.add(() -> {
                work.run();
                done[0] = true;
            });
            return new Running() {
                @Override
                public void cancel() {
                    done[0] = true;
                }

                @Override
                public boolean awaitDone(Duration wait) {
                    return done[0];
                }

                @Override
                public boolean isDone() {
                    return done[0];
                }
            };
        }

        @Override
        public OwnThread newThread(String threadName, Runnable body) {
            throw new UnsupportedOperationException();
        }

        void runAll() {
            List<Runnable> now = new ArrayList<>(queue);
            queue.clear();
            now.forEach(Runnable::run);
        }
    }

    private final QueueExecutors executors = new QueueExecutors();
    private final Jobs jobs = WatchtowerBootstrap.JobsLifecycle.bind(new WatchtowerRuntimeState(),
            new WatchtowerScheduler(), Runnable::run, Clock.systemUTC(), executors);

    @AfterEach
    void tearDown() {
        CommandStatusCache.reset();
        WatchtowerRuntimeState.bindServerJobs(null);
    }

    @Test
    void followUpIsSetBeforeTheJobIsHandedOver() {
        CommandStatusCache.requestRefresh(jobs, () -> { });

        assertEquals(List.of(true), executors.followUpAtSubmit,
                "the flag is up before start, so a request that meets AlreadyRunning has already left its mark");
    }

    @Test
    void requestsWhileTheJobIsQueuedShareOneRun() {
        AtomicInteger ran = new AtomicInteger();
        CommandStatusCache.requestRefresh(jobs, ran::incrementAndGet);
        CommandStatusCache.requestRefresh(jobs, ran::incrementAndGet);
        CommandStatusCache.requestRefresh(jobs, ran::incrementAndGet);

        assertEquals(1, executors.queue.size(), "one job, however many saves");
        executors.runAll();

        assertEquals(1, ran.get(), "the one run starts after all three saves, so it already reads their data");
        assertFalse(CommandStatusCache.followUpPending());
    }

    @Test
    void aSaveDuringARunMakesTheJobGoRoundOnce() {
        AtomicInteger ran = new AtomicInteger();
        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            if (ran.incrementAndGet() == 1) {
                CommandStatusCache.requestRefresh(jobs, refresh[0]);
            }
        };
        CommandStatusCache.requestRefresh(jobs, refresh[0]);

        executors.runAll();

        assertEquals(2, ran.get(), "the save that landed mid-run is read by a second round, not dropped");
        assertEquals(1, executors.followUpAtSubmit.size(), "no second job was started for it");
        assertTrue(executors.queue.isEmpty());
        assertFalse(CommandStatusCache.followUpPending());
    }

    @Test
    void aSaveAfterTheLastCheckStartsOneMoreRun() {
        AtomicInteger ran = new AtomicInteger();
        boolean[] once = {false};
        CommandStatusCache.AFTER_ROUNDS = () -> {
            if (!once[0]) {
                once[0] = true;
                // The flight is still held here, so this request meets AlreadyRunning.
                CommandStatusCache.requestRefresh(jobs, ran::incrementAndGet);
            }
        };
        CommandStatusCache.requestRefresh(jobs, ran::incrementAndGet);

        executors.runAll();
        assertEquals(1, ran.get());
        assertEquals(1, executors.queue.size(), "the late save started a new run once the first ended");
        executors.runAll();

        assertEquals(2, ran.get(), "the late save is read, not left for the next save");
        assertTrue(executors.queue.isEmpty());
        assertFalse(CommandStatusCache.followUpPending());
    }
}
