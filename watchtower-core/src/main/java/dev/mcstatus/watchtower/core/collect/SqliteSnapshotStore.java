package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.storage.SqliteRecordCommit;
import dev.mcstatus.watchtower.core.storage.SqliteSnapshotDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.WriterJob;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Keeps {@code snapshot} and {@code platform} in the {@code system_snapshots} table of {@code watchtower.db}.
 * Reads come from memory and never run SQL. A save commits on the storage writer thread; memory changes only
 * after that commit.
 */
public final class SqliteSnapshotStore implements SnapshotStore, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(SqliteSnapshotStore.class.getName());

    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;

    private record Entry(String text, long savedAtMs) {
    }

    private final SqliteWriter writer;
    private final LongSupplier clock;
    private final Object lock = new Object();
    private final Map<String, Entry> byName = new HashMap<>();
    private volatile boolean closed;

    private SqliteSnapshotStore(SqliteWriter writer, LongSupplier clock) {
        this.writer = writer;
        this.clock = clock;
    }

    /** Loads the table on the writer, then serves reads from memory. Fails if the load fails. */
    public static SqliteSnapshotStore open(SqliteWriter writer) throws IOException {
        return open(writer, System::currentTimeMillis);
    }

    /** The clock stamps the commit time used when a document has no {@code polled_at}; tests inject one. */
    static SqliteSnapshotStore open(SqliteWriter writer, LongSupplier clock) throws IOException {
        Objects.requireNonNull(writer, "writer");
        SqliteSnapshotStore store = new SqliteSnapshotStore(writer, clock);
        List<SqliteSnapshotDao.Row> rows;
        try {
            WriterJob<List<SqliteSnapshotDao.Row>> job = writer.submitJob(
                    () -> SqliteSnapshotDao.load(writer.connectionOnWriter()));
            rows = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (RuntimeException e) {
            throw new IOException("could not load the snapshots from the database", e);
        }
        for (SqliteSnapshotDao.Row row : rows) {
            if (isKnown(row.name())) {
                store.byName.put(row.name(), new Entry(row.payload(), parseMs(row.updatedAt())));
            } else {
                LOG.warning("WatchTower left out a saved snapshot named \"" + row.name()
                        + "\" because it does not know that name. It is still in the database.");
            }
        }
        return store;
    }

    @Override
    public void write(String name, String text) throws IOException {
        requireKnownName(name);
        Objects.requireNonNull(text, "text");
        requireOpen();
        try {
            SqliteRecordCommit.commit(writer, "snapshot", () -> {
                long committed = clock.getAsLong();
                String polledAt = polledAt(text, committed);
                String updatedAt = polledAt != null ? polledAt : Instant.ofEpochMilli(committed).toString();
                try {
                    SqliteSnapshotDao.save(writer.connectionOnWriter(), name, updatedAt, text);
                } catch (Exception e) {
                    throw new IOException("snapshot save failed", e);
                }
                synchronized (lock) {
                    byName.put(name, new Entry(text, committed));
                }
                return null;
            });
        } catch (RuntimeException e) {
            throw new IOException("snapshot save failed", e);
        }
    }

    @Override
    public String read(String name) {
        requireKnownName(name);
        synchronized (lock) {
            Entry entry = byName.get(name);
            return entry != null ? entry.text() : null;
        }
    }

    /**
     * The commit time of this run's last save. After a reboot it is the stored {@code polled_at}, which sits
     * within a second of the write.
     */
    @Override
    public long savedAtMs(String name) {
        requireKnownName(name);
        synchronized (lock) {
            Entry entry = byName.get(name);
            return entry != null ? entry.savedAtMs() : -1L;
        }
    }

    /** A copy of what reads return now, with each name's saved time. Nothing is written. */
    public InMemorySnapshotStore toMemory() {
        Map<String, String> texts = new HashMap<>();
        Map<String, Long> savedAt = new HashMap<>();
        synchronized (lock) {
            for (Map.Entry<String, Entry> e : byName.entrySet()) {
                texts.put(e.getKey(), e.getValue().text());
                savedAt.put(e.getKey(), e.getValue().savedAtMs());
            }
        }
        return InMemorySnapshotStore.seeded(texts, savedAt);
    }

    @Override
    public void flush() {
    }

    /** Later saves throw; reads keep serving memory. */
    @Override
    public void close() {
        closed = true;
    }

    /** A polled_at more than 2 s after the commit is clock skew; it must not become a future saved time. */
    private static String polledAt(String text, long committedMs) {
        try {
            JsonElement root = JsonParser.parseString(text);
            if (root.isJsonObject()) {
                JsonObject o = root.getAsJsonObject();
                JsonElement polled = o.get("polled_at");
                if (polled != null && polled.isJsonPrimitive() && polled.getAsJsonPrimitive().isString()) {
                    String value = polled.getAsString();
                    if (Instant.parse(value).toEpochMilli() > committedMs + 2_000L) {
                        return null;
                    }
                    return value;
                }
            }
        } catch (RuntimeException ignored) {
            // Text that is not JSON, or a polled_at that is not an instant, falls back to the commit time.
        }
        return null;
    }

    private static long parseMs(String updatedAt) {
        try {
            return Instant.parse(updatedAt).toEpochMilli();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static boolean isKnown(String name) {
        return "snapshot".equals(name) || "platform".equals(name);
    }

    private static void requireKnownName(String name) {
        if (!isKnown(name)) {
            throw new IllegalArgumentException("unknown snapshot name: " + name);
        }
    }

    private void requireOpen() throws IOException {
        if (closed) {
            throw new IOException("storage is closed");
        }
    }
}
