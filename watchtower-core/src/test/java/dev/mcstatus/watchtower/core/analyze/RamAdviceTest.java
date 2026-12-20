package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R12 T2: reproduces spec 9.1 and 9.3 (D14). */
class RamAdviceTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject stats(double peakGb, double pressureP95) {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        s.addProperty("span_days", 7.5);
        s.addProperty("sample_minutes", 10000);
        s.addProperty("heap_used_gb_avg", peakGb * 0.9);
        s.addProperty("heap_used_gb_p95", peakGb);
        s.addProperty("heap_used_gb_peak", peakGb);
        s.addProperty("heap_pressure_pct_avg", pressureP95 * 0.9);
        s.addProperty("heap_pressure_pct_p95", pressureP95);
        return s;
    }

    private static void assertNeverBelowCurrent(JsonObject out, double xmxGb) {
        if (out.has("suggested_xmx_gb_min")) {
            assertTrue(out.get("suggested_xmx_gb_min").getAsDouble() >= xmxGb,
                    "advice lowers Xmx " + xmxGb + " to " + out.get("suggested_xmx_gb_min"));
            assertTrue(out.get("suggested_xmx_gb_max").getAsDouble() >= xmxGb,
                    "advice lowers Xmx " + xmxGb + " to " + out.get("suggested_xmx_gb_max"));
        }
    }

    /** 9.1 as the spec words it: a sample at 92% heap, whole numbers. */
    @Test
    void undersizedHeapNeverLowered() {
        for (String gc : List.of(GcAdvisor.VERDICT_HEALTHY, GcAdvisor.VERDICT_HEAP_BOUND)) {
            JsonObject out = RamSizingAdvisor.evaluate(
                    "7d", stats(7.5, 92.0), 8.0, "live", gc, 16.0, "cgroup_v2", limits());
            assertFalse(RamSizingAdvisor.VERDICT_OVER.equals(out.get("verdict").getAsString()),
                    "92% heap read as over-provisioned: " + out);
            assertNeverBelowCurrent(out, 8.0);
        }
    }

    /**
     * RC A6 (maintainer, 12 Nov): the safe cap wins over the ceil(Xmx) floor. Xmx 8.4 on a 10 GB host has a
     * safe cap of 8 (0.75 of the host, D4), so any raise (9 or more) is past the cap: it reads as "host cannot spare more", never as
     * "raise to 9". Rewrites the R12 test undersizedFractionalXmxNeverLowered, which pinned the 9.
     */
    @Test
    void undersizedFractionalXmxPastTheSafeCapReadsAsHostShort() {
        double xmx = 8.4;
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats(7.5, 92.0), xmx, "live", GcAdvisor.VERDICT_HEAP_BOUND, 10.0, "cgroup_v2", limits());
        assertCappedHostShort(out, 10.0);
    }

    private static void assertCappedHostShort(JsonObject out, double hostGb) {
        long cap = Math.round(RamSizingAdvisor.safeXmxMaxGb(hostGb, limits()));
        assertEquals(RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, out.get("verdict").getAsString(), out.toString());
        assertTrue(out.get("suggested_xmx_gb_min").getAsLong() <= cap, out.toString());
        assertTrue(out.get("suggested_xmx_gb_max").getAsLong() <= cap, out.toString());
    }

    /** No answer, under or not, ever suggests more than the safe cap. */
    @Test
    void noAnswerSuggestsMoreThanTheSafeCap() {
        int seen = 0;
        for (double xmx = 4.0; xmx <= 16.0; xmx += 0.3) {
            for (double host : new double[]{8, 12.5, 13, 16, 20, 24, 32}) {
                for (double peak : new double[]{xmx * 0.8, xmx * 0.95, xmx}) {
                    long cap = Math.round(RamSizingAdvisor.safeXmxMaxGb(host, limits()));
                    for (JsonObject out : List.of(
                            RamSizingAdvisor.evaluate("7d", stats(peak, 92.0), xmx, "live",
                                    GcAdvisor.VERDICT_HEAP_BOUND, host, "cgroup_v2", limits()),
                            RamSizingAdvisor.frozenEvaluate("7d", stats(peak, 92.0), xmx, "live",
                                    GcAdvisor.VERDICT_HEAP_BOUND, host, "cgroup_v2", limits()))) {
                        if (!out.has("suggested_xmx_gb_max")) {
                            continue;
                        }
                        seen++;
                        assertTrue(out.get("suggested_xmx_gb_max").getAsLong() <= cap,
                                "xmx " + xmx + " host " + host + " peak " + peak + ": " + out);
                    }
                }
            }
        }
        assertTrue(seen > 100, "sweep reached only " + seen + " answers");
    }

    /** RC A6 review: the span is the span of the heap readings, so one heap day plus a week without a JVM is not a week. */
    @Test
    void theSpanCountsOnlyRowsWithAHeapReading() {
        List<JsonObject> rows = new ArrayList<>(spread(1500, 1.0));
        for (JsonObject r : spread(600, 7.5)) {
            JsonObject noHeap = new JsonObject();
            noHeap.add("ts", r.get("ts"));
            noHeap.addProperty("mspt_avg", 20.0);
            rows.add(noHeap);
        }
        JsonObject s = PerformanceInsightEngine.buildRamSizingStats(rows, limits());
        assertFalse(s.get("sufficient_data").getAsBoolean(), "1 heap day plus 7.5 JVM-less days passed: " + s);
        assertTrue(s.get("span_days").getAsDouble() < 1.1, "span counted JVM-less rows: " + s);
    }

    /** RC A6 review: a fractional heap prints with one decimal, so a cut from 8.4 to 7-8 reads as a cut. */
    @Test
    void hostShortWordsShowAFractionalHeap() {
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats(7.5, 92.0), 8.4, "live", GcAdvisor.VERDICT_HEAP_BOUND, 10.0, "cgroup_v2", limits());
        String advice = out.get("advice").getAsString();
        assertTrue(advice.contains("Host memory ~10 GB"), advice);
        assertTrue(advice.contains("(-Xmx) 8.4 GB"), advice);
        JsonObject whole = RamSizingAdvisor.evaluate(
                "7d", stats(5.0, 40.0), 7.0, "live", GcAdvisor.VERDICT_HEALTHY, 8.0, "cgroup_v2", limits());
        String wholeAdvice = whole.get("advice").getAsString();
        assertTrue(wholeAdvice.contains("Host memory ~8 GB") && wholeAdvice.contains("(-Xmx) 7 GB"), wholeAdvice);
    }

    /** RC A6 (maintainer, 12 Nov): rows with no heap reading do not count toward the sample floor. */
    @Test
    void rowsWithNoHeapReadingDoNotCountTowardTheFloor() {
        List<JsonObject> rows = new ArrayList<>(spread(1439, 7.5));
        for (JsonObject r : spread(600, 7.5)) {
            JsonObject noHeap = new JsonObject();
            noHeap.add("ts", r.get("ts"));
            noHeap.addProperty("mspt_avg", 20.0);
            rows.add(noHeap);
        }
        assertFalse(PerformanceInsightEngine.buildRamSizingStats(rows, limits())
                .get("sufficient_data").getAsBoolean(), "1439 heap rows plus 600 without a heap reading");
        List<JsonObject> jvmLess = new ArrayList<>();
        for (JsonObject r : spread(5000, 7.5)) {
            JsonObject noHeap = new JsonObject();
            noHeap.add("ts", r.get("ts"));
            noHeap.addProperty("mspt_avg", 20.0);
            jvmLess.add(noHeap);
        }
        assertFalse(PerformanceInsightEngine.buildRamSizingStats(jvmLess, limits())
                .get("sufficient_data").getAsBoolean(), "a JVM-less server's rows passed the floor");
    }

    @Test
    void sufficientNeedsSamples() {
        int minSamples = 1440; // limit.ram.min_samples, controller ruling D16
        Instant now = Instant.now();
        List<JsonObject> sparse = new ArrayList<>();
        // One hour on day 1 and one hour on day 7: about 120 rows, span about 7 days.
        for (int i = 0; i < 60; i++) {
            sparse.add(row(now.minus(7L * 24 * 60 - i, ChronoUnit.MINUTES)));
            sparse.add(row(now.minus(i, ChronoUnit.MINUTES)));
        }
        JsonObject s = PerformanceInsightEngine.buildRamSizingStats(sparse, limits());
        assertTrue(s.get("sample_minutes").getAsInt() < minSamples);
        assertTrue(s.get("span_days").getAsDouble() + 1.0 / 24.0 >= 7.0, "span " + s.get("span_days"));
        assertFalse(s.get("sufficient_data").getAsBoolean(),
                "120 rows over 7 days counted as sufficient: " + s);
    }

    /** Rewrites the R12 test frozenAnswerNeverLowersFractionalXmxEither: the frozen answer obeys the cap too. */
    @Test
    void frozenAnswerPutsTheSafeCapFirstToo() {
        double xmx = 8.4;
        JsonObject out = RamSizingAdvisor.frozenEvaluate(
                "7d", stats(7.5, 92.0), xmx, "live", GcAdvisor.VERDICT_HEAP_BOUND, 10.0, "cgroup_v2", limits());
        assertCappedHostShort(out, 10.0);
    }

    /** An under-provisioned answer is never below ceil(Xmx), for whole and fractional heaps on many hosts. */
    @Test
    void underAnswerIsNeverBelowCeilOfXmx() {
        int under = 0;
        for (double xmx = 4.0; xmx <= 16.0; xmx += 0.3) {
            for (double host : new double[]{Double.NaN, 8, 12.5, 16, 20, 24, 32}) {
                for (double peak : new double[]{xmx * 0.8, xmx * 0.95, xmx}) {
                    JsonObject s = stats(peak, 92.0);
                    JsonObject out = RamSizingAdvisor.evaluate("7d", s, xmx, "live",
                            GcAdvisor.VERDICT_HEAP_BOUND, host, "cgroup_v2", limits());
                    if (!RamSizingAdvisor.VERDICT_UNDER.equals(out.get("verdict").getAsString())
                            || !out.has("suggested_xmx_gb_min")) {
                        continue;
                    }
                    under++;
                    double floor = Math.ceil(xmx);
                    assertTrue(out.get("suggested_xmx_gb_min").getAsDouble() >= floor,
                            "xmx " + xmx + " host " + host + " peak " + peak + ": " + out);
                    assertTrue(out.get("suggested_xmx_gb_max").getAsDouble() >= floor,
                            "xmx " + xmx + " host " + host + " peak " + peak + ": " + out);
                }
            }
        }
        assertTrue(under > 50, "sweep reached only " + under + " under answers");
    }

    @Test
    void floorIsTheSampleLimitFromTheRulebook() {
        assertEquals(1440.0, limits().value("limit.ram.min_samples"));
        // 1440 rows spread over 7.5 days reach the floor; one fewer does not.
        assertTrue(PerformanceInsightEngine.buildRamSizingStats(spread(1440, 7.5), limits())
                .get("sufficient_data").getAsBoolean());
        assertFalse(PerformanceInsightEngine.buildRamSizingStats(spread(1439, 7.5), limits())
                .get("sufficient_data").getAsBoolean());
        // Plenty of rows over too short a span is still not enough.
        assertFalse(PerformanceInsightEngine.buildRamSizingStats(spread(5000, 3.0), limits())
                .get("sufficient_data").getAsBoolean());
    }

    @Test
    void fewReadingsSayNotEnoughReadingsNotNeedSevenDays() {
        JsonObject s = stats(7.5, 50.0);
        s.addProperty("sufficient_data", false);
        s.addProperty("span_days", 7.5);
        s.addProperty("sample_minutes", 120);
        for (JsonObject out : List.of(
                RamSizingAdvisor.evaluate("7d", s, 16.0, "live", GcAdvisor.VERDICT_HEALTHY, 64.0, "cgroup_v2", limits()),
                RamSizingAdvisor.frozenEvaluate("7d", s, 16.0, "live", GcAdvisor.VERDICT_HEALTHY, 64.0, "cgroup_v2", limits()))) {
            assertEquals(RamSizingAdvisor.VERDICT_INSUFFICIENT, out.get("verdict").getAsString());
            assertEquals(RulebookText.say("text.advice.ram.insufficient_samples", RulebookText.values()),
                    out.get("advice").getAsString());
        }
        // A short span keeps the old sentence.
        s.addProperty("span_days", 2.0);
        s.addProperty("sample_minutes", 2880);
        JsonObject short7 = RamSizingAdvisor.evaluate("7d", s, 16.0, "live", GcAdvisor.VERDICT_HEALTHY, 64.0, "cgroup_v2", limits());
        assertEquals(RulebookText.say("text.advice.ram.insufficient_history", RulebookText.values()),
                short7.get("advice").getAsString());
    }

    private static List<JsonObject> spread(int count, double days) {
        Instant now = Instant.now();
        List<JsonObject> rows = new ArrayList<>();
        double stepSeconds = days * 86400.0 / (count - 1);
        for (int i = 0; i < count; i++) {
            rows.add(row(now.minusSeconds(Math.round(days * 86400.0 - i * stepSeconds))));
        }
        return rows;
    }

    private static JsonObject row(Instant ts) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", ts.toString());
        row.addProperty("heap_used_gb_avg", 5.0);
        row.addProperty("heap_used_gb_max", 5.5);
        row.addProperty("heap_pressure_pct_avg", 40.0);
        row.addProperty("mspt_avg", 20.0);
        return row;
    }
}
