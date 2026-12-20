package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * One serial daemon thread for Watchtower's own disk writes.
 *
 * <p>Watchtower is a lag-diagnosis tool, so it must not be a source of tick stalls. Tick paths
 * collect in-memory values and hand immutable data here; serialization and I/O happen on
 * {@code watchtower-disk-writer}. Writes stay serialized so Watchtower never competes with
 * itself for the disk.
 *
 * <p>Not a {@code Jobs} job (D-52): its final drain runs after the jobs stop budget, with its own 10 s limit.
 * {@link #flush} waits for queued writes and keeps the writer; {@link #stop} drains and ends it, and later
 * {@link #submit}s are refused until {@link #start} (the next server start).
 */
public final class WatchtowerDiskWriter {

    @FunctionalInterface
    public interface Task {
        void run() throws Exception;
    }

    private static final String THREAD_NAME = "watchtower-disk-writer";
    private static final Object LOCK = new Object();
    private static ExecutorService exec;
    /** Guarded by {@link #LOCK}. True from {@link #stop} until {@link #start}: nothing is queued. */
    private static boolean stopped;
    private static volatile int generation;

    private WatchtowerDiskWriter() {
    }

    /**
     * Queue a write. Never throws and never blocks the caller.
     *
     * @return false when nothing was queued (the writer is stopped), so a caller holding a "queued" flag can clear it
     */
    public static boolean submit(String label, Task task) {
        if (task == null) {
            return false;
        }
        try {
            ExecutorService current = ensureExec();
            if (current == null) {
                return false;
            }
            current.execute(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    ModRuntime.logger().debug("Watchtower disk write failed ({}): {}", label, e.toString());
                }
            });
            return true;
        } catch (RejectedExecutionException ignored) {
            // Shutting down; the stop path performs any final synchronous write.
            return false;
        }
    }

    public static boolean isRunning() {
        synchronized (LOCK) {
            return exec != null && !exec.isShutdown();
        }
    }

    /**
     * Goes up each time a running writer is stopped. A stop that times out drops queued tasks, so
     * a caller that marked a task as queued under an older number must queue it again.
     */
    public static int generation() {
        return generation;
    }

    /**
     * Waits up to {@code wait} for every write queued before this call, and keeps the writer running. Nothing queued
     * is dropped when the wait runs out. Returns true when the queue drained (or nothing was queued).
     */
    public static boolean flush(Duration wait) {
        ExecutorService current;
        synchronized (LOCK) {
            current = exec;
        }
        if (current == null || current.isShutdown()) {
            return true;
        }
        CountDownLatch drained = new CountDownLatch(1);
        try {
            current.execute(drained::countDown);
        } catch (RejectedExecutionException stopping) {
            return true;
        }
        try {
            return drained.await(Math.max(0L, wait.toNanos()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Drain queued writes (up to 10s), then stop the thread. Later submits are refused until {@link #start}. */
    public static void stop() {
        ExecutorService current;
        synchronized (LOCK) {
            stopped = true;
            current = exec;
            exec = null;
            if (current != null) {
                generation++;
            }
        }
        if (current == null) {
            return;
        }
        current.shutdown();
        try {
            if (!current.awaitTermination(10, TimeUnit.SECONDS)) {
                current.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            current.shutdownNow();
        }
    }

    /** Lets writes queue again after a {@link #stop} (the next server start). The thread starts on the first write. */
    public static void start() {
        synchronized (LOCK) {
            stopped = false;
        }
    }

    private static ExecutorService ensureExec() {
        synchronized (LOCK) {
            if (stopped) {
                return null;
            }
            if (exec == null || exec.isShutdown()) {
                // Threads come from the jobs adapter, but the writer is not registered with Jobs (D-52).
                exec = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
                        r -> JobExecutorFactory.real().newThread(THREAD_NAME, r).thread());
            }
            return exec;
        }
    }
}
