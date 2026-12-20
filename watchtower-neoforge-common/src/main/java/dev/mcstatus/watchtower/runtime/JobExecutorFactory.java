package dev.mcstatus.watchtower.runtime;

import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Where {@link Jobs} gets its threads. {@link #real()} is the shipping adapter (platform threads for periodic
 * jobs and owned threads, virtual threads for one-shot and single-flight runs). Tests use
 * {@code TestJobExecutors}, which queues work until the test calls {@code runAll()}.
 *
 * <p>This is the only place in main code outside {@code Jobs} that creates threads.
 */
public interface JobExecutorFactory {

    /**
     * Starts {@code work} after {@code firstDelay}, then again every {@code every}: measured from the end of a
     * run when {@code fixedRate} is false, from the start of one when it is true.
     */
    Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate, Runnable work);

    /** Starts {@code work} once, after {@code delay} (zero means now). */
    Running submit(String threadName, Duration delay, Runnable work);

    /** Makes (does not start) a daemon thread for a caller that runs its own loop or queue. */
    OwnThread newThread(String threadName, Runnable body);

    /** A started piece of work. */
    interface Running {
        /** Stops later runs and interrupts a run in progress. Does not wait. */
        void cancel();

        /** Waits up to {@code wait} for the work to end; true when it has (or never started). */
        boolean awaitDone(Duration wait) throws InterruptedException;

        /**
         * True when the work has ended, or was cancelled before it began. A made thread that was never started is
         * not done (its caller may still start it); {@link #awaitDone} does not wait for one.
         */
        boolean isDone();
    }

    /** A thread made by {@link #newThread}; {@link #cancel()} interrupts it. */
    interface OwnThread extends Running {
        Thread thread();
    }

    /** The shipping adapter. */
    static JobExecutorFactory real() {
        return RealJobExecutors.INSTANCE;
    }
}

/** Platform threads for periodic and owned threads, virtual threads for one-shot runs. All are daemons. */
final class RealJobExecutors implements JobExecutorFactory {

    static final RealJobExecutors INSTANCE = new RealJobExecutors();

    private RealJobExecutors() {
    }

    @Override
    public Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate, Runnable work) {
        ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true);
            return t;
        });
        ex.setRemoveOnCancelPolicy(true);
        long first = Math.max(0L, firstDelay.toMillis());
        long period = Math.max(1L, every.toMillis());
        if (fixedRate) {
            ex.scheduleAtFixedRate(work, first, period, TimeUnit.MILLISECONDS);
        } else {
            ex.scheduleWithFixedDelay(work, first, period, TimeUnit.MILLISECONDS);
        }
        return new Running() {
            @Override
            public void cancel() {
                ex.shutdownNow();
            }

            @Override
            public boolean awaitDone(Duration wait) throws InterruptedException {
                return ex.awaitTermination(Math.max(0L, wait.toNanos()), TimeUnit.NANOSECONDS);
            }

            @Override
            public boolean isDone() {
                return ex.isTerminated();
            }
        };
    }

    @Override
    public Running submit(String threadName, Duration delay, Runnable work) {
        long delayNanos = Math.max(0L, delay.toNanos());
        Thread t = Thread.ofVirtual().name(threadName).unstarted(() -> {
            if (delayNanos > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(delayNanos);
                } catch (InterruptedException e) {
                    return;
                }
            }
            work.run();
        });
        t.start();
        return new ThreadRunning(t);
    }

    @Override
    public OwnThread newThread(String threadName, Runnable body) {
        Thread t = new Thread(body, threadName);
        t.setDaemon(true);
        return new ThreadRunning(t);
    }

    private record ThreadRunning(Thread thread) implements OwnThread {
        @Override
        public void cancel() {
            thread.interrupt();
        }

        @Override
        public boolean awaitDone(Duration wait) throws InterruptedException {
            if (thread.getState() == Thread.State.NEW) {
                return true;
            }
            return thread.join(wait.isNegative() ? Duration.ZERO : wait);
        }

        @Override
        public boolean isDone() {
            return thread.getState() == Thread.State.TERMINATED;
        }
    }
}
