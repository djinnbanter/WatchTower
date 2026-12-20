package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T4: every sentence the insight classes write, pinned byte for byte. The expected strings are the English the
 * Java held before it moved into rulebook/text/insight.yaml, so a changed word or space in the yaml fails here.
 */
class InsightSentencesPinTest {

    private static JsonObject byId(JsonArray cards, String id) {
        for (var el : cards) {
            JsonObject c = el.getAsJsonObject();
            if (id.equals(c.get("id").getAsString())) {
                return c;
            }
        }
        throw new AssertionError("no card " + id);
    }

    private static void card(JsonArray cards, String id, String title, String detail) {
        JsonObject c = byId(cards, id);
        assertEquals(title, c.get("title").getAsString(), id + " title");
        assertEquals(detail, c.get("detail").getAsString(), id + " detail");
    }

    @Test
    void pinInsightEngineSentences() throws Exception {
        JsonObject busyQuiet = JsonParser.parseString("""
                {"busy_hours":[
                   {"hour_utc":18,"label":"18:00–19:00 UTC","avg_players":6.5,"avg_mspt":30.0},
                   {"hour_utc":19,"label":"19:00–20:00 UTC"}],
                 "quiet_hours":[{"hour_utc":3,"label":"03:00–04:00 UTC","avg_players":0.4}],
                 "top_vs_median_ratio":2.0}
                """).getAsJsonObject();
        JsonArray bins = JsonParser.parseString("""
                [{"players_band":"0","mspt_avg":10.0},{"players_band":"4-6","mspt_avg":30.0}]
                """).getAsJsonArray();
        JsonArray outliers = JsonParser.parseString("""
                [{"reason":"high_mspt_idle"},{"reason":"high_mspt_idle"},{"reason":"high_mspt_idle"},{"reason":"high_mspt_idle"}]
                """).getAsJsonArray();
        JsonArray noSticky = new JsonArray();
        JsonArray stickyNoNarrative = JsonParser.parseString("[{\"started_at\":\"x\"}]").getAsJsonArray();

        JsonArray plain = PerformanceInsightEngine.buildInsightsFull(busyQuiet, bins, outliers, stickyNoNarrative, "7d",
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        card(plain, "insight.lag.sticky", "Sticky lag after players left",
                "Elevated MSPT continued with no players online.");
        card(plain, "insight.hours.busy", "Typically busy hours (7d)",
                "18:00–19:00 UTC (avg 6.5 players); 19:00–20:00 UTC");
        card(plain, "insight.hours.quiet", "Quietest hour", "03:00–04:00 UTC (avg 0.4 players)");
        card(plain, "insight.lag.outlier-idle", "High MSPT with no players",
                "4 minute(s) in window had elevated MSPT while idle — check farms, chunk loaders, or background jobs.");
        card(plain, "insight.lag.player-correlation", "Ticks take longer with players online",
                "Avg MSPT 10 ms idle vs 30 ms with more players online.");

        JsonObject quietNoAvg = JsonParser.parseString("""
                {"busy_hours":[{"hour_utc":18,"label":"18:00–19:00 UTC"}],
                 "quiet_hours":[{"hour_utc":3,"label":"03:00–04:00 UTC"}]}
                """).getAsJsonObject();
        JsonArray bare = PerformanceInsightEngine.buildInsightsFull(quietNoAvg, new JsonArray(), new JsonArray(), noSticky, "24h",
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        // B7: hours with no average player count can no longer raise a busy or quiet card.
        for (var el : bare) {
            assertTrue(!el.getAsJsonObject().get("id").getAsString().startsWith("insight.hours."), "hours card without players");
        }

        JsonArray stickyTwo = JsonParser.parseString("[{\"started_at\":\"a\"},{\"started_at\":\"b\"}]").getAsJsonArray();
        JsonObject compareUp = JsonParser.parseString("""
                {"window":"7d","deltas":{
                   "outlier_count":{"delta":3,"prior":6,"current":9},
                   "mspt_avg":{"delta":5.0,"current":30.0,"prior":25.0}}}
                """).getAsJsonObject();
        JsonArray up = PerformanceInsightEngine.buildCorrelations(busyQuiet, stickyTwo, compareUp, 4L,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        card(up, "insight.lag.outliers-up", "More slow minutes than the last period", "Outlier minutes up 50% vs prior 7d window.");
        card(up, "insight.lag.mspt-trend", "Average MSPT up vs prior period", "Avg MSPT 30.0 ms now vs 25.0 ms prior window.");
        card(up, "insight.lag.idle", "Repeated idle lag",
                "4 minutes with high MSPT and zero players — background work may be the cause.");
        card(up, "insight.lag.sticky-sessions", "Post-session sticky lag detected",
                "2 episode(s) where MSPT stayed high after players left.");
        card(up, "insight.hours.busy-mspt", "Peak hours carry higher tick cost",
                "Busiest hour 18:00–19:00 UTC averages 30 ms MSPT.");

        JsonObject compareDown = JsonParser.parseString("""
                {"window":"7d","deltas":{"mspt_avg":{"delta":-4.0,"current":20.0,"prior":24.0}}}
                """).getAsJsonObject();
        JsonArray down = PerformanceInsightEngine.buildCorrelations(busyQuiet, noSticky, compareDown, 0L,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        card(down, "insight.lag.mspt-trend", "Average MSPT down vs prior period", "Avg MSPT 20.0 ms now vs 24.0 ms prior window.");

        // The sticky narrative comes out of analyze().
        Instant start = Instant.parse("2026-11-09T10:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", start.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", i < 5 ? 2 : 0);
            row.addProperty("mspt_avg", i < 5 ? 12.0 : 65.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5,
                Instant.parse("2026-11-10T12:00:00Z"),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonObject ep = out.getAsJsonArray("sticky_lag").get(0).getAsJsonObject();
        assertEquals("MSPT stayed above threshold for " + ep.get("duration_min").getAsInt()
                + " min after players left (peak 65 ms)", ep.get("narrative").getAsString());
        assertEquals(ep.get("narrative").getAsString(),
                byId(out.getAsJsonArray("insights"), "insight.lag.sticky").get("detail").getAsString());

        // Hour labels, including the wrap at midnight.
        List<JsonObject> hourRows = new ArrayList<>();
        Instant h23 = Instant.parse("2026-11-09T23:00:00Z");
        for (int i = 0; i < 12; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", h23.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 3);
            row.addProperty("mspt_avg", 20.0);
            hourRows.add(row);
        }
        JsonObject bq = PerformanceInsightEngine.buildBusyQuiet(hourRows);
        assertEquals("23:00–00:00 UTC",
                bq.getAsJsonArray("busy_hours").get(0).getAsJsonObject().get("label").getAsString());
    }

    @Test
    void pinContextMergerSentences() {
        JsonObject ops = JsonParser.parseString("""
                {"activity":{"events":[
                   {"time":"2026-11-10T10:00:00Z","type":"performance_spike","detail":"a"},
                   {"time":"2026-11-10T10:01:00Z","type":"tick_lag","detail":"b"}]},
                 "lag_issues":{"entries":[{"time":"2026-11-10T10:02:00Z","source":"scan"}]}}
                """).getAsJsonObject();
        JsonObject pin = JsonParser.parseString("{\"id\":\"p1\",\"pinned_at\":\"2026-11-10T10:03:00Z\"}").getAsJsonObject();
        long start = Instant.parse("2026-11-01T00:00:00Z").getEpochSecond();
        JsonArray related = PerformanceContextMerger.buildRelatedEvents(
                new PerformanceContext(ops, List.of(pin), null, start));
        assertEquals(4, related.size());
        for (var el : related) {
            JsonObject e = el.getAsJsonObject();
            switch (e.get("type").getAsString()) {
                case "performance_spike" -> assertEquals("Sticky lag after players left", e.get("title").getAsString());
                case "tick_lag" -> assertEquals("Server tick lag", e.get("title").getAsString());
                case "lag_incident" -> {
                    assertEquals("Lag incident", e.get("title").getAsString());
                    assertEquals("Lag incident detected", e.get("detail").getAsString());
                }
                case "pin" -> {
                    assertEquals("Lag pin snapshot", e.get("title").getAsString());
                    assertEquals("Manual lag pin", e.get("detail").getAsString());
                }
                default -> throw new AssertionError(e.toString());
            }
        }

        JsonObject busyQuiet = JsonParser.parseString("{\"busy_hours\":[{\"hour_utc\":10,\"label\":\"x\"}],\"quiet_hours\":[]}")
                .getAsJsonObject();
        JsonArray lagEvents = JsonParser.parseString("""
                [{"ts":"2026-11-10T10:00:00Z","type":"tick_lag"},{"ts":"2026-11-10T10:05:00Z","type":"tick_lag"},
                 {"ts":"2026-11-10T04:00:00Z","type":"tick_lag"}]
                """).getAsJsonArray();
        JsonArray enriched = PerformanceContextMerger.enrichCorrelations(new JsonArray(), busyQuiet, lagEvents);
        card(enriched, "lag_busy_hours", "Lag events cluster in busy hours",
                "67% of lag-related events in window fell in typically busy UTC hours.");
    }

    @Test
    void pinDiskIoLagAlignSentences() {
        Instant now = Instant.parse("2026-07-16T12:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("mspt_avg", 80.0);
            row.addProperty("disk_write_await_ms_avg", 120.0);
            row.addProperty("disk_write_mb_s_avg", 8.0);
            rows.add(row);
        }
        JsonObject insight = DiskIoLagAlign.evaluate(rows, 50.0, 50.0,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertNotNull(insight);
        assertEquals("Lag lined up with slow disk writes", insight.get("title").getAsString());
        assertEquals("12 of 12 high-MSPT minutes also showed elevated disk write latency.",
                insight.get("summary").getAsString());
        JsonObject corr = DiskIoLagAlign.toCorrelation(insight);
        assertEquals("Lag lined up with slow disk writes", corr.get("title").getAsString());
        assertEquals("12 of 12 high-MSPT minutes also showed elevated disk write latency.",
                corr.get("detail").getAsString());
        JsonObject bare = new JsonObject();
        assertEquals("Lag lined up with slow disk writes", DiskIoLagAlign.toCorrelation(bare).get("title").getAsString());
    }

    private static List<JsonObject> healthyRows(int minutes, double tps, double mspt, double heap) {
        List<JsonObject> rows = new ArrayList<>();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        for (int i = minutes - 1; i >= 0; i--) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("tps_avg", tps);
            row.addProperty("mspt_avg", mspt);
            row.addProperty("heap_pressure_pct_avg", heap);
            row.addProperty("players_max", 4);
            rows.add(row);
        }
        return rows;
    }

    private static String regression(String metric, double pct, JsonObject base, JsonObject cur) throws Exception {
        Method m = PerformanceBaselineTracker.class.getDeclaredMethod(
                "formatRegressionDetail", String.class, double.class, JsonObject.class, JsonObject.class);
        m.setAccessible(true);
        return (String) m.invoke(null, metric, pct, base, cur);
    }

    @Test
    void pinBaselineTrackerSentences() throws Exception {
        JsonObject none = PerformanceBaselineTracker.evaluate(null, healthyRows(10, 20.0, 40.0, 50.0), 10.0, null);
        assertEquals("No performance baseline yet", none.get("label").getAsString());

        JsonObject baseline = PerformanceBaselineTracker.buildBaselineBlob(
                healthyRows(120, 20.0, 40.0, 50.0), "auto", 24);
        JsonObject thin = PerformanceBaselineTracker.evaluate(baseline, healthyRows(10, 20.0, 40.0, 50.0), 10.0, null);
        assertEquals("Baseline ready", thin.get("label").getAsString());
        assertEquals("Need more live samples in the last 7 days to compare.", thin.get("detail").getAsString());

        JsonObject calm = PerformanceBaselineTracker.evaluate(baseline, healthyRows(120, 20.0, 42.0, 50.0), 10.0, null);
        assertEquals("On pace with baseline", calm.get("label").getAsString());
        assertEquals("Last 7 days are within 10% of your saved baseline.", calm.get("detail").getAsString());

        JsonObject slow = PerformanceBaselineTracker.evaluate(baseline, healthyRows(120, 20.0, 48.0, 50.0), 10.0, null);
        assertEquals("Slower than your baseline", slow.get("label").getAsString());
        assertEquals("MSPT p95 is 20% worse than baseline (40→48 ms) over the last 7 days.",
                slow.get("detail").getAsString());

        JsonObject base = JsonParser.parseString(
                "{\"mspt_p95\":40.0,\"heap_pressure_pct_p95\":50.0,\"tps_p50\":20.0}").getAsJsonObject();
        JsonObject cur = JsonParser.parseString(
                "{\"mspt_p95\":48.0,\"heap_pressure_pct_p95\":60.0,\"tps_p50\":16.0}").getAsJsonObject();
        assertEquals("MSPT p95 is 20% worse than baseline (40→48 ms) over the last 7 days.",
                regression("mspt_p95", 20.0, base, cur));
        assertEquals("Heap pressure p95 is 20% higher than baseline (50→60%) over the last 7 days.",
                regression("heap_pressure_pct_p95", 20.0, base, cur));
        assertEquals("TPS p50 is 20% lower than baseline (20.0→16.0) over the last 7 days.",
                regression("tps_p50", 20.0, base, cur));
        assertEquals("15% worse than baseline on gc_p95.", regression("gc_p95", 15.0, base, cur));

        long onset = Instant.now().minus(3, ChronoUnit.DAYS).getEpochSecond();
        for (int jars = 1; jars <= 2; jars++) {
            JsonObject inv = new JsonObject();
            JsonObject diff = new JsonObject();
            JsonArray changed = new JsonArray();
            for (int j = 0; j < jars; j++) {
                JsonObject jar = new JsonObject();
                jar.addProperty("jar", "create-" + j + ".jar");
                jar.addProperty("mtime", onset);
                changed.add(jar);
            }
            diff.add("changed", changed);
            inv.add("diff", diff);
            JsonObject corr = PerformanceBaselineTracker.correlateMods(inv, Instant.ofEpochSecond(onset).toString());
            String first = corr.getAsJsonArray("jars").get(0).getAsString();
            assertEquals("Jar change near regression onset: " + first + (jars > 1 ? " (+1 more)" : "") + ".",
                    corr.get("note").getAsString());
        }
    }
}
