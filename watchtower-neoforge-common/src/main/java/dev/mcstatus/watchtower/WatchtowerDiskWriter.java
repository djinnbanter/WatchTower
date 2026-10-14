package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * One serial daemon thread for Watchtower's own disk writes.
 *
 * <p>Watchtower is a lag-diagnosis tool, so it must not be a source of tick stalls. Tick paths
 * collect in-memory values and hand immutable data here; serialization and I/O happen on
 * {@code watchtower-disk-writer}. Writes stay serialized so Watchtower never competes with
 * itself for the disk.
 */
public final class WatchtowerDiskWriter {

    @FunctionalInterface
    public interface Task {
        void run() throws Exception;
    }

    private static final Object LOCK = new Object();
    private static ExecutorService exec;
    private static volatile int generation;

    private WatchtowerDiskWriter() {
    }

    /**
     * Queue a write. Never throws and never blocks the caller.
     *
     * @return false when nothing was queued, so a caller holding a "queued" flag can clear it
     */
    public static boolean submit(String label, Task task) {
        if (task == null) {
            return false;
        }
        try {
            ensureExec().execute(() -> {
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

    /** Drain queued writes (up to 10s), then stop the thread. */
    public static void stop() {
        ExecutorService current;
        synchronized (LOCK) {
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

    private static ExecutorService ensureExec() {
        synchronized (LOCK) {
            if (exec == null || exec.isShutdown()) {
                exec = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "watchtower-disk-writer");
                    t.setDaemon(true);
                    return t;
                });
            }
            return exec;
        }
    }
}
