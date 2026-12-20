package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.storage.SqliteAuditDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.storage.WriterJob;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps the audit log in the {@code audit_log} table of {@code watchtower.db}. {@link #append} never waits: the
 * entry goes into memory at once and a writer job saves the pending entries later. It throws only after
 * {@link #toMemory}, as the other five stores do after the switch. Reads come from memory and never run SQL.
 */
public final class SqliteAuditStore implements AuditStore, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final Logger LOG = Logger.getLogger(SqliteAuditStore.class.getName());
    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;
    private static final long RETRY_INTERVAL_MS = 5_000L;
    /** The writer's own drain limit at stop ({@code SqliteWriter.finish(10_000)}). */
    private static final long STOP_LIMIT_MS = 10_000L;
    private static final long WARN_EVERY_MS = 60_000L;

    /** Throws so a test can fail a drain the way a SQL error would. */
    @FunctionalInterface
    interface Hook {
        void run() throws Exception;
    }

    private final SqliteWriter writer;
    private final long retryIntervalMs;

    private final Object lock = new Object();
    /** Oldest first. Only a drain on the writer thread removes from it, always from the head. */
    private final ArrayDeque<AuditEvent> pending = new ArrayDeque<>();
    /** Saved and pending entries, oldest first, with the same cap as the file. */
    private final ArrayList<AuditEvent> shown = new ArrayList<>();

    /** True from submit until the drain job starts, so appends queue at most one drain. */
    private final AtomicBoolean drainQueued = new AtomicBoolean();
    private final AtomicBoolean loggedLateAppend = new AtomicBoolean();
    private final AtomicLong lastWarnMs = new AtomicLong(Long.MIN_VALUE / 2);
    private final AtomicLong lastDropWarnMs = new AtomicLong(Long.MIN_VALUE / 2);
    private final AtomicLong droppedSinceWarn = new AtomicLong();
    /** Entries removed from the head of pending, by a drain or by the cap. Guarded by {@link #lock}. */
    private long headRemoved;
    private static final int OPEN = 0;
    private static final int CLOSED_BY_CLOSE = 1;
    private static final int STOP_BEGUN = 2;
    /** One CAS picks how the store stops, so a close() racing beginStop() always sees which one won. */
    private final AtomicInteger stopMode = new AtomicInteger(OPEN);
    private final AtomicBoolean stopCounted = new AtomicBoolean();
    private volatile boolean closed;
    private volatile boolean handedOver;
    private volatile Hook beforeDrain;
    private final dev.mcstatus.watchtower.core.storage.StorageJobs jobs;
    private volatile dev.mcstatus.watchtower.core.storage.StorageJobs.Handle retryJob;

    private SqliteAuditStore(SqliteWriter writer, long retryIntervalMs,
            dev.mcstatus.watchtower.core.storage.StorageJobs jobs) {
        this.writer = writer;
        this.retryIntervalMs = retryIntervalMs;
        this.jobs = jobs == null ? dev.mcstatus.watchtower.core.storage.StorageJobs.NONE : jobs;
    }

    /** Loads the table on the writer, then serves reads from memory. Fails if the load fails. */
    public static SqliteAuditStore open(SqliteWriter writer) throws IOException {
        return open(writer, RETRY_INTERVAL_MS, null);
    }

    /** As {@link #open(SqliteWriter)}, with the retry running as a job of {@code jobs} (R51 D24). */
    public static SqliteAuditStore open(SqliteWriter writer,
            dev.mcstatus.watchtower.core.storage.StorageJobs jobs) throws IOException {
        return open(writer, RETRY_INTERVAL_MS, jobs);
    }

    static SqliteAuditStore open(SqliteWriter writer, long retryIntervalMs,
            dev.mcstatus.watchtower.core.storage.StorageJobs jobs) throws IOException {
        Objects.requireNonNull(writer, "writer");
        SqliteAuditStore store = new SqliteAuditStore(writer, retryIntervalMs, jobs);
        List<AuditEvent> loaded;
        try {
            WriterJob<List<AuditEvent>> job = writer.submitJob(
                    () -> SqliteAuditDao.load(writer.connectionOnWriter()));
            loaded = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (RuntimeException e) {
            throw new IOException("could not load the audit log from the database", e);
        }
        synchronized (store.lock) {
            store.shown.addAll(loaded);
            store.capShown();
        }
        store.retryJob = store.jobs.repeat("storage-audit-retry", retryIntervalMs, retryIntervalMs, store::retryTick);
        return store;
    }

    /** Runs on the writer thread at the start of each drain, before the transaction. */
    void setBeforeDrainForTest(Hook hook) {
        beforeDrain = hook;
    }

    int pendingCountForTest() {
        synchronized (lock) {
            return pending.size();
        }
    }

    /** @throws StorageStoppedException once the log was handed to memory; the entry is not kept here. */
    @Override
    public void append(AuditEvent event) throws StorageStoppedException {
        // AuditLog.read drops a line without an event name, so JSON mode never shows one either.
        if (event == null || event.event() == null) {
            return;
        }
        if (handedOver) {
            throw handedOverError();
        }
        try {
            int dropped = 0;
            synchronized (lock) {
                if (handedOver) {
                    throw handedOverError();
                }
                pending.addLast(event);
                shown.add(event);
                capShown();
                while (pending.size() > AuditLog.MAX_ENTRIES) {
                    pending.pollFirst();
                    headRemoved++;
                    dropped++;
                }
            }
            if (dropped > 0) {
                warnDropped(dropped);
            }
            if (closed) {
                if (loggedLateAppend.compareAndSet(false, true)) {
                    LOG.warning("An audit entry arrived after the database closed. It is kept in memory only.");
                }
                return;
            }
            requestDrain();
        } catch (RuntimeException ignored) {
            // An audit write must never break the action it describes.
        }
    }

    private StorageStoppedException handedOverError() {
        Throwable cause = writer.failure().orElseGet(() -> new IllegalStateException("the audit log was handed to memory"));
        return new StorageStoppedException(StorageHealth.describe(cause), cause);
    }

    @Override
    public List<AuditEvent> recent(int limit) {
        List<AuditEvent> newestFirst;
        synchronized (lock) {
            newestFirst = new ArrayList<>(shown);
        }
        Collections.reverse(newestFirst);
        int cap = limit > 0 ? Math.min(limit, newestFirst.size()) : newestFirst.size();
        return List.copyOf(newestFirst.subList(0, cap));
    }

    /**
     * Hands the log to a memory-only store for degraded mode: a copy of what reads return now, which already
     * holds the pending entries. Stops the retry thread and any drain, and later appends here throw
     * {@link StorageStoppedException}.
     * Never throws.
     */
    public InMemoryAuditStore toMemory() {
        List<AuditEvent> copy;
        synchronized (lock) {
            handedOver = true;
            closed = true;
            stopMode.compareAndSet(OPEN, CLOSED_BY_CLOSE);
            drainQueued.set(false);
            copy = new ArrayList<>(shown);
        }
        stopRetry();
        return InMemoryAuditStore.seeded(copy);
    }

    /** Asks for a drain and returns at once, as {@link #append} does. */
    @Override
    public void flush() {
        if (!closed) {
            requestDrain();
        }
    }

    /**
     * Stops the retry thread and makes one last drain within the writer's stop limit. Entries still pending
     * after that are counted in the log and kept in memory only. After {@link #beginStop} it makes no drain and
     * only counts. Never throws.
     */
    @Override
    public void close() {
        close(true);
    }

    /** As {@link #close()}; with {@code clean} false the writer did not finish, so the count is worded as a maybe. */
    public void close(boolean clean) {
        if (handedOver) {
            return;
        }
        if (stopMode.compareAndSet(OPEN, CLOSED_BY_CLOSE)) {
            closed = true;
            stopRetry();
            try {
                if (pendingCountForTest() > 0) {
                    writer.submitJob(() -> drain(false)).await(STOP_LIMIT_MS, STARTED_GRACE_MS);
                }
            } catch (IOException | RuntimeException ignored) {
                // The count below says what was lost.
            }
        } else if (stopMode.get() != STOP_BEGUN || !stopCounted.compareAndSet(false, true)) {
            return;
        }
        int left = pendingCountForTest();
        if (left > 0) {
            LOG.log(Level.WARNING, clean ? "{0} audit entries could not be saved before stop."
                    : "{0} audit entries may not have been saved before stop.", Integer.toString(left));
        }
    }

    /**
     * The first half of a stop for a caller that finishes the writer itself: stops the retry thread and queues the
     * last drain without waiting, so the writer's finish runs it inside its own limit. {@link #close()} after the
     * finish then only counts what was not saved. Never throws.
     */
    public void beginStop() {
        if (!stopMode.compareAndSet(OPEN, STOP_BEGUN)) {
            return;
        }
        closed = true;
        stopRetry();
        try {
            if (pendingCountForTest() > 0) {
                writer.submitJob(() -> drain(false));
            }
        } catch (RuntimeException ignored) {
            // close() counts what was not saved.
        }
    }

    private void requestDrain() {
        if (!drainQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            writer.submitJob(() -> drain(true));
        } catch (RuntimeException e) {
            drainQueued.set(false);
        }
    }

    /**
     * Saves a snapshot of the pending entries in one transaction. Clearing the flag before the snapshot means an
     * append that misses the snapshot queues a new drain. On failure the entries stay pending for the next try.
     */
    private Void drain(boolean willRetry) {
        drainQueued.set(false);
        List<AuditEvent> batch;
        long headAtSnapshot;
        synchronized (lock) {
            if (handedOver || pending.isEmpty()) {
                return null;
            }
            batch = List.copyOf(pending);
            headAtSnapshot = headRemoved;
        }
        try {
            Hook hook = beforeDrain;
            if (hook != null) {
                hook.run();
            }
            SqliteAuditDao.insertAndCap(writer.connectionOnWriter(), batch, Instant.now());
        } catch (Exception e) {
            if (willRetry) {
                warnLimited(batch.size(), e);
            }
            return null;
        }
        synchronized (lock) {
            // The batch was the head of pending. The cap may have dropped some of it since, so only the rest goes.
            long capped = headRemoved - headAtSnapshot;
            for (long i = capped; i < batch.size() && !pending.isEmpty(); i++) {
                pending.pollFirst();
                headRemoved++;
            }
        }
        return null;
    }

    private void warnLimited(int count, Exception e) {
        long now = System.currentTimeMillis();
        long last = lastWarnMs.get();
        if (now - last >= WARN_EVERY_MS && lastWarnMs.compareAndSet(last, now)) {
            LOG.log(Level.WARNING, "WatchTower could not save " + count
                    + " audit entries to the database. It will try again.", e);
        }
    }

    private void warnDropped(int count) {
        droppedSinceWarn.addAndGet(count);
        long now = System.currentTimeMillis();
        long last = lastDropWarnMs.get();
        if (now - last >= WARN_EVERY_MS && lastDropWarnMs.compareAndSet(last, now)) {
            LOG.log(Level.WARNING, "WatchTower dropped {0} old audit entries it could not save. The newest {1} are kept.",
                    new Object[] {Long.toString(droppedSinceWarn.getAndSet(0)), Integer.toString(AuditLog.MAX_ENTRIES)});
        }
    }

    private void retryTick() {
        if (!closed && pendingCountForTest() > 0) {
            requestDrain();
        }
    }

    private void stopRetry() {
        dev.mcstatus.watchtower.core.storage.StorageJobs.Handle h = retryJob;
        if (h != null) {
            h.cancel();
        }
    }

    /** Caller holds {@link #lock}. Same order as the file: drop entries older than 90 days, then keep the newest 2000. */
    private void capShown() {
        Instant cutoff = Instant.now().minus(AuditLog.RETENTION_DAYS, ChronoUnit.DAYS);
        shown.removeIf(row -> isBefore(row.at(), cutoff));
        if (shown.size() > AuditLog.MAX_ENTRIES) {
            shown.subList(0, shown.size() - AuditLog.MAX_ENTRIES).clear();
        }
    }

    private static boolean isBefore(String isoInstant, Instant cutoff) {
        if (isoInstant == null) {
            return false;
        }
        try {
            return Instant.parse(isoInstant).isBefore(cutoff);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
