package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R44 task 8: closed rows are kept for the admin's chosen days, and the list has a fixed size cap. */
class IssuePruneTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final String KEEP_KEY = "ISSUE_KEEP_RESOLVED_DAYS";

    private static IssueLifecycle life(String keepDays) {
        Map<String, String> conf = keepDays == null ? Map.of() : Map.of(KEEP_KEY, keepDays);
        return new IssueLifecycle(new LimitResolver(RulebookService.builtinBook(), conf));
    }

    private static String daysAgo(long days) {
        return NOW.minusSeconds(days * 86400).toString();
    }

    private static IssuesLiveRecord resolved(String key, String resolvedAt) {
        return IssuesLiveRecord.builder().id(key).key(key).severity("warning").message("m").window("live")
                .status(IssuesLiveSchema.STATUS_RESOLVED).resolvedAt(resolvedAt).build();
    }

    private static IssuesLiveRecord withStatus(String key, String status) {
        return IssuesLiveRecord.builder().id(key).key(key).severity("warning").message("m").window("live")
                .status(status).resolvedAt(daysAgo(400)).build();
    }

    private static List<IssuesLiveRecord> pass(IssueLifecycle l, List<IssuesLiveRecord> rows) {
        return l.apply(rows, Pass.builder(IssueKeys.LIVE, IssueKeys.LIVE, NOW.toString())
                .ops(new JsonObject()).detected(List.of()).build());
    }

    private static List<String> keys(List<IssuesLiveRecord> rows) {
        return rows.stream().map(IssuesLiveRecord::normalizedKey).toList();
    }

    @Test
    void oldResolvedRemoved() {
        List<IssuesLiveRecord> out = pass(life(null), List.of(
                resolved("OLD_ONE", daysAgo(31)), resolved("FRESH_ONE", daysAgo(29))));
        assertEquals(List.of("FRESH_ONE"), keys(out));
    }

    @Test
    void capRemovesOldestResolvedFirst() {
        List<IssuesLiveRecord> rows = new ArrayList<>();
        for (int i = 1; i <= 502; i++) {
            rows.add(resolved("R" + i, NOW.minusSeconds(i * 60L).toString()));
        }
        rows.add(withStatus("OPEN_ONE", IssuesLiveSchema.STATUS_OPEN).toBuilder().resolvedAt(null).build());
        rows.add(withStatus("OPEN_TWO", IssuesLiveSchema.STATUS_OPEN).toBuilder().resolvedAt(null).build());
        rows.add(withStatus("OPEN_THREE", IssuesLiveSchema.STATUS_OPEN).toBuilder().resolvedAt(null).build());
        List<IssuesLiveRecord> out = pass(life(null), rows);
        List<String> k = keys(out);
        assertEquals(500, out.size());
        assertTrue(k.containsAll(List.of("OPEN_ONE", "OPEN_TWO", "OPEN_THREE")));
        for (int i = 498; i <= 502; i++) {
            assertFalse(k.contains("R" + i), "R" + i + " is among the five oldest");
        }
        assertTrue(k.contains("R497"));
        assertTrue(k.contains("R1"));
    }

    @Test
    void capKeepsOpenRows() {
        List<IssuesLiveRecord> rows = new ArrayList<>();
        for (int i = 0; i < 510; i++) {
            rows.add(withStatus("O" + i, IssuesLiveSchema.STATUS_OPEN).toBuilder().resolvedAt(null).build());
        }
        for (int i = 0; i < 5; i++) {
            rows.add(withStatus("REV" + i, IssuesLiveSchema.STATUS_REVIEWED).toBuilder().resolvedAt(null).build());
            rows.add(withStatus("SUP" + i, IssuesLiveSchema.STATUS_SUPPRESSED).toBuilder().resolvedAt(null).build());
        }
        for (int i = 0; i < 5; i++) {
            rows.add(resolved("R" + i, daysAgo(1)));
        }
        List<IssuesLiveRecord> out = pass(life(null), rows);
        assertEquals(520, out.size(), "all 520 live rows stay; the five resolved rows go to meet the cap as far as they can");
        assertTrue(out.stream().noneMatch(r -> IssuesLiveSchema.STATUS_RESOLVED.equals(r.status())));
    }

    @Test
    void neverSettingKeepsAll() {
        List<IssuesLiveRecord> out = pass(life("0"), List.of(
                resolved("ANCIENT", daysAgo(400)), resolved("OLD", daysAgo(60))));
        assertEquals(List.of("ANCIENT", "OLD"), keys(out));
    }

    @Test
    void sevenDaySetting() {
        List<IssuesLiveRecord> out = pass(life("7"), List.of(
                resolved("EIGHT_DAYS", daysAgo(8)), resolved("SIX_DAYS", daysAgo(6)),
                withStatus("OLD_REVIEWED", IssuesLiveSchema.STATUS_REVIEWED),
                withStatus("OLD_SUPPRESSED", IssuesLiveSchema.STATUS_SUPPRESSED)));
        assertEquals(List.of("SIX_DAYS", "OLD_REVIEWED", "OLD_SUPPRESSED"), keys(out));
    }

    @Test
    void anyPositiveDayCountWorksAndCountWouldRemoveMatchesPrune() {
        List<IssuesLiveRecord> rows = List.of(
                resolved("SIXTEEN", daysAgo(16)),
                resolved("TEN", daysAgo(10)),
                withStatus("OPEN_ROW", IssuesLiveSchema.STATUS_OPEN).toBuilder().resolvedAt(null).build());
        assertEquals(List.of("TEN", "OPEN_ROW"), keys(pass(life("15"), rows)));
        assertEquals(1, IssuePrune.countWouldRemove(rows, NOW, 15, 500));
        assertEquals(2, IssuePrune.countWouldRemove(rows, NOW, 5, 500));
        assertEquals(0, IssuePrune.countWouldRemove(rows, NOW, 0, 500));
    }

    @Test
    void invalidSettingFallsBackTo30() {
        List<LogRecord> logged = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { logged.add(r); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger log = Logger.getLogger(IssuePrune.class.getName());
        log.addHandler(h);
        try {
            IssueLifecycle l = life("-5");
            List<IssuesLiveRecord> rows = List.of(resolved("TWENTY", daysAgo(20)), resolved("THIRTY_ONE", daysAgo(31)));
            assertEquals(List.of("TWENTY"), keys(pass(l, rows)));
            assertEquals(List.of("TWENTY"), keys(pass(l, rows)));
            assertEquals(1, logged.stream().filter(r -> r.getLevel() == Level.WARNING).count(),
                    "one warning for the same bad value, however many passes");
        } finally {
            log.removeHandler(h);
        }
    }
}
