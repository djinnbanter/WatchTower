package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.Owner;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * One stale-while-refresh cache. The first read scans on the request. Later reads
 * return the stored copy and start one background refresh. A caller that must see
 * fresh data (a user-pressed Scan button, an upload) uses {@link #scanNow} or
 * {@link #invalidate}.
 *
 * <p>Each cache owns one daemon thread with its own name so a slow scan in one
 * cache never queues behind a slow scan in another. The thread is a world job on {@code Jobs} (R49 D10).
 */
final class StaleWhileRefresh<T> {
    @FunctionalInterface
    interface Source<T> {
        T load() throws Exception;
    }

    record Result<T>(T value, boolean refreshing) {
    }

    private final Executor executor;
    private final UnaryOperator<T> copier;
    private final ConcurrentHashMap<String, Slot<T>> slots = new ConcurrentHashMap<>();

    /** A cache whose refreshes run on one world thread named {@code threadName}, from the current {@code Jobs}. */
    StaleWhileRefresh(String threadName, UnaryOperator<T> copier) {
        this(CurrentJobs::get, threadName, copier);
    }

    /**
     * Refreshes run on one thread per cache, made and registered on the {@code Jobs} that {@code jobs} answers at
     * the time (D10). A stop ends the thread; the next refresh after {@code Jobs.start} makes a new one, and a
     * refresh Jobs refuses answers "not refreshing".
     */
    StaleWhileRefresh(Supplier<Jobs> jobs, String threadName, UnaryOperator<T> copier) {
        this(new JobsThread(jobs, threadName), copier);
    }

    StaleWhileRefresh(Executor executor, UnaryOperator<T> copier) {
        this.copier = copier;
        this.executor = executor;
    }

    static String key(String serverDir) {
        return Path.of(serverDir).toAbsolutePath().normalize().toString();
    }

    /** Stored copy plus a background refresh, or a scan on this request when nothing is stored. */
    Result<T> get(String key, String token, Source<T> source) throws Exception {
        Slot<T> slot = slots.computeIfAbsent(key, ignored -> new Slot<>());
        synchronized (slot) {
            T stored = slot.value;
            boolean tokenChanged = slot.token == null ? token != null : !slot.token.equals(token);
            if (stored == null || tokenChanged) {
                T loaded = source.load();
                if (loaded == null) {
                    return new Result<>(null, false);
                }
                slot.value = copier.apply(loaded);
                slot.token = token;
                slot.generation++;
                return new Result<>(copier.apply(slot.value), false);
            }
            boolean refreshing = refresh(slot, source);
            return new Result<>(copier.apply(stored), refreshing);
        }
    }

    /** Scan on this request and store the result. Never returns stored data. */
    T scanNow(String key, String token, Source<T> source) throws Exception {
        Slot<T> slot = slots.computeIfAbsent(key, ignored -> new Slot<>());
        synchronized (slot) {
            T loaded = source.load();
            if (loaded == null) {
                return null;
            }
            slot.value = copier.apply(loaded);
            slot.token = token;
            slot.generation++;
            return copier.apply(slot.value);
        }
    }

    /** Drop the stored copy. A refresh already running cannot put the old one back. */
    void invalidate(String key) {
        Slot<T> slot = slots.get(key);
        if (slot == null) {
            return;
        }
        synchronized (slot) {
            slot.value = null;
            slot.token = null;
            slot.generation++;
        }
    }

    void reset() {
        slots.clear();
    }

    T stored(String key) {
        Slot<T> slot = slots.get(key);
        return slot == null ? null : slot.value;
    }

    String token(String key) {
        Slot<T> slot = slots.get(key);
        return slot == null ? null : slot.token;
    }

    boolean running(String key) {
        Slot<T> slot = slots.get(key);
        return slot != null && slot.running.get();
    }

    /** True when a refresh is running for {@code slot} after this call: one already was, or this one started. */
    private boolean refresh(Slot<T> slot, Source<T> source) {
        if (!slot.running.compareAndSet(false, true)) {
            return true;
        }
        long started = slot.generation;
        try {
            executor.execute(() -> {
                try {
                    T loaded = source.load();
                    if (loaded != null) {
                        T kept = copier.apply(loaded);
                        synchronized (slot) {
                            if (slot.generation == started) {
                                slot.value = kept;
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // A failed scan leaves the stored copy in place.
                } finally {
                    slot.running.set(false);
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            // Refused (stopped world, executor shut down): nothing is refreshing (D10).
            slot.running.set(false);
            return false;
        }
    }

    /**
     * One thread per cache, on the {@code Jobs} the supplier answers. Rebuilt after a stop shut it down; a stopped
     * {@code Jobs} refuses with {@code JobsStopped}, which the caller reads as "not refreshing".
     */
    static final class JobsThread implements Executor {
        private final Supplier<Jobs> jobs;
        private final String name;
        private ExecutorService current;
        private Jobs owner;

        JobsThread(Supplier<Jobs> jobs, String threadName) {
            this.jobs = jobs;
            this.name = threadName.startsWith("watchtower-") ? threadName.substring("watchtower-".length()) : threadName;
        }

        @Override
        public void execute(Runnable task) {
            executor().execute(task);
        }

        private synchronized ExecutorService executor() {
            Jobs now = jobs.get();
            if (current == null || current.isShutdown() || owner != now) {
                ThreadPoolExecutor made = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(), now.threadFactory(name, Owner.WORLD));
                current = now.executor(name, Owner.WORLD, made);
                owner = now;
            }
            return current;
        }
    }

    private static final class Slot<T> {
        private final AtomicBoolean running = new AtomicBoolean();
        private volatile T value;
        private volatile String token;
        private long generation;
    }
}
