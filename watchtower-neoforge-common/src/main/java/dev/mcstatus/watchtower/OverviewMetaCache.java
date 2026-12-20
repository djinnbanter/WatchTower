package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;

import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Keeps the last Overview meta answer so a poll does not redo the 7-day rollup analysis on the request thread.
 * An answer older than {@code refreshAfterNanos} is still returned at once while one background refresh runs.
 * An answer older than {@code maxAgeNanos} (an idle tab coming back) is rebuilt in the request instead.
 * Concurrent callers share one blocking rebuild and then receive its result. A read inside the refresh window still returns at once and does not wait.
 * {@link #invalidate()} drops the answer after an admin changes something, so the next call rebuilds in the request.
 * {@link #close()} (dashboard stop) drops the answer, starts no build and lets a running one store nothing; {@link #reopen()} undoes it.
 * A build that started before the stored answer's build never replaces it.
 */
final class OverviewMetaCache {

    private record Entry(JsonObject meta, long builtNanos, long startedNanos) {
    }

    private final Supplier<JsonObject> builder;
    private final LongSupplier clock;
    private final Executor refresher;
    private final long refreshAfterNanos;
    private final long maxAgeNanos;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final AtomicLong generation = new AtomicLong();
    private final Object rebuildLock = new Object();
    private final Consumer<RuntimeException> failureReporter;
    private final AtomicBoolean failureReported = new AtomicBoolean();
    private volatile boolean closed;
    private volatile Entry entry;

    OverviewMetaCache(Supplier<JsonObject> builder, LongSupplier clock, Executor refresher,
                      long refreshAfterNanos, long maxAgeNanos) {
        this(builder, clock, refresher, refreshAfterNanos, maxAgeNanos, e -> { });
    }

    /** A build that throws is reported once to {@code failureReporter}; the next report waits for a build that succeeds. */
    OverviewMetaCache(Supplier<JsonObject> builder, LongSupplier clock, Executor refresher,
                      long refreshAfterNanos, long maxAgeNanos, Consumer<RuntimeException> failureReporter) {
        this.failureReporter = failureReporter;
        this.builder = builder;
        this.clock = clock;
        this.refresher = refresher;
        this.refreshAfterNanos = refreshAfterNanos;
        this.maxAgeNanos = maxAgeNanos;
    }

    /** Forget the stored answer. A build already running keeps its result out of the cache. */
    synchronized void invalidate() {
        generation.incrementAndGet();
        entry = null;
    }

    /** The dashboard is stopping: no background build starts, and a running one keeps its result out of the cache. */
    synchronized void close() {
        closed = true;
        generation.incrementAndGet();
        entry = null;
    }

    /** The dashboard started again after a stop. */
    void reopen() {
        closed = false;
    }

    JsonObject get() {
        Entry e = entry;
        long now = clock.getAsLong();
        if (e == null || now - e.builtNanos >= maxAgeNanos) {
            return blockingRebuild();
        }
        if (now - e.builtNanos >= refreshAfterNanos && !closed && refreshing.compareAndSet(false, true)) {
            long gen = generation.get();
            try {
                refresher.execute(() -> {
                    try {
                        if (closed) {
                            return;
                        }
                        long started = clock.getAsLong();
                        store(gen, builder.get(), started);
                    } catch (RuntimeException failed) {
                        // keep the older answer
                        reportFailure(failed);
                    } finally {
                        refreshing.set(false);
                    }
                });
            } catch (RuntimeException rejected) {
                refreshing.set(false);
            }
        }
        return e.meta;
    }

    private JsonObject blockingRebuild() {
        synchronized (rebuildLock) {
            Entry e = entry;
            long now = clock.getAsLong();
            if (closed) {
                return e != null ? e.meta : new JsonObject();
            }
            if (e != null && now - e.builtNanos < maxAgeNanos) {
                return e.meta;
            }
            long gen = generation.get();
            long started = now;
            JsonObject fresh;
            try {
                fresh = builder.get();
            } catch (RuntimeException failed) {
                reportFailure(failed);
                throw failed;
            }
            store(gen, fresh, started);
            return fresh;
        }
    }

    private void reportFailure(RuntimeException failed) {
        if (failureReported.compareAndSet(false, true)) {
            try {
                failureReporter.accept(failed);
            } catch (RuntimeException ignored) {
                // a broken reporter must not change the answer
            }
        }
    }

    /** A build that started before the stored answer's build never replaces it. */
    private synchronized void store(long gen, JsonObject meta, long startedNanos) {
        Entry current = entry;
        if (closed || generation.get() != gen || (current != null && startedNanos - current.startedNanos < 0)) {
            return;
        }
        entry = new Entry(meta, clock.getAsLong(), startedNanos);
        failureReported.set(false);
    }
}
