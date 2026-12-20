package dev.mcstatus.watchtower.core.audit;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Holds audit rows in memory with the same retention as {@link AuditLog}. For tests and for degraded mode.
 */
public final class InMemoryAuditStore implements AuditStore, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    private final List<AuditEvent> rows = new ArrayList<>();

    public InMemoryAuditStore() {
    }

    /** A store holding {@code oldestFirst} with the usual 90-day and 2000-entry caps applied. */
    public static InMemoryAuditStore seeded(List<AuditEvent> oldestFirst) {
        InMemoryAuditStore store = new InMemoryAuditStore();
        store.rows.addAll(oldestFirst);
        store.prune();
        return store;
    }

    @Override
    public synchronized void append(AuditEvent event) {
        if (event == null) {
            return;
        }
        rows.add(event);
        prune();
    }

    @Override
    public synchronized List<AuditEvent> recent(int limit) {
        List<AuditEvent> newestFirst = new ArrayList<>(rows);
        Collections.reverse(newestFirst);
        int cap = limit > 0 ? Math.min(limit, newestFirst.size()) : newestFirst.size();
        return List.copyOf(newestFirst.subList(0, cap));
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }

    private void prune() {
        Instant cutoff = Instant.now().minus(AuditLog.RETENTION_DAYS, ChronoUnit.DAYS);
        rows.removeIf(row -> isBefore(row.at(), cutoff));
        if (rows.size() > AuditLog.MAX_ENTRIES) {
            rows.subList(0, rows.size() - AuditLog.MAX_ENTRIES).clear();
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
