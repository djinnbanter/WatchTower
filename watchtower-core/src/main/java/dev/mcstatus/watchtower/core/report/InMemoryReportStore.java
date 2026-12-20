package dev.mcstatus.watchtower.core.report;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** In-memory report store for tests and bound adapters. */
public final class InMemoryReportStore implements ReportStore, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    private static final class Entry {
        ReportKind kind;
        String factsJson;
        String brief;
        long modifiedAtMs;
    }

    private final Map<String, Entry> byId = new LinkedHashMap<>();

    /** One saved report with its own modified time. */
    public record SeedReport(String id, ReportKind kind, String factsJson, String brief, long modifiedAtMs) {
    }

    /** Keeps each entry's modified time and the list order, which prune and the listings depend on. */
    public static InMemoryReportStore seeded(List<SeedReport> entries) {
        InMemoryReportStore store = new InMemoryReportStore();
        for (SeedReport seed : entries) {
            Entry entry = new Entry();
            entry.kind = seed.kind();
            entry.factsJson = seed.factsJson();
            entry.brief = seed.brief();
            entry.modifiedAtMs = seed.modifiedAtMs();
            store.byId.put(seed.id(), entry);
        }
        return store;
    }

    @Override
    public synchronized void save(ReportKind kind, String id, String factsJson, String briefText) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(factsJson, "factsJson");
        Entry entry = byId.computeIfAbsent(id, k -> new Entry());
        entry.kind = kind;
        entry.factsJson = factsJson;
        entry.modifiedAtMs = System.currentTimeMillis();
        if (briefText != null) {
            entry.brief = briefText;
        }
    }

    @Override
    public String factsJson(String id) {
        Entry entry = byId.get(id);
        return entry != null ? entry.factsJson : null;
    }

    @Override
    public String brief(String id) {
        Entry entry = byId.get(id);
        return entry != null ? entry.brief : null;
    }

    @Override
    public List<ReportRef> listReports() {
        return byId.entrySet().stream()
                .filter(e -> !ReportNames.supportArtifact(ReportNames.factsName(e.getKey())))
                .sorted(Comparator.comparingLong((Map.Entry<String, Entry> e) -> e.getValue().modifiedAtMs)
                        .reversed())
                .map(e -> toRef(e.getKey(), e.getValue()))
                .toList();
    }

    @Override
    public List<ReportRef> listEveryFactsFile() {
        List<ReportRef> out = new ArrayList<>(byId.size());
        for (Map.Entry<String, Entry> e : byId.entrySet()) {
            out.add(toRef(e.getKey(), e.getValue()));
        }
        return out;
    }

    @Override
    public int prune(int retentionCount, int retentionDays) {
        List<Map.Entry<String, Entry>> health = byId.entrySet().stream()
                .filter(e -> !ReportNames.supportArtifact(ReportNames.factsName(e.getKey())))
                .sorted(Comparator.comparingLong((Map.Entry<String, Entry> e) -> e.getValue().modifiedAtMs)
                        .reversed())
                .toList();
        if (health.isEmpty()) {
            return 0;
        }
        int keepCount = Math.max(1, retentionCount);
        int keepDays = Math.max(1, retentionDays);
        long cutoffMillis = Instant.now().minus(keepDays, ChronoUnit.DAYS).toEpochMilli();

        int deleted = 0;
        for (int i = 0; i < health.size(); i++) {
            Map.Entry<String, Entry> e = health.get(i);
            boolean inTopN = i < keepCount;
            boolean youngEnough = e.getValue().modifiedAtMs >= cutoffMillis;
            if (inTopN && youngEnough) {
                continue;
            }
            byId.remove(e.getKey());
            deleted++;
        }
        return deleted;
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }

    private static ReportRef toRef(String id, Entry entry) {
        return new ReportRef(id, ReportNames.factsName(id),
                entry.brief != null ? ReportNames.briefName(id) : null, entry.modifiedAtMs);
    }
}
