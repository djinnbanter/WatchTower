package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.storage.SqliteIncidentDao;
import dev.mcstatus.watchtower.core.storage.SqliteRecordCommit;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.WriterJob;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps incidents in the {@code incidents} table of {@code watchtower.db}. Reads come from memory and never run
 * SQL. A write and its trim commit in one transaction on the storage writer thread; memory changes only after
 * that commit.
 */
public final class SqliteIncidentStore implements IncidentStore, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final Logger LOG = Logger.getLogger(SqliteIncidentStore.class.getName());
    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;

    private record Entry(String id, JsonObject document, long modifiedAtMs) {
    }

    private final SqliteWriter writer;
    private final Object lock = new Object();
    private final Map<String, Entry> byId = new HashMap<>();
    /** Set at open, then touched only on the writer thread. */
    private long lastModifiedMs;
    private volatile boolean closed;

    private SqliteIncidentStore(SqliteWriter writer) {
        this.writer = writer;
    }

    /** Loads the table on the writer, then serves reads from memory. Fails if the load fails. */
    public static SqliteIncidentStore open(SqliteWriter writer) throws IOException {
        Objects.requireNonNull(writer, "writer");
        SqliteIncidentStore store = new SqliteIncidentStore(writer);
        SqliteIncidentDao.Load loaded;
        try {
            WriterJob<SqliteIncidentDao.Load> job = writer.submitJob(
                    () -> SqliteIncidentDao.load(writer.connectionOnWriter()));
            loaded = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (RuntimeException e) {
            throw new IOException("could not load the incidents from the database", e);
        }
        for (String id : loaded.unreadable()) {
            LOG.log(Level.WARNING,
                    "WatchTower could not read the saved {0} record and left it out. It is still in the database.",
                    "incident " + id);
        }
        for (SqliteIncidentDao.Row row : loaded.newestFirst()) {
            store.byId.put(row.id(), new Entry(row.id(), row.document(), row.modifiedAtMs()));
            store.lastModifiedMs = Math.max(store.lastModifiedMs, row.modifiedAtMs());
        }
        return store;
    }

    @Override
    public String write(JsonObject incident, int maxFiles) throws IOException {
        Objects.requireNonNull(incident, "incident");
        requireOpen();
        String text = IncidentWriter.render(incident);
        String id = incident.get("id").getAsString();
        // Parsing the saved text gives what a file reader would get, numbers included.
        JsonObject saved = JsonParser.parseString(text).getAsJsonObject();
        try {
            SqliteRecordCommit.commit(writer, "incident", () -> {
                long modified = nextModifiedMs();
                List<String> removed;
                try {
                    removed = SqliteIncidentDao.save(writer.connectionOnWriter(), id, saved, text, modified, maxFiles);
                } catch (Exception e) {
                    throw new IOException("incident save failed", e);
                }
                synchronized (lock) {
                    byId.put(id, new Entry(id, saved, modified));
                    removed.forEach(byId::remove);
                }
                return null;
            });
        } catch (RuntimeException e) {
            throw new IOException("incident save failed", e);
        }
        return id;
    }

    /** A limit of zero or less gives an empty list, as the file reader's {@code limit} does for zero. */
    @Override
    public List<JsonObject> listSummaries(int limit) {
        List<Entry> sorted;
        synchronized (lock) {
            sorted = new ArrayList<>(byId.values());
        }
        sorted.sort(Comparator.comparingLong(Entry::modifiedAtMs).thenComparing(Entry::id).reversed());
        List<JsonObject> out = new ArrayList<>();
        for (Entry entry : sorted) {
            if (out.size() >= limit) {
                break;
            }
            out.add(IncidentReader.summarize(entry.document().deepCopy()));
        }
        return out;
    }

    @Override
    public JsonObject load(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        Entry entry;
        synchronized (lock) {
            entry = byId.get(id.replaceAll("[^a-zA-Z0-9._-]", ""));
        }
        return entry != null ? entry.document().deepCopy() : null;
    }

    @Override
    public void trim(int maxFiles) throws IOException {
        requireOpen();
        if (maxFiles <= 0) {
            return;
        }
        try {
            SqliteRecordCommit.commit(writer, "incident", () -> {
                List<String> removed;
                try {
                    removed = SqliteIncidentDao.trim(writer.connectionOnWriter(), maxFiles);
                } catch (Exception e) {
                    throw new IOException("incident trim failed", e);
                }
                synchronized (lock) {
                    removed.forEach(byId::remove);
                }
                return null;
            });
        } catch (RuntimeException e) {
            throw new IOException("incident trim failed", e);
        }
    }

    /** A copy of what reads return now, with each incident's modified time. Nothing is written. */
    public InMemoryIncidentStore toMemory() {
        Map<String, JsonObject> docs = new LinkedHashMap<>();
        Map<String, Long> modified = new HashMap<>();
        synchronized (lock) {
            byId.values().stream()
                    .sorted(Comparator.comparingLong(Entry::modifiedAtMs).thenComparing(Entry::id))
                    .forEach(entry -> {
                        docs.put(entry.id(), entry.document().deepCopy());
                        modified.put(entry.id(), entry.modifiedAtMs());
                    });
        }
        return InMemoryIncidentStore.seeded(docs, modified);
    }

    @Override
    public void flush() {
    }

    /** Later saves throw; reads keep serving memory. */
    @Override
    public void close() {
        closed = true;
    }

    private void requireOpen() throws IOException {
        if (closed) {
            throw new IOException("storage is closed");
        }
    }

    /** One millisecond after the previous write when the clock has not moved, so write order is kept. */
    private long nextModifiedMs() {
        long now = Math.max(System.currentTimeMillis(), lastModifiedMs + 1);
        lastModifiedMs = now;
        return now;
    }
}
