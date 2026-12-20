package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.LiveSeriesCodes;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.io.IOException;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Background flusher for live chart points. The server tick enqueues only; SQL runs on the writer
 * thread or on {@link #flushNow()} from a non-server thread.
 */
public final class SqliteWriter {

    private static final Logger LOG = Logger.getLogger(SqliteWriter.class.getName());

    static final int BUFFER_CAP = 20_000;
    private static final int FLUSH_WAIT_MS = 5_000;
    private static final int DEFAULT_SUBMIT_TIMEOUT_MS = 2_000;
    private static final int SUBMIT_TIMEOUT_MIN_MS = 100;
    private static final int SUBMIT_TIMEOUT_MAX_MS = 60_000;
    static final String FINISH_TIMEOUT_LOG =
            "WatchTower could not finish saving chart history within 10 seconds. This stop is not marked clean.";
    static final long HUNG_LIMIT_MS = 60_000;
    static final long WATCHDOG_PERIOD_MS = 5_000;
    static final long STUCK_JOIN_MS = 5_000;
    static final String STUCK_WRITER_LOG =
            "The WatchTower database writer is stuck. WatchTower stopped without waiting for it. This stop is not marked clean.";
    private static final int BATCH_MAX_POINTS = 1_000;
    private static final int BATCH_MAX_SEC = 5;
    private static final int THIN_BATCH = 5_000;
    private static final long THIN_INTERVAL_SEC = 3600L;
    private static final String DROP_WARNING_PREFIX =
            "WatchTower dropped chart points because the save buffer was full. Total dropped: ";
    static final String SAVE_FAILURE_WARNING =
            "WatchTower could not save chart history to the database. It is still watching. It is not writing the JSON history files.";

    private final Connection connection;
    private final Driver readDriver;
    private SqliteReadPool readPool;

    /** For tests that keep the read connections busy. */
    SqliteReadPool readPool() {
        return readPool;
    }
    private volatile Supplier<String> liveLatestSupplier;
    private final Object bufferLock = new Object();
    /** Insertion-ordered keys; value holds series, epoch, and sample. */
    private final LinkedHashMap<LiveKey, LiveSample> buffer = new LinkedHashMap<>();
    private final Object rollupLock = new Object();
    private final ArrayList<JsonObject> rollupQueue = new ArrayList<>();

    private final AtomicLong droppedPoints = new AtomicLong();
    private final AtomicLong droppedRollups = new AtomicLong();
    private volatile int rollupQueueCap = BUFFER_CAP;
    private long lastWarnedDropped;
    private long lastWarnEpochSec = Long.MIN_VALUE;
    private long lastSaveFailureWarnEpochSec = Long.MIN_VALUE;

    private volatile LongSupplier clock = () -> Instant.now().getEpochSecond();
    private volatile boolean failNextWrite;
    private volatile boolean throwOnceInWriteBatch;
    private volatile boolean throwOnceInWriteRollups;
    private volatile Throwable throwOnceInWriteRollupsWith;
    private volatile int throwOnRollupRowIndex = -1;
    private volatile boolean paused;
    private volatile boolean running;
    /** Set when {@link #finish(long)} times out; the writer must exit without SQL or a clean marker. */
    private volatile boolean shutdownAborted;
    private volatile boolean cleanStopWritten;
    private long submitTimeoutMs = DEFAULT_SUBMIT_TIMEOUT_MS;
    private int flushCount;

    private Thread writerThread;
    private final Object wakeLock = new Object();

    private volatile boolean pauseAfterBatchDrain;
    private final Object batchDrainLock = new Object();
    private volatile boolean batchDrainedAwaitingResume;
    private volatile boolean flushInProgress;
    /** System.nanoTime() when the current job or flush cycle began, 0 while idle. Read by the watchdog. */
    private volatile long busySinceNanos;
    /** The job running on the writer thread now, null between jobs. {@link #fail} completes it at once. */
    private volatile WriterJob<?> runningJob;
    private volatile long hungLimitMs = HUNG_LIMIT_MS;
    private volatile long watchdogPeriodMs = WATCHDOG_PERIOD_MS;
    private ScheduledExecutorService watchdog;
    private final java.util.concurrent.ThreadFactory threads;

    private int rawHours = 24;
    private int retentionHours = 2160;
    private int rollupRetentionDays = 90;
    private long lastThinPassCompletedSec = Long.MIN_VALUE;
    private boolean thinPassInProgress;
    private List<Integer> thinPassSeries = List.of();
    private int thinPassNextIndex;
    private long thinPassNowSec;

    private final Queue<WriterJob<?>> jobQueue = new ConcurrentLinkedQueue<>();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private volatile Consumer<Throwable> failureListener;
    private long invalidRollupRows;
    private long lastInvalidRollupWarnEpochSec = Long.MIN_VALUE;

    public SqliteWriter(Connection connection) {
        this(connection, null);
    }

    public SqliteWriter(Connection connection, Driver readDriver) {
        this(connection, readDriver, null);
    }

    /** {@code threads} makes the writer thread and its watchdog; null falls back to plain daemon threads. */
    public SqliteWriter(Connection connection, Driver readDriver, java.util.concurrent.ThreadFactory threads) {
        this.connection = connection;
        this.readDriver = readDriver;
        this.threads = threads;
    }

    /** One daemon thread, made by the owner's factory when there is one (D12), else a plain thread. */
    private Thread newThread(Runnable body, String name) {
        Thread t = threads != null ? threads.newThread(body) : new Thread(body);
        t.setName(name);
        t.setDaemon(true);
        return t;
    }

    public void start() {
        if (running) {
            return;
        }
        try {
            String url = connection.getMetaData().getURL();
            if (readDriver == null) {
                throw new IllegalStateException("read driver is required for the storage read pool");
            }
            readPool = new SqliteReadPool(url, readDriver);
        } catch (SQLException e) {
            throw new IllegalStateException("could not open read pool", e);
        }
        running = true;
        lastThinPassCompletedSec = clock.getAsLong();
        writerThread = newThread(this::writerLoop, "watchtower-storage-writer");
        writerThread.start();
        startWatchdog();
    }

    private synchronized void startWatchdog() {
        stopWatchdog();
        ScheduledExecutorService w = Executors.newSingleThreadScheduledExecutor(
                r -> newThread(r, "watchtower-storage-watchdog"));
        w.scheduleAtFixedRate(this::checkHung, watchdogPeriodMs, watchdogPeriodMs, TimeUnit.MILLISECONDS);
        watchdog = w;
    }

    private synchronized void stopWatchdog() {
        if (watchdog != null) {
            watchdog.shutdownNow();
            watchdog = null;
        }
    }

    private void checkHung() {
        long since = busySinceNanos;
        if (since != 0 && failure.get() == null
                && (System.nanoTime() - since) / 1_000_000L > hungLimitMs) {
            fail(new IllegalStateException("writer busy for more than 60 s"));
        }
    }

    void setHungLimitMs(long ms) {
        this.hungLimitMs = ms;
    }

    void setWatchdogPeriodMs(long ms) {
        this.watchdogPeriodMs = ms;
        if (running) {
            startWatchdog();
        }
    }

    public boolean writerAlive() {
        Thread t = writerThread;
        return t != null && t.isAlive();
    }

    public void setLiveLatestSupplier(Supplier<String> supplier) {
        this.liveLatestSupplier = supplier;
    }

    public static int clampSubmitTimeoutMs(int readValue) {
        if (readValue < SUBMIT_TIMEOUT_MIN_MS) {
            return SUBMIT_TIMEOUT_MIN_MS;
        }
        if (readValue > SUBMIT_TIMEOUT_MAX_MS) {
            return SUBMIT_TIMEOUT_MAX_MS;
        }
        return readValue;
    }

    public void setSubmitTimeoutMs(int timeoutMs) {
        this.submitTimeoutMs = clampSubmitTimeoutMs(timeoutMs);
    }

    public long submitTimeoutMs() {
        return submitTimeoutMs;
    }

    public void submitAndWait() throws IOException {
        submitAndWait(submitTimeoutMs);
    }

    public void submitAndWait(long timeoutMs) throws IOException {
        throwIfFailed();
        if (ServerThread.isCurrent()) {
            // D14: the tick never waits for the writer. The flush still happens, on the writer thread.
            wake();
            return;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        if (!hasQueuedWork() && !flushInProgress) {
            return;
        }
        int flushesBefore = flushCount;
        while (hasQueuedWork() || flushInProgress || flushCount <= flushesBefore) {
            throwIfFailed();
            if (System.currentTimeMillis() > deadline) {
                throw new IOException("timed out waiting for storage writer");
            }
            if (paused) {
                flushNow();
            } else {
                wake();
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted waiting for storage writer", e);
                }
            }
        }
    }

    /**
     * Runs {@code task} on the writer thread (for reads and meta that must not run on the server
     * thread). Waits up to {@code timeoutMs} on the caller.
     */
    public <T> T runOnWriter(Callable<T> task, long timeoutMs) throws IOException {
        if (ServerThread.isCurrent()) {
            throw new IllegalStateException("Server thread must not wait on the storage writer");
        }
        return submitJob(task).await(timeoutMs, 10_000);
    }

    /** Called once, on the thread that detects the failure and outside any writer lock. */
    public void setFailureListener(Consumer<Throwable> listener) {
        this.failureListener = listener;
    }

    public Optional<Throwable> failure() {
        return Optional.ofNullable(failure.get());
    }

    /** Tests only: puts the writer in the failed state as a dead or hung writer would. */
    void injectFailure(Throwable t) {
        fail(t);
    }

    private void throwIfFailed() throws StorageStoppedException {
        Throwable t = failure.get();
        if (t != null) {
            throw stopped(t);
        }
    }

    private static StorageStoppedException stopped(Throwable cause) {
        return new StorageStoppedException(StorageHealth.describe(cause), cause);
    }

    /** The single path into the failed state. Safe from any thread; only the first call acts. */
    private void fail(Throwable t) {
        if (!failure.compareAndSet(null, t)) {
            return;
        }
        drainJobsAsStopped(t);
        // A hung job may never return; its waiter is told now, so it lets go of its locks.
        WriterJob<?> running = runningJob;
        if (running != null) {
            running.failStarted(stopped(t));
        }
        Consumer<Throwable> listener = failureListener;
        if (listener != null) {
            try {
                listener.accept(t);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Storage failure listener threw", e);
            }
        }
    }

    private void drainJobsAsStopped(Throwable t) {
        StorageStoppedException stopped = stopped(t);
        WriterJob<?> job;
        while ((job = jobQueue.poll()) != null) {
            job.failIfQueued(stopped);
        }
    }

    /** Queues {@code task} for the writer thread. The caller decides how long to wait via {@link WriterJob#await}. */
    public <T> WriterJob<T> submitJob(Callable<T> task) {
        Throwable t = failure.get();
        if (t != null) {
            return WriterJob.failed(stopped(t));
        }
        WriterJob<T> job = new WriterJob<>(task);
        jobQueue.add(job);
        t = failure.get();
        if (t != null) {
            // fail() may have drained the queue just before the add above
            drainJobsAsStopped(t);
        }
        wake();
        return job;
    }

    boolean onWriterThread() {
        return Thread.currentThread() == writerThread;
    }

    /** The writer's own connection, for SQL inside a {@link #submitJob} task. */
    public Connection connectionOnWriter() {
        if (Thread.currentThread() != writerThread) {
            throw new IllegalStateException("connectionOnWriter must be called on the storage writer thread");
        }
        return connection;
    }

    /** Bootstrap payload for {@code loadLive}: meta text plus committed points in the last 60 seconds. */
    public record LiveBootstrap(String liveLatestJson, List<StoredPoint> pointsLastSixtySec) {
    }

    public LiveBootstrap readLiveBootstrap() throws SQLException {
        if (readPool == null) {
            throw new SQLException("read pool is not open");
        }
        long nowSec = clock.getAsLong();
        long fromSec = nowSec - 60;
        Connection c = readPool.borrow();
        try {
            String liveLatest = SqliteLiveDao.getMeta(c, "live_latest");
            List<StoredPoint> points = new ArrayList<>();
            for (int series = 1; series <= LiveSeriesCodes.NAMES.size(); series++) {
                for (SqliteLiveDao.LivePointRow row : SqliteLiveDao.points(c, series, fromSec, nowSec)) {
                    points.add(new StoredPoint(series, row.epochSec(), row.value()));
                }
            }
            return new LiveBootstrap(liveLatest, points);
        } finally {
            readPool.release(c);
        }
    }

    /** Writer-thread only: true when the rollups table has no rows. */
    public boolean rollupsTableEmptyOnWriter() throws SQLException {
        if (readPool == null) {
            return true;
        }
        Connection c = readPool.borrow();
        try {
            return !SqliteRollupDao.hasAnyRow(c);
        } finally {
            readPool.release(c);
        }
    }

    private void processJobQueue() {
        WriterJob<?> job;
        while ((job = jobQueue.poll()) != null) {
            Throwable failed = failure.get();
            if (failed != null || shutdownAborted) {
                job.failIfQueued(failed != null ? stopped(failed) : stopped(new IllegalStateException("stop aborted")));
                continue;
            }
            long previous = busySinceNanos;
            busySinceNanos = System.nanoTime();
            runningJob = job;
            try {
                job.run();
            } finally {
                runningJob = null;
                // Inside a flush cycle the cycle's own SQL restarts its clock; the jobs are not one span.
                busySinceNanos = previous == 0 ? 0 : System.nanoTime();
            }
        }
    }

    public List<StoredPoint> readPoints(int series, long fromSec, long toSec) {
        if (readPool == null) {
            throw new IllegalStateException("read pool is not open");
        }
        Connection c = readPool.borrow();
        try {
            List<StoredPoint> out = new ArrayList<>();
            for (SqliteLiveDao.LivePointRow row : SqliteLiveDao.points(c, series, fromSec, toSec)) {
                out.add(new StoredPoint(series, row.epochSec(), row.value()));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("readPoints failed", e);
        } finally {
            readPool.release(c);
        }
    }

    /** Clock-aligned buckets (sum, count, peak) of a series between two seconds, summed in SQL. */
    public List<SqliteLiveDao.BucketRow> readBuckets(int series, long fromSec, long toSec, int widthSec) {
        if (readPool == null) {
            throw new IllegalStateException("read pool is not open");
        }
        Connection c = readPool.borrow();
        try {
            return SqliteLiveDao.buckets(c, series, fromSec, toSec, widthSec);
        } catch (SQLException e) {
            throw new IllegalStateException("readBuckets failed", e);
        } finally {
            readPool.release(c);
        }
    }

    /** Like {@link #readPoints} but returns about {@code target} points however many rows are stored. */
    public List<StoredPoint> readPointsSampled(int series, long fromSec, long toSec, int target) {
        if (readPool == null) {
            throw new IllegalStateException("read pool is not open");
        }
        Connection c = readPool.borrow();
        try {
            List<StoredPoint> out = new ArrayList<>();
            for (SqliteLiveDao.LivePointRow row : SqliteLiveDao.sampled(c, series, fromSec, toSec, target)) {
                out.add(new StoredPoint(series, row.epochSec(), row.value()));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("readPointsSampled failed", e);
        } finally {
            readPool.release(c);
        }
    }

    public List<JsonObject> readRollups(long fromSec, long toSec) {
        if (ServerThread.isCurrent()) {
            // D14: the read pool refuses the Server thread and the tick must not wait. Ask for the rows with
            // readRollupsAsync; this call has nothing to give.
            return List.of();
        }
        return readRollupsFromPool(fromSec, toSec);
    }

    /**
     * Reads the rollup rows on the writer thread and hands them to {@code onRows} there. Never waits, so the
     * server thread may call it. A writer that has stopped drops the request.
     */
    public void readRollupsAsync(long fromSec, long toSec, Consumer<List<JsonObject>> onRows) {
        readRollupsAsync(fromSec, toSec, onRows, failure -> { });
    }

    /** Same, and {@code onFailed} runs when the read fails or the writer drops it, so the caller can ask again. */
    public void readRollupsAsync(long fromSec, long toSec, Consumer<List<JsonObject>> onRows,
                                 Consumer<Throwable> onFailed) {
        // The writer's own connection: borrowing from the pool here could hold the writer for seconds when every
        // read connection is busy.
        readAsync(() -> {
            try {
                return SqliteRollupDao.rowsBetween(connectionOnWriter(), fromSec, toSec);
            } catch (SQLException e) {
                throw new IllegalStateException("readRollups failed", e);
            }
        }, onRows, onFailed);
    }

    /**
     * The body of {@link #readRollupsAsync}, with the read passed in. {@code onRows} runs for rows, {@code onFailed}
     * for an error or no rows (null error then). An exception from {@code onRows} stays with the caller's own
     * {@code finally}: it is not reported as a failed read.
     */
    void readAsync(java.util.concurrent.Callable<List<JsonObject>> read, Consumer<List<JsonObject>> onRows,
                   Consumer<Throwable> onFailed) {
        submitJob(read).done().whenComplete((rows, error) -> {
            if (error == null && rows != null) {
                onRows.accept(rows);
            } else {
                onFailed.accept(error);
            }
        });
    }

    private List<JsonObject> readRollupsFromPool(long fromSec, long toSec) {
        if (readPool == null) {
            throw new IllegalStateException("read pool is not open");
        }
        Connection c = readPool.borrow();
        try {
            return SqliteRollupDao.rowsBetween(c, fromSec, toSec);
        } catch (SQLException e) {
            throw new IllegalStateException("readRollups failed", e);
        } finally {
            readPool.release(c);
        }
    }

    public List<JsonObject> readRollupsForHours(int hours) {
        long nowSec = clock.getAsLong();
        long fromSec = nowSec - (long) hours * 3600L;
        return readRollups(fromSec, nowSec);
    }

    public boolean hasRollupsInDatabase() {
        if (readPool == null) {
            return false;
        }
        Connection c = readPool.borrow();
        try {
            return SqliteRollupDao.hasAnyRow(c);
        } catch (SQLException e) {
            throw new IllegalStateException("hasRollupsInDatabase failed", e);
        } finally {
            readPool.release(c);
        }
    }

    public String readMeta(String key) {
        if (readPool == null) {
            return null;
        }
        Connection c = readPool.borrow();
        try {
            return SqliteLiveDao.getMeta(c, key);
        } catch (SQLException e) {
            throw new IllegalStateException("readMeta failed", e);
        } finally {
            readPool.release(c);
        }
    }

    public List<StoredPoint> peekBufferedLive(int series) {
        synchronized (bufferLock) {
            List<StoredPoint> out = new ArrayList<>();
            for (LiveSample s : buffer.values()) {
                if (s.series == series) {
                    out.add(new StoredPoint(s.series, s.epochSec, s.value));
                }
            }
            return out;
        }
    }

    public void enqueueRollup(JsonObject row) {
        if (!hasValidTs(row)) {
            noteInvalidRollupRow();
            return;
        }
        synchronized (rollupLock) {
            while (rollupQueue.size() >= rollupQueueCap) {
                rollupQueue.remove(0);
                droppedRollups.incrementAndGet();
            }
            rollupQueue.add(row.deepCopy());
        }
    }

    private static boolean hasValidTs(JsonObject row) {
        try {
            Instant.parse(row.get("ts").getAsString());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void noteInvalidRollupRow() {
        long count;
        synchronized (rollupLock) {
            invalidRollupRows++;
            long nowSec = clock.getAsLong();
            if (lastInvalidRollupWarnEpochSec != Long.MIN_VALUE && nowSec - lastInvalidRollupWarnEpochSec < 60) {
                return;
            }
            lastInvalidRollupWarnEpochSec = nowSec;
            count = invalidRollupRows;
            invalidRollupRows = 0;
        }
        LOG.warning("WatchTower skipped " + count + " chart summary rows with no valid time.");
    }

    /** Rollup rows dropped because the queue was full. Shown on the jobs health line. */
    public long droppedRollups() {
        return droppedRollups.get();
    }

    /** Lowers the rollup queue cap; tests reach this through the storage test hooks. */
    void setRollupQueueCap(int cap) {
        rollupQueueCap = Math.max(1, cap);
    }

    public List<JsonObject> queuedRollups() {
        synchronized (rollupLock) {
            return rollupQueue.stream().map(JsonObject::deepCopy).toList();
        }
    }

    public void enqueueLive(int series, long epochSec, double value) {
        LiveKey key = new LiveKey(series, epochSec);
        synchronized (bufferLock) {
            LiveSample existing = buffer.get(key);
            if (existing != null) {
                existing.value = value;
                return;
            }
            putNewSampleLocked(series, epochSec, value);
        }
    }

    public long droppedPoints() {
        return droppedPoints.get();
    }

    void flushNow() {
        if (ServerThread.isCurrent()) {
            throw new IllegalStateException("Server thread must not run storage SQL");
        }
        flushOneCycle();
    }

    void pauseJobs() {
        paused = true;
    }

    void resumeJobs() {
        paused = false;
        wake();
    }

    void wake() {
        synchronized (wakeLock) {
            wakeLock.notifyAll();
        }
    }

    void failNextWrite() {
        failNextWrite = true;
    }

    /** Makes the next {@link #writeBatch} throw once. Tests only. */
    void throwOnceInWriteBatch() {
        throwOnceInWriteBatch = true;
    }

    /** Makes the next {@link #writeRollups} throw once. Tests only. */
    void throwOnceInWriteRollups() {
        throwOnceInWriteRollups = true;
    }

    /** Makes the next {@link #writeRollups} throw {@code t} once, even an Error. Tests only. */
    void throwOnceInWriteRollups(Throwable t) {
        throwOnceInWriteRollupsWith = t;
    }

    /** Makes the rollup row at {@code index} in the next batch throw a RuntimeException. Tests only. */
    void throwOnRollupRow(int index) {
        throwOnRollupRowIndex = index;
    }

    /** Rows read and rewritten in one thinning transaction. */
    static final int THIN_CHUNK_ROWS = 10_000;
    /** Seconds on the writer clock to wait after a failed thinning chunk. */
    static final long THIN_BACKOFF_SEC = 600L;
    /** Called with the row count after each thinning chunk commits. Set by tests only. */
    volatile java.util.function.IntConsumer thinChunkObserver;
    /** Asked once per thinning chunk; true makes that chunk fail. Set by tests only. */
    volatile java.util.function.BooleanSupplier thinFault;
    private long thinBackoffUntilSec = Long.MIN_VALUE;
    private long thinSeriesCursor = Long.MIN_VALUE;
    /** Series the cursor belongs to; a different series starts fresh. */
    private int thinCursorSeries = -1;

    long busyAgeMs() {
        long since = busySinceNanos;
        return since == 0 ? 0 : (System.nanoTime() - since) / 1_000_000L;
    }

    public void useClock(LongSupplier epochSec) {
        clock = epochSec;
    }

    public void configureWindows(int rawHours, int retentionHours, int rollupRetentionDays) {
        this.rawHours = rawHours;
        this.retentionHours = retentionHours;
        this.rollupRetentionDays = rollupRetentionDays;
    }

    void thinNow(long nowSec, int rawHours, int retentionHours, int rollupRetentionDays) {
        if (ServerThread.isCurrent()) {
            throw new IllegalStateException("Server thread must not run storage SQL");
        }
        try {
            runThinPass(nowSec, rawHours, retentionHours, rollupRetentionDays, true);
        } catch (SQLException e) {
            throw new IllegalStateException("thinNow failed", e);
        }
    }

    public int flushCount() {
        return flushCount;
    }

    /** Holds the next flush after the live buffer is drained, before SQL. Tests only. */
    void armPauseAfterBatchDrain() {
        synchronized (batchDrainLock) {
            pauseAfterBatchDrain = true;
            batchDrainedAwaitingResume = false;
        }
    }

    /** Blocks until a flush has drained the buffer and is waiting to write. Tests only. */
    void awaitBatchDrained() throws InterruptedException {
        synchronized (batchDrainLock) {
            while (!batchDrainedAwaitingResume) {
                batchDrainLock.wait();
            }
        }
    }

    /** Lets a paused flush finish its write cycle. Tests only. */
    void resumeBatchWrite() {
        synchronized (batchDrainLock) {
            pauseAfterBatchDrain = false;
            batchDrainedAwaitingResume = false;
            batchDrainLock.notifyAll();
        }
    }

    /**
     * Drains queued work on the writer thread, then writes the clean stop marker and checkpoints.
     * Joins the writer thread before returning. Does not close the connection.
     */
    public boolean finish(long timeoutMs) {
        if (writerThread == null) {
            return writeCleanStopMarker();
        }
        try {
            return finishWithWriter(timeoutMs);
        } finally {
            stopWatchdog();
        }
    }

    private boolean finishWithWriter(long timeoutMs) {
        shutdownAborted = false;
        running = false;
        wake();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!writerThread.isAlive()) {
                return cleanStopWritten;
            }
            long wait = Math.min(50L, deadline - System.currentTimeMillis());
            if (wait <= 0) {
                break;
            }
            try {
                writerThread.join(wait);
            } catch (InterruptedException ignored) {
                // keep waiting until the deadline or the writer exits
            }
        }
        if (!writerThread.isAlive()) {
            return cleanStopWritten;
        }
        shutdownAborted = true;
        paused = false;
        wake();
        LOG.warning(FINISH_TIMEOUT_LOG);
        drainJobsAsStopped(new IllegalStateException("stop aborted"));
        joinWriterUntilDead();
        return false;
    }

    private void joinWriterUntilDead() {
        try {
            writerThread.join(STUCK_JOIN_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (writerThread.isAlive()) {
            LOG.warning(STUCK_WRITER_LOG);
        }
    }

    /** Test seam for {@link #finish(long)} with a short timeout. */
    boolean finishWithin(long timeoutMs) {
        return finish(timeoutMs);
    }

    /** Tests only: whether the background writer thread is still running. */
    boolean writerThreadAlive() {
        return writerThread != null && writerThread.isAlive();
    }

    /** Called from {@link SqliteEngine#releaseAfterWriter(boolean)} after {@link #finish(long)}. */
    void closeReadPoolAfterFinish() {
        if (readPool != null) {
            readPool.close();
            readPool = null;
        }
    }

    /** Stops the background thread and closes the write connection. Tests only. */
    void closeAndWait() throws SQLException, InterruptedException {
        paused = false;
        shutdownAborted = false;
        running = false;
        stopWatchdog();
        wake();
        if (writerThread != null) {
            writerThread.join(10_000);
        }
        closeReadPoolAfterFinish();
        connection.close();
    }

    private boolean writeCleanStopMarker() {
        if (shutdownAborted || failure.get() != null) {
            return false;
        }
        try {
            SqliteLiveDao.putMeta(connection, "clean_stop", "1");
            SqliteLiveDao.putMeta(connection, "last_clean_stop_at", Instant.now().toString());
            try (Statement s = connection.createStatement();
                 ResultSet rs = s.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                if (rs.next() && rs.getInt(1) != 0) {
                    LOG.warning("The watchtower.db checkpoint did not complete (database busy)");
                }
            }
            cleanStopWritten = true;
            return true;
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not write the clean stop marker to watchtower.db", e);
            return false;
        }
    }

    private boolean hasQueuedWork() {
        synchronized (bufferLock) {
            if (!buffer.isEmpty()) {
                return true;
            }
        }
        synchronized (rollupLock) {
            return !rollupQueue.isEmpty();
        }
    }

    private void writerLoop() {
        try {
            while (true) {
                if (shutdownAborted) {
                    break;
                }
                if (failure.get() != null) {
                    return;
                }
                while (paused && running) {
                    if (shutdownAborted || failure.get() != null) {
                        return;
                    }
                    sleepBriefly();
                }
                if (shutdownAborted) {
                    break;
                }
                if (!running && paused) {
                    if (shutdownAborted) {
                        break;
                    }
                    sleepBriefly();
                    if (!hasQueuedWork() && jobQueue.isEmpty() && !flushInProgress) {
                        break;
                    }
                    continue;
                }
                if (!running && !hasQueuedWork() && jobQueue.isEmpty() && !flushInProgress) {
                    break;
                }
                if (shutdownAborted) {
                    break;
                }
                processJobQueue();
                flushOneCycle();
                if (failure.get() != null) {
                    return;
                }
                if (running) {
                    synchronized (wakeLock) {
                        try {
                            // Re-check under the lock: a job queued during the cycle already notified nobody.
                            if (running && jobQueue.isEmpty()) {
                                wakeLock.wait(FLUSH_WAIT_MS);
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
            if (!shutdownAborted && failure.get() == null && !hasQueuedWork() && jobQueue.isEmpty()) {
                writeCleanStopMarker();
            }
        } catch (Throwable t) {
            LOG.log(Level.WARNING, "Storage writer stopped with an error", t);
            fail(t);
        }
    }

    private static void sleepBriefly() {
        try {
            Thread.sleep(10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void flushOneCycle() {
        if (shutdownAborted || failure.get() != null) {
            return;
        }
        long previous = busySinceNanos;
        busySinceNanos = System.nanoTime();
        try {
            flushCycleBody();
        } finally {
            flushInProgress = false;
            busySinceNanos = previous;
        }
    }

    private void flushCycleBody() {
        processJobQueue();
        if (failure.get() != null) {
            return;
        }
        flushInProgress = true;
        List<LiveSample> batch;
        synchronized (bufferLock) {
            batch = buffer.isEmpty() ? List.of() : drainBufferLocked();
        }
        List<JsonObject> rollups;
        synchronized (rollupLock) {
            rollups = rollupQueue.isEmpty() ? List.of() : new ArrayList<>(rollupQueue);
            rollupQueue.clear();
        }

        if (batch.isEmpty() && rollups.isEmpty()) {
            flushCount++;
            maybeLogDropWarning();
            maybeRunThinMaintenance();
            return;
        }

        awaitBatchDrainPauseIfArmed();

        if (!batch.isEmpty()) {
            if (failNextWrite) {
                failNextWrite = false;
                requeueIfAbsent(batch);
            } else {
                try {
                    writeBatch(batch);
                } catch (SQLException e) {
                    requeueIfAbsent(batch);
                    maybeLogSaveFailureWarning();
                }
            }
        }

        if (failure.get() != null) {
            return;
        }
        if (!rollups.isEmpty()) {
            try {
                writeRollups(rollups);
            } catch (SQLException e) {
                synchronized (rollupLock) {
                    rollupQueue.addAll(0, rollups);
                    while (rollupQueue.size() > rollupQueueCap) {
                        rollupQueue.remove(0);
                        droppedRollups.incrementAndGet();
                    }
                }
                maybeLogSaveFailureWarning();
            }
        }

        flushCount++;
        maybeLogDropWarning();
        if (failure.get() != null) {
            return;
        }
        maybeRunThinMaintenance();
    }

    private void maybeRunThinMaintenance() {
        long nowSec = clock.getAsLong();
        if (lastThinPassCompletedSec == Long.MIN_VALUE) {
            lastThinPassCompletedSec = nowSec;
            return;
        }
        if (nowSec < thinBackoffUntilSec) {
            return;
        }
        if (thinPassInProgress) {
            try {
                runNextThinPassStep();
            } catch (SQLException | RuntimeException e) {
                thinBackoffUntilSec = nowSec + THIN_BACKOFF_SEC;
                LOG.log(Level.WARNING, "Chart thinning failed. It will try again after the backoff of " + THIN_BACKOFF_SEC + " seconds.", e);
            }
            return;
        }
        if (nowSec - lastThinPassCompletedSec < THIN_INTERVAL_SEC) {
            return;
        }
        try {
            beginThinPass(nowSec);
            runNextThinPassStep();
        } catch (SQLException | RuntimeException e) {
            thinBackoffUntilSec = nowSec + THIN_BACKOFF_SEC;
            LOG.log(Level.WARNING, "Chart thinning failed. It will try again after the backoff of " + THIN_BACKOFF_SEC + " seconds.", e);
        }
    }

    private void beginThinPass(long nowSec) throws SQLException {
        thinPassNowSec = nowSec;
        thinPassSeries = SqliteLiveDao.distinctSeries(connection);
        thinPassNextIndex = 0;
        thinPassInProgress = true;
    }

    private void runNextThinPassStep() throws SQLException {
        if (!thinPassInProgress) {
            return;
        }
        if (thinPassNextIndex < thinPassSeries.size()) {
            thinOneSeries(
                    thinPassSeries.get(thinPassNextIndex),
                    thinPassNowSec,
                    rawHours,
                    retentionHours);
            thinPassNextIndex++;
        }
        if (thinPassNextIndex >= thinPassSeries.size()) {
            deleteRollupsOlderThan(thinPassNowSec, rollupRetentionDays);
            thinPassInProgress = false;
            lastThinPassCompletedSec = thinPassNowSec;
            thinPassSeries = List.of();
        }
    }

    private void runThinPass(
            long nowSec, int rawHours, int retentionHours, int rollupRetentionDays, boolean allSeries)
            throws SQLException {
        List<Integer> seriesIds = SqliteLiveDao.distinctSeries(connection);
        if (seriesIds.isEmpty()) {
            deleteRollupsOlderThan(nowSec, rollupRetentionDays);
            return;
        }
        if (allSeries) {
            for (int series : seriesIds) {
                thinOneSeries(series, nowSec, rawHours, retentionHours);
            }
            deleteRollupsOlderThan(nowSec, rollupRetentionDays);
        }
    }

    /**
     * Thins one series a chunk at a time. Each chunk is its own transaction and its own busy-clock
     * window, and ends on a 300 s boundary so no bucket is split between chunks. A failed chunk
     * leaves the cursor in place; the next attempt resumes there.
     */
    private void thinOneSeries(int series, long nowSec, int rawHours, int retentionHours) throws SQLException {
        if (thinSeriesCursor == Long.MIN_VALUE || thinCursorSeries != series) {
            if (retentionHours > 0) {
                long retentionCutoff = nowSec - (long) retentionHours * 3600L;
                SqliteLiveDao.deletePointsOlderThan(connection, series, retentionCutoff);
            }
            thinSeriesCursor = 0L;
            thinCursorSeries = series;
        }
        while (true) {
            long previous = busySinceNanos;
            busySinceNanos = System.nanoTime();
            try {
                if (thinOneChunk(series, nowSec, rawHours)) {
                    break;
                }
            } finally {
                busySinceNanos = previous == 0 ? 0 : System.nanoTime();
            }
        }
        thinSeriesCursor = Long.MIN_VALUE;
    }

    /** Returns true when the series has no rows left past the cursor. */
    private boolean thinOneChunk(int series, long nowSec, int rawHours) throws SQLException {
        java.util.function.BooleanSupplier fault = thinFault;
        if (fault != null && fault.getAsBoolean()) {
            throw new SQLException("injected thinning fault");
        }
        List<SqliteLiveDao.LivePointRow> loaded =
                SqliteLiveDao.pointsFrom(connection, series, thinSeriesCursor, THIN_CHUNK_ROWS);
        if (loaded.isEmpty()) {
            return true;
        }
        boolean last = loaded.size() < THIN_CHUNK_ROWS;
        long end = Long.MAX_VALUE;
        if (!last) {
            long boundary = (loaded.get(loaded.size() - 1).epochSec() / 300L) * 300L;
            if (boundary > loaded.get(0).epochSec()) {
                end = boundary;
                int keep = 0;
                while (keep < loaded.size() && loaded.get(keep).epochSec() < boundary) {
                    keep++;
                }
                loaded = loaded.subList(0, keep);
            } else {
                // Every row in this chunk sits in one 300 s bucket, so no boundary exists to cut on.
                // Cutting just past the last row is the only way to make progress. A bucket spanning
                // more than one chunk is not expected, since a chunk holds far more than 300 rows.
                end = loaded.get(loaded.size() - 1).epochSec() + 1;
            }
        }
        List<LiveSeriesRetention.Point> input = new ArrayList<>(loaded.size());
        for (SqliteLiveDao.LivePointRow row : loaded) {
            input.add(new LiveSeriesRetention.Point(row.epochSec(), row.value()));
        }
        List<LiveSeriesRetention.Point> thinned = LiveSeriesRetention.downsample(input, nowSec, rawHours);
        List<SqliteLiveDao.LivePointRow> replacement = new ArrayList<>(thinned.size());
        for (LiveSeriesRetention.Point p : thinned) {
            replacement.add(new SqliteLiveDao.LivePointRow(p.epochSec(), p.value()));
        }
        int rowsRead = loaded.size();
        connection.setAutoCommit(false);
        try {
            SqliteLiveDao.deletePointsInRange(connection, series, thinSeriesCursor, end);
            for (int i = 0; i < replacement.size(); i += THIN_BATCH) {
                int stop = Math.min(i + THIN_BATCH, replacement.size());
                SqliteLiveDao.insertPoints(connection, series, replacement, i, stop);
            }
            connection.commit();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
        java.util.function.IntConsumer observer = thinChunkObserver;
        if (observer != null) {
            observer.accept(rowsRead);
        }
        if (last) {
            return true;
        }
        thinSeriesCursor = end;
        return false;
    }

    private void deleteRollupsOlderThan(long nowSec, int rollupRetentionDays) throws SQLException {
        if (rollupRetentionDays <= 0) {
            return;
        }
        long cutoff = nowSec - (long) rollupRetentionDays * 86400L;
        connection.setAutoCommit(false);
        try {
            SqliteRollupDao.deleteOlderThan(connection, cutoff);
            connection.commit();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private List<LiveSample> drainBufferLocked() {
        List<LiveSample> batch = new ArrayList<>(buffer.size());
        for (LiveSample s : buffer.values()) {
            batch.add(new LiveSample(s.series, s.epochSec, s.value));
        }
        buffer.clear();
        return batch;
    }

    private void requeueIfAbsent(List<LiveSample> batch) {
        synchronized (bufferLock) {
            List<LiveSample> stale = new ArrayList<>();
            for (LiveSample s : batch) {
                LiveKey key = new LiveKey(s.series, s.epochSec);
                if (!buffer.containsKey(key)) {
                    stale.add(s);
                }
            }
            List<LiveSample> duringWrite = new ArrayList<>(buffer.size());
            for (LiveSample s : buffer.values()) {
                duringWrite.add(new LiveSample(s.series, s.epochSec, s.value));
            }
            if (stale.isEmpty() && duringWrite.isEmpty()) {
                return;
            }
            int room = BUFFER_CAP - duringWrite.size();
            if (stale.size() > room) {
                int dropStale = stale.size() - room;
                droppedPoints.addAndGet(dropStale);
                stale = new ArrayList<>(stale.subList(dropStale, stale.size()));
            }
            buffer.clear();
            for (LiveSample s : stale) {
                buffer.put(new LiveKey(s.series, s.epochSec), new LiveSample(s.series, s.epochSec, s.value));
            }
            for (LiveSample s : duringWrite) {
                buffer.put(new LiveKey(s.series, s.epochSec), new LiveSample(s.series, s.epochSec, s.value));
            }
        }
    }

    private void putNewSampleLocked(int series, long epochSec, double value) {
        while (buffer.size() >= BUFFER_CAP) {
            Iterator<Map.Entry<LiveKey, LiveSample>> it = buffer.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
            droppedPoints.incrementAndGet();
        }
        buffer.put(new LiveKey(series, epochSec), new LiveSample(series, epochSec, value));
    }

    private void awaitBatchDrainPauseIfArmed() {
        if (!pauseAfterBatchDrain) {
            return;
        }
        synchronized (batchDrainLock) {
            batchDrainedAwaitingResume = true;
            batchDrainLock.notifyAll();
            while (pauseAfterBatchDrain) {
                try {
                    batchDrainLock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void writeRollups(List<JsonObject> rows) throws SQLException {
        Throwable injected = throwOnceInWriteRollupsWith;
        if (injected != null) {
            throwOnceInWriteRollupsWith = null;
            if (injected instanceof Error error) {
                throw error;
            }
            if (injected instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new SQLException(injected);
        }
        if (throwOnceInWriteRollups) {
            throwOnceInWriteRollups = false;
            throw new SQLException("write rollups failed for test");
        }
        connection.setAutoCommit(false);
        try {
            int index = 0;
            for (JsonObject row : rows) {
                try {
                    if (index == throwOnRollupRowIndex) {
                        throwOnRollupRowIndex = -1;
                        throw new IllegalStateException("rollup row failed for test");
                    }
                    SqliteRollupDao.insert(connection, row);
                } catch (RuntimeException e) {
                    LOG.log(Level.FINE, "Skipped a chart summary row at " + row.get("ts"), e);
                }
                index++;
            }
            connection.commit();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private void writeBatch(List<LiveSample> points) throws SQLException {
        if (points.isEmpty()) {
            return;
        }
        if (throwOnceInWriteBatch) {
            throwOnceInWriteBatch = false;
            throw new SQLException("write batch failed for test");
        }
        long batchStartSec = clock.getAsLong();
        int inBatch = 0;
        boolean inTxn = false;
        try {
            for (LiveSample s : points) {
                if (!inTxn) {
                    connection.setAutoCommit(false);
                    inTxn = true;
                }
                SqliteLiveDao.upsert(connection, s.series, s.epochSec, s.value);
                inBatch++;
                long nowSec = clock.getAsLong();
                if (inBatch >= BATCH_MAX_POINTS || nowSec - batchStartSec >= BATCH_MAX_SEC) {
                    connection.commit();
                    connection.setAutoCommit(true);
                    inTxn = false;
                    inBatch = 0;
                    batchStartSec = nowSec;
                }
            }
            if (inTxn) {
                connection.commit();
                connection.setAutoCommit(true);
            }
            writeLiveMetaAfterBatch();
        } catch (SQLException e) {
            if (inTxn) {
                try {
                    connection.rollback();
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
            }
            throw e;
        }
    }

    private void writeLiveMetaAfterBatch() throws SQLException {
        SqliteLiveDao.putMetaIfAbsent(connection, "series_map", LiveSeriesCodes.seriesMapJson().toString());
        Supplier<String> supplier = liveLatestSupplier;
        if (supplier != null) {
            String latest = supplier.get();
            if (latest != null) {
                SqliteLiveDao.putMeta(connection, "live_latest", latest);
            }
        }
    }

    private void maybeLogDropWarning() {
        long dropped = droppedPoints.get();
        if (dropped <= lastWarnedDropped) {
            return;
        }
        long nowSec = clock.getAsLong();
        if (lastWarnEpochSec != Long.MIN_VALUE && nowSec - lastWarnEpochSec < 60) {
            return;
        }
        LOG.warning(DROP_WARNING_PREFIX + dropped + ".");
        lastWarnedDropped = dropped;
        lastWarnEpochSec = nowSec;
    }

    private void maybeLogSaveFailureWarning() {
        long nowSec = clock.getAsLong();
        if (lastSaveFailureWarnEpochSec != Long.MIN_VALUE && nowSec - lastSaveFailureWarnEpochSec < 60) {
            return;
        }
        LOG.warning(SAVE_FAILURE_WARNING);
        lastSaveFailureWarnEpochSec = nowSec;
    }

    private static final class LiveKey {
        final int series;
        final long epochSec;

        LiveKey(int series, long epochSec) {
            this.series = series;
            this.epochSec = epochSec;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof LiveKey other)) {
                return false;
            }
            return series == other.series && epochSec == other.epochSec;
        }

        @Override
        public int hashCode() {
            return 31 * series + Long.hashCode(epochSec);
        }
    }

    private static final class LiveSample {
        final int series;
        final long epochSec;
        double value;

        LiveSample(int series, long epochSec, double value) {
            this.series = series;
            this.epochSec = epochSec;
            this.value = value;
        }
    }
}
