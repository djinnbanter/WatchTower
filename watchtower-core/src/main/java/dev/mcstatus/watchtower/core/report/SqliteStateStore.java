package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.storage.SqliteRecordCommit;
import dev.mcstatus.watchtower.core.storage.SqliteStateDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.WriterJob;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps the state document in the {@code state_sections} table of {@code watchtower.db}. Reads come from memory and
 * never run SQL. A write diffs the new document against memory on the storage writer thread and commits only the
 * changed top-level keys in one transaction; memory changes only when that transaction commits.
 */
public final class SqliteStateStore implements StateStore, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final Logger LOG = Logger.getLogger(SqliteStateStore.class.getName());
    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;

    private final SqliteWriter writer;

    /** Replaced whole by a writer job after a commit and never edited, so reads need no lock. */
    private volatile JsonObject memory = new JsonObject();
    private volatile boolean closed;

    private SqliteStateStore(SqliteWriter writer) {
        this.writer = writer;
    }

    /** Loads the table on the writer, then serves reads from memory. Fails if the load fails. */
    public static SqliteStateStore open(SqliteWriter writer) throws IOException {
        Objects.requireNonNull(writer, "writer");
        SqliteStateStore store = new SqliteStateStore(writer);
        SqliteStateDao.Load loaded;
        try {
            WriterJob<SqliteStateDao.Load> job = writer.submitJob(
                    () -> SqliteStateDao.load(writer.connectionOnWriter()));
            loaded = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (RuntimeException e) {
            throw new IOException("could not load the state from the database", e);
        }
        for (String name : loaded.unreadable()) {
            LOG.log(Level.WARNING,
                    "WatchTower could not read the saved {0} record and left it out. It is still in the database.",
                    "state section " + name);
        }
        store.memory = loaded.document();
        return store;
    }

    @Override
    public JsonObject read() {
        return memory.deepCopy();
    }

    @Override
    public void write(JsonObject state) throws IOException {
        Objects.requireNonNull(state, "state");
        if (closed) {
            throw new IOException("storage is closed");
        }
        if (state.has(SqliteStateDao.KEY_ORDER)) {
            throw new IOException("state key " + SqliteStateDao.KEY_ORDER + " is reserved");
        }
        // Member text comes from JsonElement.toString, as StateFile writes it, so null members are kept.
        JsonObject after = JsonParser.parseString(state.toString()).getAsJsonObject();
        String nowIso = Instant.now().toString();
        try {
            // The diff runs on the writer: a save that timed out may still commit, and jobs run one at a time.
            SqliteRecordCommit.commit(writer, "state", () -> {
                JsonObject before = memory;
                List<String> upserts = new ArrayList<>();
                List<String> deletes = new ArrayList<>();
                for (Map.Entry<String, JsonElement> e : after.entrySet()) {
                    JsonElement old = before.get(e.getKey());
                    if (old == null || !old.toString().equals(e.getValue().toString())) {
                        upserts.add(e.getKey());
                    }
                }
                for (String key : before.keySet()) {
                    if (!after.has(key)) {
                        deletes.add(key);
                    }
                }
                boolean orderChanged = !new ArrayList<>(before.keySet()).equals(new ArrayList<>(after.keySet()));
                if (upserts.isEmpty() && deletes.isEmpty() && !orderChanged) {
                    return null;
                }
                try {
                    SqliteStateDao.apply(writer.connectionOnWriter(), upserts, deletes, after, orderChanged, nowIso);
                } catch (Exception e) {
                    throw new IOException("state save failed", e);
                }
                memory = after;
                return null;
            });
        } catch (RuntimeException e) {
            throw new IOException("state save failed", e);
        }
    }

    /** A copy of what reads return now. Nothing is written. */
    public InMemoryStateStore toMemory() {
        return InMemoryStateStore.seeded(memory);
    }

    @Override
    public void flush() {
    }

    /** Later writes throw; reads keep serving memory so a late reader still sees the last committed state. */
    @Override
    public void close() {
        closed = true;
    }
}
