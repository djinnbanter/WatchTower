package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.storage.SqliteRecordCommit;
import dev.mcstatus.watchtower.core.storage.SqliteReportDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.WriterJob;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Keeps health reports and Support composes in the {@code reports} table of {@code watchtower.db}. Reads come from
 * memory and never run SQL. A save or prune commits on the storage writer thread; memory changes only after that
 * commit.
 */
public final class SqliteReportStore implements ReportStore, dev.mcstatus.watchtower.core.storage.CopiesToMemory {

    private static final long LOAD_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;
    private static final long DAY_MS = 86_400_000L;

    private record Entry(String kind, String facts, String brief, long modifiedAtMs) {
    }

    private final SqliteWriter writer;
    private final LongSupplier clock;
    private final Object lock = new Object();
    private final Map<String, Entry> byId = new LinkedHashMap<>();
    private volatile boolean closed;

    private SqliteReportStore(SqliteWriter writer, LongSupplier clock) {
        this.writer = writer;
        this.clock = clock;
    }

    /** Loads the table on the writer, then serves reads from memory. Fails if the load fails. */
    public static SqliteReportStore open(SqliteWriter writer) throws IOException {
        return open(writer, System::currentTimeMillis);
    }

    /** The clock stamps {@code modified_at_ms} and sets the prune cutoff; tests inject one. */
    static SqliteReportStore open(SqliteWriter writer, LongSupplier clock) throws IOException {
        Objects.requireNonNull(writer, "writer");
        SqliteReportStore store = new SqliteReportStore(writer, clock);
        List<SqliteReportDao.Row> rows;
        try {
            WriterJob<List<SqliteReportDao.Row>> job = writer.submitJob(
                    () -> SqliteReportDao.load(writer.connectionOnWriter()));
            rows = job.await(LOAD_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (RuntimeException e) {
            throw new IOException("could not load the reports from the database", e);
        }
        for (SqliteReportDao.Row row : rows) {
            store.byId.put(row.id(), new Entry(row.kind(), row.facts(), row.brief(), row.modifiedAtMs()));
        }
        return store;
    }

    @Override
    public void save(ReportKind kind, String id, String factsJson, String briefText) throws IOException {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(factsJson, "factsJson");
        requireOpen();
        String kindText = kind == ReportKind.SUPPORT ? "support" : "report";
        long modified = clock.getAsLong();
        try {
            SqliteRecordCommit.commit(writer, "report", () -> {
                try {
                    SqliteReportDao.save(writer.connectionOnWriter(), id, kindText, modified, factsJson, briefText);
                } catch (Exception e) {
                    throw new IOException("report save failed", e);
                }
                synchronized (lock) {
                    Entry old = byId.get(id);
                    String brief = briefText != null ? briefText : old != null ? old.brief() : null;
                    byId.put(id, new Entry(kindText, factsJson, brief, modified));
                }
                return null;
            });
        } catch (RuntimeException e) {
            throw new IOException("report save failed", e);
        }
    }

    @Override
    public String factsJson(String id) {
        Entry entry = entry(id);
        return entry != null ? entry.facts() : null;
    }

    @Override
    public String brief(String id) {
        Entry entry = entry(id);
        return entry != null ? entry.brief() : null;
    }

    @Override
    public List<ReportRef> listReports() {
        return healthNewestFirst().stream().map(e -> toRef(e.getKey(), e.getValue())).toList();
    }

    /** Insertion order. The JSON store returns directory order, which callers must not rely on. */
    @Override
    public List<ReportRef> listEveryFactsFile() {
        List<ReportRef> out = new ArrayList<>();
        synchronized (lock) {
            for (Map.Entry<String, Entry> e : byId.entrySet()) {
                out.add(toRef(e.getKey(), e.getValue()));
            }
        }
        return out;
    }

    @Override
    public int prune(int retentionCount, int retentionDays) throws IOException {
        requireOpen();
        try {
            return SqliteRecordCommit.commit(writer, "report", () -> {
                List<Map.Entry<String, Entry>> health = healthNewestFirst();
                int keepCount = Math.max(1, retentionCount);
                long cutoff = clock.getAsLong() - Math.max(1, retentionDays) * DAY_MS;
                List<String> doomed = new ArrayList<>();
                for (int i = 0; i < health.size(); i++) {
                    boolean keep = i < keepCount && health.get(i).getValue().modifiedAtMs() >= cutoff;
                    if (!keep) {
                        doomed.add(health.get(i).getKey());
                    }
                }
                if (doomed.isEmpty()) {
                    return 0;
                }
                try {
                    SqliteReportDao.delete(writer.connectionOnWriter(), doomed);
                } catch (Exception e) {
                    throw new IOException("report prune failed", e);
                }
                synchronized (lock) {
                    doomed.forEach(byId::remove);
                }
                return doomed.size();
            });
        } catch (RuntimeException e) {
            throw new IOException("report prune failed", e);
        }
    }

    /** A copy of what reads return now, with each report's modified time and the list order. Nothing is written. */
    public InMemoryReportStore toMemory() {
        List<InMemoryReportStore.SeedReport> seeds = new ArrayList<>();
        synchronized (lock) {
            for (Map.Entry<String, Entry> e : byId.entrySet()) {
                Entry entry = e.getValue();
                ReportKind kind = "support".equals(entry.kind()) ? ReportKind.SUPPORT : ReportKind.REPORT;
                seeds.add(new InMemoryReportStore.SeedReport(
                        e.getKey(), kind, entry.facts(), entry.brief(), entry.modifiedAtMs()));
            }
        }
        return InMemoryReportStore.seeded(seeds);
    }

    @Override
    public void flush() {
    }

    /** Later saves throw; reads keep serving memory. */
    @Override
    public void close() {
        closed = true;
    }

    private Entry entry(String id) {
        synchronized (lock) {
            return byId.get(id);
        }
    }

    /** Support ids are told apart by name, as the file store does, whatever kind the save carried. */
    private List<Map.Entry<String, Entry>> healthNewestFirst() {
        List<Map.Entry<String, Entry>> out = new ArrayList<>();
        synchronized (lock) {
            for (Map.Entry<String, Entry> e : byId.entrySet()) {
                if (!ReportNames.supportArtifact(ReportNames.factsName(e.getKey()))) {
                    out.add(Map.entry(e.getKey(), e.getValue()));
                }
            }
        }
        // Reversed first so that equal times put the later insertion ahead; the sort is stable.
        Collections.reverse(out);
        out.sort(Comparator.comparingLong((Map.Entry<String, Entry> e) -> e.getValue().modifiedAtMs()).reversed());
        return out;
    }

    private static ReportRef toRef(String id, Entry entry) {
        return new ReportRef(id, ReportNames.factsName(id),
                entry.brief() != null ? ReportNames.briefName(id) : null, entry.modifiedAtMs());
    }

    private void requireOpen() throws IOException {
        if (closed) {
            throw new IOException("storage is closed");
        }
    }
}
