package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.live.PerformanceRollupWriter;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerformanceInsightEngineTest {

    private static final Gson GSON = new Gson();

    @Test
    void busyQuietHoursFromDiurnalRows() {
        ZonedDateTime weekStart = ZonedDateTime.now(ZoneOffset.UTC)
                .minusDays(7)
                .truncatedTo(ChronoUnit.DAYS);
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int d = 0; d < 7; d++) {
            for (int h = 0; h < 24; h++) {
                for (int m = 0; m < 12; m++) {
                    ZonedDateTime ts = weekStart.plusDays(d).plusHours(h).plusMinutes(m);
                    boolean busy = h >= 18 || h <= 1;
                    JsonObject row = new JsonObject();
                    row.addProperty("ts", ts.toInstant().toString());
                    row.addProperty("players_max", busy ? 6 : 1);
                    row.addProperty("mspt_avg", busy ? 22.0 : 8.0);
                    row.addProperty("tps_avg", busy ? 18.5 : 19.8);
                    rows.add(row);
                }
            }
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        JsonArray busy = out.getAsJsonObject("busy_quiet").getAsJsonArray("busy_hours");
        assertFalse(busy.isEmpty());
        int topHour = busy.get(0).getAsJsonObject().get("hour_utc").getAsInt();
        assertTrue(topHour >= 18 || topHour <= 1, "expected evening busy hour, got " + topHour);
    }

    @Test
    void fixedNowOverloadIsDeterministicAndStampsGivenInstant() {
        Instant fixedNow = Instant.parse("2026-07-28T15:00:00Z");
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 120; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", fixedNow.minus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 2);
            row.addProperty("mspt_avg", 12.0);
            row.addProperty("tps_avg", 19.9);
            rows.add(row);
        }
        JsonObject a = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, fixedNow, limits());
        JsonObject b = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, fixedNow, limits());
        assertEquals("2026-07-28T15:00:00Z", a.get("generated_at").getAsString());
        assertEquals(a, b);
    }

    @Test
    void splitWindowRowsUsesGivenNow() {
        Instant fixedNow = Instant.parse("2026-07-28T15:00:00Z");
        JsonObject recent = new JsonObject();
        recent.addProperty("ts", fixedNow.minus(1, ChronoUnit.HOURS).toString());
        JsonObject older = new JsonObject();
        older.addProperty("ts", fixedNow.minus(9, ChronoUnit.DAYS).toString());
        List<JsonObject> all = List.of(recent, older);
        PerformanceInsightEngine.WindowSplit split = PerformanceInsightEngine.splitWindowRows(all, 168, fixedNow);
        assertEquals(1, split.current.size());
        assertEquals(1, split.prior.size());
        // Wall-clock form: both rows are months old, so nothing is in either window.
        PerformanceInsightEngine.WindowSplit wall = PerformanceInsightEngine.splitWindowRows(all, 168);
        assertEquals(0, wall.current.size());
    }

    @Test
    void stickyLagEpisodeDetected() throws Exception {
        Instant start = Instant.now().minus(2, ChronoUnit.HOURS);
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", start.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", i < 5 ? 2 : 0);
            row.addProperty("mspt_avg", i < 5 ? 12.0 : 65.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        JsonArray sticky = out.getAsJsonArray("sticky_lag");
        assertEquals(1, sticky.size());
        JsonObject episode = sticky.get(0).getAsJsonObject();
        assertEquals(25, episode.get("duration_min").getAsInt());
        assertEquals(65.0, episode.get("peak_mspt").getAsDouble(), 0.0);
        assertEquals("MSPT stayed above threshold for 25 min after players left (peak 65 ms)",
                episode.get("narrative").getAsString());
        assertEquals("insight.lag.sticky",
                out.getAsJsonArray("insights").get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void outlierMinutesWhenIdleAndHighMspt() {
        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 120; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(120 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 0);
            row.addProperty("mspt_avg", i == 119 ? 80.0 : 6.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        JsonArray outliers = out.getAsJsonArray("outlier_minutes");
        assertFalse(outliers.isEmpty());
        assertTrue(outliers.get(0).getAsJsonObject().get("mspt_avg").getAsDouble() >= 50);
    }

    @Test
    void playerBinsScaleToObservedPeakMedium() {
        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        int[] counts = {0, 0, 1, 2, 3, 4, 5, 6, 7};
        for (int i = 0; i < counts.length; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(counts.length - i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", counts[i]);
            row.addProperty("mspt_avg", 8.0 + counts[i] * 2);
            row.addProperty("tps_avg", 20.0 - counts[i] * 0.1);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        assertTrue(out.get("players_band_scale").getAsInt() == 7);
        assertTrue("observed_peak".equals(out.get("players_band_scale_source").getAsString()));
        JsonArray bins = out.getAsJsonArray("player_bins");
        java.util.Set<String> labels = new java.util.LinkedHashSet<>();
        for (var el : bins) {
            labels.add(el.getAsJsonObject().get("players_band").getAsString());
        }
        assertTrue(labels.contains("0"));
        assertTrue(labels.contains("1-2"));
        assertTrue(labels.contains("3-4"));
        assertTrue(labels.contains("5-7"));
        assertFalse(labels.contains("6+"));
    }

    @Test
    void playerBinsScaleToObservedPeakLarge() {
        int[][] ranges = PerformanceInsightEngine.occupiedPlayerRanges(40);
        assertTrue(ranges.length == 3);
        assertTrue(ranges[0][0] == 1 && ranges[0][1] == 13);
        assertTrue(ranges[1][0] == 14 && ranges[1][1] == 26);
        assertTrue(ranges[2][0] == 27 && ranges[2][1] == 40);

        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int p : new int[]{0, 5, 20, 40}) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(p + 1, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", p);
            row.addProperty("mspt_avg", 10.0 + p);
            row.addProperty("tps_avg", 19.5);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        assertTrue(out.get("players_band_scale").getAsInt() == 40);
        JsonArray bins = out.getAsJsonArray("player_bins");
        java.util.Set<String> labels = new java.util.LinkedHashSet<>();
        for (var el : bins) {
            labels.add(el.getAsJsonObject().get("players_band").getAsString());
        }
        assertTrue(labels.contains("0"));
        assertTrue(labels.contains("1-13"));
        assertTrue(labels.contains("14-26"));
        assertTrue(labels.contains("27-40"));
    }

    @Test
    void playerBinsCollapseForTinyPeaks() {
        int[][] one = PerformanceInsightEngine.occupiedPlayerRanges(1);
        assertTrue(one.length == 1 && one[0][0] == 1 && one[0][1] == 1);
        int[][] two = PerformanceInsightEngine.occupiedPlayerRanges(2);
        assertTrue(two.length == 2);

        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int p : new int[]{0, 1, 1}) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(p + 1, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", p);
            row.addProperty("mspt_avg", p == 0 ? 5.0 : 12.0);
            row.addProperty("tps_avg", 20.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        assertTrue(out.get("players_band_scale").getAsInt() == 1);
        JsonArray bins = out.getAsJsonArray("player_bins");
        assertTrue(bins.size() == 2);
        assertTrue("0".equals(bins.get(0).getAsJsonObject().get("players_band").getAsString()));
        assertTrue("1".equals(bins.get(1).getAsJsonObject().get("players_band").getAsString()));
    }

    @Test
    void playerBinsAllIdleOnlyEmptyBand() {
        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(10 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 0);
            row.addProperty("mspt_avg", 6.0);
            row.addProperty("tps_avg", 20.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        assertTrue(out.get("players_band_scale").getAsInt() == 0);
        JsonArray bins = out.getAsJsonArray("player_bins");
        assertTrue(bins.size() == 1);
        assertTrue("0".equals(bins.get(0).getAsJsonObject().get("players_band").getAsString()));
    }

    @Test
    void playerCorrelationUsesHighestOccupiedBand() {
        Instant now = Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        // idle minutes
        for (int i = 0; i < 5; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(20 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 0);
            row.addProperty("mspt_avg", 10.0);
            row.addProperty("tps_avg", 20.0);
            rows.add(row);
        }
        // busy peak-7 minutes
        for (int i = 0; i < 5; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(10 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", 7);
            row.addProperty("mspt_avg", 30.0);
            row.addProperty("tps_avg", 18.0);
            rows.add(row);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        boolean found = false;
        for (var el : out.getAsJsonArray("insights")) {
            JsonObject insight = el.getAsJsonObject();
            if ("insight.lag.player-correlation".equals(insight.get("id").getAsString())) {
                found = true;
                assertTrue(insight.get("detail").getAsString().contains("10"));
                assertTrue(insight.get("detail").getAsString().contains("30"));
            }
        }
        assertTrue(found, "expected player_correlation insight");
    }

    @Test
    void csvExportIncludesHeaders() {
        JsonObject row = new JsonObject();
        row.addProperty("ts", Instant.now().toString());
        row.addProperty("mspt_avg", 10.5);
        row.addProperty("players_max", 2);
        row.addProperty("low_tps_flag", false);
        String csv = PerformanceInsightEngine.rowsToCsv(List.of(row));
        assertTrue(csv.startsWith("ts,tps_avg,tps_min,mspt_avg"));
        assertTrue(csv.contains("10.5"));
    }

    @Test
    void goldenWeekNormalFixtureLoads() throws Exception {
        Path fixture = Path.of("samples/fixtures/performance-insights/l1-week-normal.json");
        if (!Files.isRegularFile(fixture)) {
            fixture = Path.of("../samples/fixtures/performance-insights/l1-week-normal.json");
        }
        assertTrue(Files.isRegularFile(fixture), "tracked fixture missing: samples/fixtures/performance-insights/l1-week-normal.json");
        JsonObject root = JsonParser.parseString(Files.readString(fixture, StandardCharsets.UTF_8)).getAsJsonObject();
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (var el : root.getAsJsonArray("rows")) {
            rows.add(el.getAsJsonObject());
        }
        assertEquals(2016, rows.size());
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, limits());
        JsonObject busyQuiet = out.getAsJsonObject("busy_quiet");
        assertEquals(List.of(20, 21, 19), hourList(busyQuiet.getAsJsonArray("busy_hours")));
        assertEquals(List.of(6, 7, 8), hourList(busyQuiet.getAsJsonArray("quiet_hours")));
        assertEquals(7.87, busyQuiet.getAsJsonArray("busy_hours").get(0).getAsJsonObject()
                .get("avg_players").getAsDouble(), 0.0);
    }

    private static List<Integer> hourList(JsonArray hours) {
        List<Integer> out = new java.util.ArrayList<>();
        for (var el : hours) {
            out.add(el.getAsJsonObject().get("hour_utc").getAsInt());
        }
        return out;
    }

    @Test
    void loadRowsFromFileRoundTrip() throws Exception {
        Path temp = Files.createTempFile("rollups", ".json");
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        root.addProperty("retention_days", 90);
        JsonArray rows = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("ts", Instant.now().toString());
        row.addProperty("mspt_avg", 5.0);
        rows.add(row);
        root.add("rows", rows);
        Files.writeString(temp, GSON.toJson(root), StandardCharsets.UTF_8);
        List<JsonObject> loaded = PerformanceRollupWriter.loadRowsFromFile(temp, 24);
        assertEquals(1, loaded.size());
        assertEquals(row.get("ts").getAsString(), loaded.get(0).get("ts").getAsString());
        assertEquals(5.0, loaded.get(0).get("mspt_avg").getAsDouble(), 0.0);
        Files.deleteIfExists(temp);
    }

    // ---- R14 T2: reproduce tests (D23). Red ones are parked with @Disabled naming the fix task. ----

    private static final Instant R14_T0 = Instant.parse("2026-11-09T10:00:00Z");
    private static final Instant R14_NOW = Instant.parse("2026-11-10T12:00:00Z");

    /** One minute row. players or mspt null leaves the field absent. */
    private static JsonObject minuteRow(Instant ts, Integer players, Double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        if (players != null) {
            r.addProperty("players_max", players);
        }
        if (mspt != null) {
            r.addProperty("mspt_avg", mspt);
        }
        return r;
    }

    private static JsonArray stickyOf(List<JsonObject> rows) {
        return PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, R14_NOW, limits())
                .getAsJsonArray("sticky_lag");
    }

    @Test
    void gapDoesNotBreakStreak() {
        List<JsonObject> rows = new java.util.ArrayList<>();
        int i = 0;
        for (; i < 5; i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 2, 12.0));
        }
        for (int k = 0; k < 20; k++, i++) {
            // idle row 10 of 20 has no mspt_avg at all (a rollup gap)
            Double mspt = k == 10 ? null : 65.0;
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 0, mspt));
        }
        JsonArray sticky = stickyOf(rows);
        assertEquals(1, sticky.size(), "one sticky episode across the gap");
        assertEquals(19, sticky.get(0).getAsJsonObject().get("duration_min").getAsInt());
    }

    @Test
    void nullMsptCountsAsAbsent() throws Exception {
        List<JsonObject> rows = new java.util.ArrayList<>();
        int i = 0;
        for (; i < 5; i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 2, 12.0));
        }
        for (int k = 0; k < 20; k++, i++) {
            JsonObject r = minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 0, 65.0);
            if (k == 10) {
                r.add("mspt_avg", com.google.gson.JsonNull.INSTANCE);
            }
            rows.add(r);
        }
        // analyze() reaches other builders that still read mspt_avg directly; call the sticky
        // builder alone so T6 can turn this green on its own.
        java.lang.reflect.Method m = PerformanceInsightEngine.class.getDeclaredMethod(
                "buildStickyLagEpisodes", List.class, double.class, LimitResolver.class);
        m.setAccessible(true);
        JsonArray sticky;
        try {
            sticky = (JsonArray) m.invoke(null, rows, 50.0, limits());
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new AssertionError("JsonNull mspt_avg threw: " + e.getCause(), e.getCause());
        }
        assertEquals(1, sticky.size());
    }

    @Test
    void playersStillEndStreak() {
        List<JsonObject> rows = new java.util.ArrayList<>();
        int i = 0;
        rows.add(minuteRow(R14_T0.plus(i++, ChronoUnit.MINUTES), 2, 12.0));
        for (int k = 0; k < 10; k++) {
            rows.add(minuteRow(R14_T0.plus(i++, ChronoUnit.MINUTES), 0, 65.0));
        }
        // a player is back: no mspt on this row, but players > 0 still ends the streak
        rows.add(minuteRow(R14_T0.plus(i++, ChronoUnit.MINUTES), 1, null));
        for (int k = 0; k < 10; k++) {
            rows.add(minuteRow(R14_T0.plus(i++, ChronoUnit.MINUTES), 0, 65.0));
        }
        assertEquals(0, stickyOf(rows).size(), "10 + 10 idle minutes split by a player never reach 15");
    }

    private static List<JsonObject> idleOutlierRows(int idleHighMinutes) {
        List<JsonObject> rows = new java.util.ArrayList<>();
        int i = 0;
        for (; i < 5; i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 2, 12.0));
        }
        for (int k = 0; k < idleHighMinutes; k++, i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 0, 65.0));
        }
        return rows;
    }

    @Test
    void outlierCardCountsAllMinutes() {
        JsonObject out = PerformanceDashboardBuilder.build(
                idleOutlierRows(40), "7d", 50, 19.5, null, R14_NOW, limits());
        JsonObject card = null;
        for (var el : out.getAsJsonArray("insights")) {
            if ("insight.lag.outlier-idle".equals(el.getAsJsonObject().get("id").getAsString())) {
                card = el.getAsJsonObject();
            }
        }
        assertTrue(card != null, "outlier_idle card present");
        assertTrue(card.get("detail").getAsString().startsWith("40 minute(s)"),
                "card counts every slow idle minute: " + card.get("detail").getAsString());
        assertEquals(40, out.getAsJsonObject("summary_extended").get("outlier_count").getAsInt());
        assertEquals(20, out.getAsJsonArray("outlier_minutes").size(), "example list stays 20");
    }

    /** 40 consecutive minutes in one UTC hour: even minutes mspt 60, odd minutes no mspt field. */
    private static List<JsonObject> halfMissingMsptRows() {
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int k = 0; k < 40; k++) {
            rows.add(minuteRow(R14_T0.plus(k, ChronoUnit.MINUTES), k % 2 == 0 ? 3 : 2,
                    k % 2 == 0 ? 60.0 : null));
        }
        return rows;
    }

    @Test
    void hourAverageSkipsMissingMspt() {
        JsonObject bq = PerformanceInsightEngine.buildBusyQuiet(halfMissingMsptRows());
        JsonObject top = bq.getAsJsonArray("busy_hours").get(0).getAsJsonObject();
        assertEquals(60.0, top.get("avg_mspt").getAsDouble(), 0.01,
                "average over the 20 minutes that have an MSPT reading");
    }

    @Test
    void weekCellSkipsMissingMspt() {
        JsonArray cells = PerformanceInsightEngine.buildHourOfWeek(halfMissingMsptRows());
        assertEquals(1, cells.size());
        assertEquals(60.0, cells.get(0).getAsJsonObject().get("avg_mspt").getAsDouble(), 0.01);
    }

    @Test
    void analyzeSurvivesJsonNullMspt() {
        List<JsonObject> rows = new java.util.ArrayList<>(idleOutlierRows(30));
        for (int k = 0; k < rows.size(); k += 3) {
            rows.get(k).add("mspt_avg", com.google.gson.JsonNull.INSTANCE);
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, R14_NOW, limits());
        assertTrue(out.has("busy_quiet"));
        assertTrue(out.has("insights"));
        JsonObject full = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, R14_NOW, limits());
        assertTrue(full.has("hour_of_week"));
        assertTrue(full.has("daily_series"));
        assertTrue(full.has("summary_extended"));
    }

    @Test
    void weekOnWeekCountsAllSlowIdleMinutes() {
        List<JsonObject> rows = new java.util.ArrayList<>(idleOutlierRows(40));
        Instant pri = Instant.parse("2026-11-02T10:00:00Z");
        for (int k = 0; k < 30; k++) {
            rows.add(minuteRow(pri.plus(k, ChronoUnit.MINUTES), 0, 65.0));
        }
        JsonObject out = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, R14_NOW, limits());
        JsonObject pc = out.getAsJsonObject("period_compare");
        assertEquals(40, pc.getAsJsonObject("current").get("outlier_count").getAsInt());
        assertEquals(30, pc.getAsJsonObject("prior").get("outlier_count").getAsInt());
        assertEquals(20, out.getAsJsonArray("outlier_minutes").size());
    }

    @Test
    void correlationOrderPinned() {
        List<JsonObject> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            boolean busy = i < 5;
            JsonObject r = minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), busy ? 3 : 0, busy ? 60.0 : 65.0);
            r.addProperty("disk_write_await_ms_avg", 80.0);
            rows.add(r);
        }
        Instant pri = Instant.parse("2026-11-02T10:00:00Z");
        for (int i = 0; i < 25; i++) {
            boolean idle = i == 24;
            rows.add(minuteRow(pri.plus(i, ChronoUnit.MINUTES), idle ? 0 : 3, idle ? 65.0 : 20.0));
        }
        JsonObject event = new JsonObject();
        event.addProperty(OpsCacheSchema.EVENT_TIME, "2026-11-09T10:30:00Z");
        event.addProperty(OpsCacheSchema.EVENT_TYPE, "tick_lag");
        event.addProperty(OpsCacheSchema.EVENT_DETAIL, "Tick lag");
        JsonArray events = new JsonArray();
        events.add(event);
        JsonObject activity = new JsonObject();
        activity.add(OpsCacheSchema.ACTIVITY_EVENTS, events);
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.ACTIVITY, activity);
        PerformanceContext ctx = new PerformanceContext(
                ops, List.of(), null, R14_NOW.minus(7, ChronoUnit.DAYS).getEpochSecond());

        JsonObject out = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, R14_NOW, limits());
        List<String> ids = new java.util.ArrayList<>();
        for (var el : out.getAsJsonArray("correlations")) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        assertEquals(List.of("lag_busy_hours", "insight.lag.outliers-up", "insight.lag.mspt-trend", "insight.lag.idle",
                "insight.lag.sticky-sessions", "insight.hours.busy-mspt", "insight.lag.disk-io"), ids);
    }

    private static boolean cardFor(String id, JsonObject busyQuiet, JsonArray bins, long idleOutliers) {
        var rule = PerformanceInsightEngine.decideCards(busyQuiet, bins, idleOutliers, new JsonArray(), limits()).get(id);
        var frozen = PerformanceInsightEngine.frozen(id, busyQuiet, bins, idleOutliers, new JsonArray());
        assertEquals(PerformanceInsightEngine.cardExists(frozen), PerformanceInsightEngine.cardExists(rule),
                id + " frozen and rule agree");
        return PerformanceInsightEngine.cardExists(rule);
    }

    private static JsonArray bins(double idleMspt, double busyMspt) {
        return JsonParser.parseString("[{\"players_band\":\"0\",\"mspt_avg\":" + idleMspt
                + "},{\"players_band\":\"1-3\",\"mspt_avg\":" + busyMspt + "}]").getAsJsonArray();
    }

    @Test
    void playerCorrelationNeedsDoubleAndAFloor() {
        String id = "insight.lag.player-correlation";
        JsonObject none = new JsonObject();
        assertFalse(cardFor(id, none, bins(10, 15), 0), "ratio 1.5");
        assertFalse(cardFor(id, none, bins(8, 20), 0), "ratio 2.5 with busy MSPT 20");
        assertTrue(cardFor(id, none, bins(12, 30), 0), "ratio 2.5 with busy MSPT 30");
    }

    private static JsonObject hours(double topPlayers, double ratio, double bottomPlayers) {
        JsonObject o = JsonParser.parseString("{\"busy_hours\":[{\"avg_players\":" + topPlayers
                + ",\"avg_mspt\":30}],\"quiet_hours\":[{\"avg_players\":" + bottomPlayers + ",\"avg_mspt\":5}]}")
                .getAsJsonObject();
        o.addProperty("top_vs_median_ratio", ratio);
        return o;
    }

    @Test
    void busiestHourWithOnePlayerRaisesNoBusyCard() {
        JsonArray none = new JsonArray();
        assertFalse(cardFor("insight.hours.busy", hours(1, 2.0, 0.2), none, 0), "busiest hour averages 1 player");
        assertTrue(cardFor("insight.hours.busy", hours(3, 2.0, 0.2), none, 0), "3 players, ratio 2.0");
        assertFalse(cardFor("insight.hours.busy", hours(3, 1.2, 0.2), none, 0), "3 players, ratio 1.2");
        assertFalse(cardFor("insight.hours.quiet", hours(3, 2.0, 1), none, 0), "quiet hour averages 1");
        assertTrue(cardFor("insight.hours.quiet", hours(3, 2.0, 0.2), none, 0), "quiet hour averages 0.2");
        assertFalse(cardFor("insight.lag.outlier-idle", new JsonObject(), none, 1), "one slow idle minute");
        assertTrue(cardFor("insight.lag.outlier-idle", new JsonObject(), none, 2), "two slow idle minutes");
    }

    @Test
    void jsonKeysUnchanged() {
        List<JsonObject> rows = new java.util.ArrayList<>(idleOutlierRows(30));
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, R14_NOW, limits());
        assertTrue(out.get("sticky_lag").isJsonArray());
        assertTrue(out.get("outlier_minutes").isJsonArray());
        assertTrue(out.get("insights").isJsonArray());
        JsonObject bq = out.getAsJsonObject("busy_quiet");
        assertTrue(bq.get("busy_hours").isJsonArray());
        assertTrue(bq.get("quiet_hours").isJsonArray());
        JsonObject full = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, R14_NOW, limits());
        assertTrue(full.getAsJsonObject("baseline_regression").has("active"));
        assertTrue(full.get("correlations").isJsonArray());
    }

    @Test
    void shortListIsFirstFiveBySeverity() {
        List<JsonObject> rows = new java.util.ArrayList<>();
        int i = 0;
        for (; i < 5; i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 3, 60.0));
        }
        for (int k = 0; k < 20; k++, i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 0, 65.0));
        }
        for (int k = 0; k < 100; k++, i++) {
            rows.add(minuteRow(R14_T0.plus(i, ChronoUnit.MINUTES), 0, 5.0));
        }
        JsonObject out = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, R14_NOW, limits());
        List<String> ids = new java.util.ArrayList<>();
        for (var el : out.getAsJsonArray("insights")) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        assertEquals(List.of("insight.lag.sticky", "insight.lag.outlier-idle", "insight.hours.quiet", "insight.lag.player-correlation"), ids);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
