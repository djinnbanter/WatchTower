package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.storage.SqliteOpsDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageBusyException;
import dev.mcstatus.watchtower.core.storage.WriterJob;
import dev.mcstatus.watchtower.core.util.ServerThread;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps the ops document in {@code watchtower.db}. Reads come from memory and never run SQL. A save diffs the
 * new document against memory and writes the difference as one transaction on the storage writer thread; memory
 * changes only when that transaction commits.
 */
public final class SqliteOpsStore implements OpsStore, CounterSwitchable, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final Logger LOG = Logger.getLogger(SqliteOpsStore.class.getName());
    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;

    private final Shared shared;
    private final boolean sequenced;

    private SqliteOpsStore(Shared shared, boolean sequenced) {
        this.shared = shared;
        this.sequenced = sequenced;
    }

    /** Loads the document on the writer, then serves reads from memory. A failed load starts empty. */
    public static SqliteOpsStore open(SqliteWriter writer, Path statePath) throws IOException {
        Shared shared = new Shared(writer, statePath);
        try {
            WriterJob<Loaded> job = writer.submitJob(() -> {
                var connection = writer.connectionOnWriter();
                return new Loaded(SqliteOpsDao.load(connection), SqliteOpsDao.hasOpsRows(connection));
            });
            Loaded result = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
            SqliteOpsDao.OpsLoad loaded = result.load();
            for (String name : loaded.unreadable()) {
                LOG.log(Level.WARNING,
                        "WatchTower could not read the saved {0} section and left it out. It is still in the database.",
                        name);
            }
            if (result.hasRows()) {
                shared.memory = loaded.document();
                shared.baseline = loaded.document();
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "WatchTower could not load the ops data from the database. Starting empty.", e);
        }
        return new SqliteOpsStore(shared, statePath != null);
    }

    @Override
    public Path statePath() {
        return shared.statePath;
    }

    /** A view on the same document, lock and writer whose saves have no counter. */
    @Override
    public OpsStore withoutCounter() {
        return new SqliteOpsStore(shared, false);
    }

    /** A copy of the document in memory that keeps counting through the state document. Nothing is written. */
    public InMemoryOpsStore toMemory() {
        synchronized (shared.lock) {
            return InMemoryOpsStore.seeded(shared.memory.deepCopy(), shared.statePath);
        }
    }

    private record Loaded(SqliteOpsDao.OpsLoad load, boolean hasRows) {
    }

    /** Throws so a test can fail the job the way a SQL error would. */
    @FunctionalInterface
    public interface Hook {
        void run() throws Exception;
    }

    public void setSubmitTimeoutMs(long timeoutMs) {
        shared.submitTimeoutMs = timeoutMs;
    }

    void setStartedGraceMsForTest(long graceMs) {
        shared.startedGraceMs = graceMs;
    }

    /** Runs on the writer thread at the start of each save job, before the transaction. */
    public void setBeforeApplyForTest(Hook hook) {
        shared.beforeApply = hook;
    }

    @Override
    public JsonObject readDocument() {
        return shared.memory.deepCopy();
    }

    @Override
    public JsonElement readSection(String section) {
        JsonElement found = shared.memory.get(section);
        return found == null ? null : found.deepCopy();
    }

    @Override
    public JsonObject save(OpsChange change) throws IOException {
        Shared s = shared;
        synchronized (s.lock) {
            if (s.closed) {
                throw new IOException("storage is closed");
            }
            warnOnServerThread(s);
            s.awaitLastJob();
            JsonObject working = s.memory.deepCopy();
            Save save = new Save(working);
            change.apply(save);
            if (save.skipped) {
                return working;
            }
            JsonObject normalised = JsonParser.parseString(JsonOpsStore.GSON.toJson(working)).getAsJsonObject();
            OpsDiff.OpsChangeSet changes = OpsDiff.between(s.baseline, normalised);
            boolean untouchedEmpty = s.baseline.size() == 0 && normalised.equals(OpsCacheReader.empty());
            if (changes.isEmpty() || untouchedEmpty) {
                return working;
            }
            String nowIso = Instant.now().toString();
            WriterJob<Void> job = s.writer.submitJob(() -> {
                Hook hook = s.beforeApply;
                if (hook != null) {
                    hook.run();
                }
                SqliteOpsDao.apply(s.writer.connectionOnWriter(), changes, normalised, nowIso);
                s.baseline = normalised;
                s.memory = normalised;
                return null;
            });
            s.lastJob = job;
            try {
                job.await(s.submitTimeoutMs, s.startedGraceMs);
            } catch (RuntimeException e) {
                throw new IOException("ops save failed", e);
            }
            return working;
        }
    }

    @Override
    public void flush() throws IOException {
        shared.awaitLastJob();
    }

    @Override
    public void close() {
        synchronized (shared.lock) {
            shared.closed = true;
        }
    }

    private static void warnOnServerThread(Shared s) {
        if (ServerThread.isCurrent() && !ServerThreadSaves.allowed()
                && s.serverThreadWarned.compareAndSet(false, true)) {
            LOG.log(Level.WARNING, "An ops save ran on the server thread. It waits for the database writer there.",
                    new IllegalStateException("ops save on the server thread"));
        }
    }

    private static final class Shared {
        final SqliteWriter writer;
        final Path statePath;
        final Object lock = new Object();
        final AtomicBoolean serverThreadWarned = new AtomicBoolean();
        /** Replaced whole by the writer job after a commit and never edited, so reads need no lock. */
        volatile JsonObject memory = OpsCacheReader.empty();
        /** What the database holds: empty until the first committed save on an empty database. */
        volatile JsonObject baseline = new JsonObject();
        volatile long submitTimeoutMs;
        volatile long startedGraceMs = STARTED_GRACE_MS;
        volatile Hook beforeApply;
        volatile WriterJob<Void> lastJob;
        boolean closed;

        Shared(SqliteWriter writer, Path statePath) {
            this.writer = writer;
            this.statePath = statePath;
            this.submitTimeoutMs = writer.submitTimeoutMs();
        }

        /** A job that missed its timeout may still commit; the next save must see that before it copies memory. */
        void awaitLastJob() throws IOException {
            WriterJob<Void> job = lastJob;
            if (job == null || job.done().isDone()) {
                return;
            }
            try {
                job.done().get(submitTimeoutMs + startedGraceMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new StorageBusyException();
            } catch (ExecutionException e) {
                // That save already reported its own failure; memory is unchanged.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted waiting for the ops writer", e);
            }
        }
    }

    private final class Save implements OpsSave {
        private final JsonObject document;
        private boolean bumped;
        private boolean skipped;

        Save(JsonObject document) {
            this.document = document;
        }

        @Override
        public JsonObject document() {
            return document;
        }

        @Override
        public boolean sequenced() {
            return sequenced && shared.statePath != null;
        }

        @Override
        public int bumpSeq() throws IOException {
            if (!sequenced()) {
                throw new IllegalStateException("bumpSeq on a store without a counter");
            }
            if (bumped) {
                throw new IllegalStateException("bumpSeq called twice in one save");
            }
            if (skipped) {
                throw new IllegalStateException("bumpSeq after skipWrite");
            }
            int next = StateManager.incrementOpsCacheSeq(shared.statePath);
            bumped = true;
            return next;
        }

        @Override
        public void skipWrite() {
            if (bumped) {
                throw new IllegalStateException("skipWrite after bumpSeq");
            }
            skipped = true;
        }
    }
}
