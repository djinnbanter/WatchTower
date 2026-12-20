package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskProjectionAnalyzerTest {

    @Test
    void steadyGrowthProjectsDaysWithinTolerance() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        List<JsonObject> rows = new ArrayList<>();
        // 24h of hourly free space: declining 0.5 GB/hour = 12 GB/day
        for (int h = 24; h >= 0; h--) {
            Instant ts = now.minus(h, ChronoUnit.HOURS);
            double free = 24.0 + h * 0.5;
            rows.add(minuteRow(ts, free));
        }
        JsonObject out = DiskProjectionAnalyzer.analyze(rows, 24.0, 70.0, 24, 6, 5.0, null);
        assertEquals("filling", out.get("verdict").getAsString());
        double days = out.get("days_until_full").getAsDouble();
        assertTrue(days >= 1.6 && days <= 2.4, "days=" + days);
        assertTrue(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14));
    }

    @Test
    void flatDiskIsStableAndNoIssue() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            rows.add(minuteRow(now.minus(h, ChronoUnit.HOURS), 40.0));
        }
        JsonObject out = DiskProjectionAnalyzer.analyze(rows, 40.0, 50.0, 24, 6, 5.0, null);
        assertEquals("stable", out.get("verdict").getAsString());
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14));
    }

    @Test
    void outlierDumpIsIgnored() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            double free = 30.0 + h * 0.1;
            if (h == 12) {
                free = 20.0;
            }
            rows.add(minuteRow(now.minus(h, ChronoUnit.HOURS), free));
        }
        JsonObject out = DiskProjectionAnalyzer.analyze(rows, 30.0, 60.0, 24, 6, 5.0, null);
        assertEquals("filling", out.get("verdict").getAsString());
        double rate = out.get("fill_rate_gb_per_day").getAsDouble();
        assertTrue(rate < 5.0, "rate=" + rate);
    }

    @Test
    void insufficientSpan() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 3; h >= 0; h--) {
            rows.add(minuteRow(now.minus(h, ChronoUnit.HOURS), 20.0 + h));
        }
        JsonObject out = DiskProjectionAnalyzer.analyze(rows, 20.0, 80.0, 24, 6, 5.0, null);
        assertEquals("insufficient", out.get("verdict").getAsString());
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14));
    }

    @Test
    void fixedNowOverloadUsesGivenInstantForLookback() {
        // Rows are months in the past: the wall-clock method sees none, the overload sees all.
        Instant fixedNow = Instant.parse("2026-07-28T15:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            rows.add(minuteRow(fixedNow.minus(h, ChronoUnit.HOURS), 24.0 + h * 0.5));
        }
        JsonObject stale = DiskProjectionAnalyzer.analyze(rows, 24.0, 70.0, 24, 6, 5.0, null);
        assertEquals("insufficient", stale.get("verdict").getAsString());

        JsonObject first = DiskProjectionAnalyzer.analyze(rows, 24.0, 70.0, 24, 6, 5.0, null, fixedNow);
        JsonObject second = DiskProjectionAnalyzer.analyze(rows, 24.0, 70.0, 24, 6, 5.0, null, fixedNow);
        assertEquals("filling", first.get("verdict").getAsString());
        assertEquals(first, second);
    }

    /**
     * Null limits on the frozen tail (an infinite free-space reading sends the answer there) read the two numbers the
     * tail had before it took limits: 24 hours for ok confidence, 0.01 GB a day for stable. Same answer as the book.
     */
    @Test
    void frozenTailWithNullLimitsMatchesTheBook() {
        Instant fixedNow = Instant.parse("2026-07-28T15:00:00Z");
        List<JsonObject> flat = new ArrayList<>();
        List<JsonObject> filling = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            flat.add(minuteRow(fixedNow.minus(h, ChronoUnit.HOURS), 40.0));
            filling.add(minuteRow(fixedNow.minus(h, ChronoUnit.HOURS), 24.0 + h * 0.5));
        }
        LimitResolver book = LimitResolver.bookOnly(RulebookService.builtinBook());
        for (List<JsonObject> rows : List.of(flat, filling)) {
            JsonObject want = DiskProjectionAnalyzer.analyze(rows, Double.POSITIVE_INFINITY, 50.0, 24, 6, 5.0, null,
                    fixedNow, book);
            JsonObject got = DiskProjectionAnalyzer.analyze(rows, Double.POSITIVE_INFINITY, 50.0, 24, 6, 5.0, null,
                    fixedNow, null);
            assertEquals(want, got);
            assertEquals("ok", got.get("confidence").getAsString(), got.toString());
        }
        JsonObject stable = DiskProjectionAnalyzer.analyze(flat, Double.POSITIVE_INFINITY, 50.0, 24, 6, 5.0, null,
                fixedNow, null);
        assertEquals("stable", stable.get("verdict").getAsString(), stable.toString());
    }

    @Test
    void unparsableRowSkipped() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        List<JsonObject> clean = new ArrayList<>();
        for (int h = 24; h >= 0; h--) {
            clean.add(minuteRow(now.minus(h, ChronoUnit.HOURS), 24.0 + h * 0.5));
        }
        List<JsonObject> withGarbage = new ArrayList<>(clean);
        JsonObject bad = minuteRow(now, 0.0);
        bad.addProperty("ts", "garbage");
        withGarbage.add(bad);
        double expected = DiskProjectionAnalyzer.analyze(clean, 24.0, 70.0, 24, 6, 5.0, null)
                .get("days_until_full").getAsDouble();
        double actual = DiskProjectionAnalyzer.analyze(withGarbage, 24.0, 70.0, 24, 6, 5.0, null)
                .get("days_until_full").getAsDouble();
        assertEquals(expected, actual, 0.005);
    }

    @Test
    void allRowsUnreadableGivesNoProjection() {
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            JsonObject row = minuteRow(Instant.now(), 30.0 - i);
            row.addProperty("ts", "garbage");
            rows.add(row);
        }
        JsonObject out = DiskProjectionAnalyzer.analyze(rows, 30.0, 70.0, 24, 6, 5.0, null);
        assertFalse(out.has("days_until_full") && !out.get("days_until_full").isJsonNull());
    }

    private static JsonObject minuteRow(Instant ts, double freeGb) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", ts.toString());
        row.addProperty("disk_free_gb_avg", freeGb);
        row.addProperty("disk_use_pct_avg", 50.0);
        return row;
    }
}
