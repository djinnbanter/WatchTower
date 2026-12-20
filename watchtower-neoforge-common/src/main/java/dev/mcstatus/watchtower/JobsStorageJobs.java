package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageJobs;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.JobsStopped;
import dev.mcstatus.watchtower.runtime.Owner;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * Storage's background work as {@link Jobs} jobs (R51 D24). The handle holds one of these; core calls it through
 * {@link StorageJobs}. The registry is read each time, so a job started after a world restart lands on the new
 * one.
 *
 * <p>The repeating jobs are Jobs jobs. A one-off run is not: the stop backup runs after the Jobs stop
 * (D-52: storage close is outside the stop budget), which refuses new jobs. It runs on a daemon thread of
 * {@link JobExecutorFactory#real()}, the same way the disk writer does, so a clean stop still leaves its backup.
 */
final class JobsStorageJobs implements StorageJobs {

    private final Supplier<Jobs> jobs;
    private final org.slf4j.Logger log;

    JobsStorageJobs(Supplier<Jobs> jobs, org.slf4j.Logger log) {
        this.jobs = jobs;
        this.log = log;
    }

    /** The registry of the running server. */
    static JobsStorageJobs live() {
        return new JobsStorageJobs(() -> WatchtowerRuntimeState.jobsOf(dev.mcstatus.watchtower.runtime.ModRuntime.state()),
                org.slf4j.LoggerFactory.getLogger(JobsStorageJobs.class));
    }

    /** Tracks whether a run is in progress, so {@code awaitDone} can wait for it. */
    private static final class Tracker {
        private final Object lock = new Object();
        private int running;

        Runnable wrap(Runnable task) {
            return () -> {
                synchronized (lock) {
                    running++;
                }
                try {
                    task.run();
                } finally {
                    synchronized (lock) {
                        running--;
                        lock.notifyAll();
                    }
                }
            };
        }

        /** Counts a one-off run that has been handed over but has not started yet. */
        void expect() {
            synchronized (lock) {
                running++;
            }
        }

        /** The body of a one-off run: counted by {@link #expect}, so the wait covers the time before it starts. */
        Runnable wrapExpected(Runnable task) {
            return () -> {
                try {
                    task.run();
                } finally {
                    synchronized (lock) {
                        running--;
                        lock.notifyAll();
                    }
                }
            };
        }

        boolean await(long waitMs) {
            long deadline = System.nanoTime() + waitMs * 1_000_000L;
            synchronized (lock) {
                try {
                    while (running > 0) {
                        long left = (deadline - System.nanoTime()) / 1_000_000L;
                        if (left <= 0) {
                            return false;
                        }
                        lock.wait(left);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                return true;
            }
        }
    }

    private static final Handle IDLE = new Handle() {
        @Override
        public void cancel() {
        }

        @Override
        public boolean awaitDone(long waitMs) {
            return true;
        }
    };

    @Override
    public Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task) {
        Tracker tracker = new Tracker();
        try {
            JobHandle h = jobs.get().periodic(name, Owner.WORLD, Duration.ofMillis(periodMs),
                    Duration.ofMillis(initialDelayMs), tracker.wrap(task));
            return new Handle() {
                @Override
                public void cancel() {
                    h.cancel();
                }

                @Override
                public boolean awaitDone(long waitMs) {
                    return tracker.await(waitMs);
                }
            };
        } catch (JobsStopped refused) {
            // Jobs have stopped: there is nothing to schedule and nothing to cancel. Any other failure is a bug and surfaces.
            log.warn("WatchTower did not schedule the {} job: the background jobs have stopped.", name);
            return IDLE;
        }
    }

    @Override
    public Handle once(String threadName, Runnable task) {
        Tracker tracker = new Tracker();
        tracker.expect();
        JobExecutorFactory.OwnThread own = JobExecutorFactory.real().newThread(threadName, tracker.wrapExpected(task));
        own.thread().start();
        return new Handle() {
            @Override
            public void cancel() {
                own.cancel();
            }

            @Override
            public boolean awaitDone(long waitMs) {
                return tracker.await(waitMs);
            }
        };
    }
}
