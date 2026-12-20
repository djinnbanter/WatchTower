package dev.mcstatus.watchtower.runtime;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;

/**
 * Test adapter for {@link Jobs}: nothing runs until the test calls {@link #runAll()}, and time is a clock the test
 * moves. Periodic work runs once per {@code runAll()}, whatever its delay; one-shot work runs on the first
 * {@code runAll()} after it was submitted. No real threads, except the ones {@link #newThread} makes for jobs that
 * drive their own thread (the test starts those itself).
 *
 * <p>{@link #holdRunning} makes a task act like a job that ignores interrupt: waiting for it spends the whole wait
 * on the test clock and it never ends.
 */
public final class TestJobExecutors implements JobExecutorFactory {

    private final MovableClock clock;
    private final List<Task> tasks = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final Set<String> held = new HashSet<>();
    private boolean reject;
    private Error submitError;

    public TestJobExecutors() {
        this(Instant.parse("2026-11-13T12:00:00Z"));
    }

    public TestJobExecutors(Instant start) {
        this.clock = new MovableClock(start);
    }

    /** The clock to hand to {@link Jobs}. */
    public Clock clock() {
        return clock;
    }

    /** Moves the clock forward. */
    public void advance(Duration d) {
        clock.advance(d);
    }

    /** Runs every live task once, in the order it was started. Returns how many ran. */
    public int runAll() {
        List<Task> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(tasks);
        }
        int ran = 0;
        for (Task t : snapshot) {
            if (t.cancelled || t.done) {
                continue;
            }
            if (!t.periodic) {
                t.done = true;
            }
            t.work.run();
            ran++;
        }
        synchronized (this) {
            tasks.removeIf(t -> t.done || t.cancelled);
        }
        return ran;
    }

    /** Runs only the live tasks with this thread name, once each. Returns how many ran. */
    public int runNamed(String threadName) {
        List<Task> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(tasks);
        }
        int ran = 0;
        for (Task t : snapshot) {
            if (t.cancelled || t.done || !t.threadName.equals(threadName)) {
                continue;
            }
            if (!t.periodic) {
                t.done = true;
            }
            t.work.run();
            ran++;
        }
        synchronized (this) {
            tasks.removeIf(t -> t.done || t.cancelled);
        }
        return ran;
    }

    /** Live tasks: scheduled or queued, not cancelled, not finished. */
    public synchronized int pending() {
        return (int) tasks.stream().filter(t -> !t.cancelled && !t.done).count();
    }

    /** The task with this thread name ignores cancel: waiting on it uses up the wait and it stays running. */
    public synchronized void holdRunning(String threadName) {
        held.add(threadName);
    }

    /** Undoes {@link #holdRunning}: the task ends normally again (the next {@link #runAll()} runs it if it is live). */
    public synchronized void release(String threadName) {
        held.remove(threadName);
    }

    /** While true, {@link #schedule}, {@link #submit} and {@link #newThread} throw {@link RejectedExecutionException}. */
    public synchronized void rejectSubmits(boolean on) {
        reject = on;
    }

    /** While set, {@link #submit} throws this error (for example an out-of-memory "unable to create native thread"). */
    public synchronized void throwOnSubmit(Error error) {
        submitError = error;
    }

    /** What happened, in order: {@code schedule:<thread>}, {@code submit:<thread>}, {@code thread:<thread>}, {@code cancel:<thread>}, and any {@link #record} line. */
    public synchronized List<String> events() {
        return List.copyOf(events);
    }

    /** Adds a line to {@link #events()}, so a test can see where its own step fell. */
    public synchronized void record(String event) {
        events.add(event);
    }

    @Override
    public synchronized Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate, Runnable work) {
        refuseIfRejecting();
        events.add("schedule:" + threadName);
        Task t = new Task(threadName, true, work);
        tasks.add(t);
        return t;
    }

    @Override
    public synchronized Running submit(String threadName, Duration delay, Runnable work) {
        refuseIfRejecting();
        if (submitError != null) {
            throw submitError;
        }
        events.add("submit:" + threadName);
        Task t = new Task(threadName, false, work);
        tasks.add(t);
        return t;
    }

    @Override
    public synchronized OwnThread newThread(String threadName, Runnable body) {
        refuseIfRejecting();
        events.add("thread:" + threadName);
        Thread thread = new Thread(body, threadName);
        thread.setDaemon(true);
        return new TestThread(threadName, thread);
    }

    private void refuseIfRejecting() {
        if (reject) {
            throw new RejectedExecutionException("TestJobExecutors is rejecting");
        }
    }

    private synchronized boolean isHeld(String threadName) {
        return held.contains(threadName);
    }

    private synchronized void cancelled(String threadName) {
        events.add("cancel:" + threadName);
    }

    private final class Task implements Running {
        final String threadName;
        final boolean periodic;
        final Runnable work;
        volatile boolean cancelled;
        volatile boolean done;

        Task(String threadName, boolean periodic, Runnable work) {
            this.threadName = threadName;
            this.periodic = periodic;
            this.work = work;
        }

        @Override
        public void cancel() {
            cancelled(threadName);
            if (!isHeld(threadName)) {
                cancelled = true;
            }
        }

        @Override
        public boolean awaitDone(Duration wait) {
            if (isHeld(threadName)) {
                clock.advance(wait.isNegative() ? Duration.ZERO : wait);
                return false;
            }
            return isDone();
        }

        @Override
        public boolean isDone() {
            return !isHeld(threadName) && (cancelled || done);
        }
    }

    private final class TestThread implements OwnThread {
        final String threadName;
        final Thread thread;

        TestThread(String threadName, Thread thread) {
            this.threadName = threadName;
            this.thread = thread;
        }

        @Override
        public Thread thread() {
            return thread;
        }

        @Override
        public void cancel() {
            cancelled(threadName);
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

    /** A clock that moves only when told. */
    static final class MovableClock extends Clock {
        private volatile Instant now;

        MovableClock(Instant start) {
            this.now = start;
        }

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
