package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverviewMetaBuilderTest {

    @TempDir
    Path temp;

    @Test
    void missingLegacyFactsIsNeutralNotStale() {
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertTrue(meta.has("stale"));
        assertFalse(meta.get("stale").getAsBoolean());
        assertFalse(meta.has("last_report_at"));
    }

    @Test
    void supportOnlyFactsStillNeutral() throws Exception {
        Files.writeString(temp.resolve("watchtower-facts-support-2026-01-01.json"), "{}");
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertFalse(meta.get("stale").getAsBoolean());
        assertFalse(meta.has("last_report_at"));
    }

    @Test
    void realLegacyFactsExposeLastReportAt() throws Exception {
        Path facts = temp.resolve("watchtower-facts-2026-06-01.json");
        Files.writeString(facts, "{}");
        Files.setLastModifiedTime(facts, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertTrue(meta.has("last_report_at"));
        assertEquals("watchtower-facts-2026-06-01.json", meta.get("last_report_file").getAsString());
        assertFalse(meta.get("stale").getAsBoolean());
    }

    @Test
    void crashTeaserCopiesTheScorecardCount() {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0);
        JsonObject latest = new JsonObject();
        latest.addProperty("display_label", "Watchdog");
        latest.addProperty("file", "crash-a.txt");
        crashes.add(OpsCacheSchema.CRASHES_LATEST, latest);
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), ops, null, null,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, false, false, false, null, limits());

        assertTrue(meta.has("crash_tldr"));
        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals(0, tldr.get("unreviewed").getAsInt());
        assertEquals("Watchdog", tldr.get("label").getAsString());
        assertEquals("crash-a.txt", tldr.get("file").getAsString());
        assertFalse(meta.has("spark_tldr"));
    }

    @Test
    void liveFlagsAreCopied() {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), new JsonObject(), null, null,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, true, false, true, null, limits());
        assertTrue(meta.get("ops_poll_active").getAsBoolean());
        assertFalse(meta.get("ops_log_scan_active").getAsBoolean());
        assertTrue(meta.get("backup_poll_active").getAsBoolean());
    }

    private static java.util.List<JsonObject> baselineRows() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        java.util.List<JsonObject> out = new java.util.ArrayList<>();
        for (int i = 0; i < 80; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minusSeconds(60L * (80 - i)).toString());
            row.addProperty("tps_avg", 20.0);
            row.addProperty("tps_min", 20.0);
            row.addProperty("mspt_avg", 30.0);
            row.addProperty("mspt_max", 40.0);
            row.addProperty("mspt_p95", 35.0);
            row.addProperty("heap_pressure_pct_avg", 50.0);
            row.addProperty("players_max", 2);
            out.add(row);
        }
        return out;
    }

    /** R14 T5 (OverviewMetaBuilder): a baseline 50 percent slower than before shows or hides by the limit. */
    @Test
    void baselineTeaserFollowsTheLocalLimit() throws Exception {
        Path rollups = temp.resolve("rollups").resolve("performance-rollups.json");
        dev.mcstatus.watchtower.core.live.MetricsStore store = new dev.mcstatus.watchtower.core.live.InMemoryMetricsStore();
        store.configureRollups(null, 90, true);
        baselineRows().forEach(store::appendRollup);
        dev.mcstatus.watchtower.core.live.MetricsStores.bind(rollups, store);
        try {
            Path state = temp.resolve("state.json");
            JsonObject baseline = new JsonObject();
            baseline.addProperty("captured_at", "2026-01-01T00:00:00Z");
            baseline.addProperty("sample_minutes", 500);
            JsonObject m = new JsonObject();
            m.addProperty("mspt_p95", 20.0);
            m.addProperty("tps_p50", 20.0);
            baseline.add("metrics", m);
            dev.mcstatus.watchtower.core.analyze.PerformanceBaselineTracker.saveBaseline(state, baseline);
            ReportConfig cfg = ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false"));

            JsonObject shipped = new JsonObject();
            OverviewMetaBuilder.applyOpsMeta(shipped, new JsonObject(), new JsonObject(), rollups, state, cfg,
                    5, false, false, false, null, limits());
            assertTrue(shipped.has("baseline_regression_tldr"), shipped.toString());

            JsonObject moved = new JsonObject();
            OverviewMetaBuilder.applyOpsMeta(moved, new JsonObject(), new JsonObject(), rollups, state, cfg,
                    5, false, false, false, null,
                    dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest.moved(
                            "limit.baseline.regression_pct", 90.0));
            assertFalse(moved.has("baseline_regression_tldr"), moved.toString());
        } finally {
            dev.mcstatus.watchtower.core.live.MetricsStores.unbind(rollups);
        }
    }

    /** R45, 24 Nov: the activity and backups stamps come from updated_at; the removed scanned_at key is ignored. */
    @Test
    void activityAndBackupsStampsReadUpdatedAtNotTheOldKey() {
        JsonObject ops = new JsonObject();
        JsonObject activity = new JsonObject();
        activity.addProperty("scanned_at", "2026-01-01T00:00:00Z");
        activity.addProperty("updated_at", "2026-11-24T10:00:00Z");
        ops.add(OpsCacheSchema.ACTIVITY, activity);
        JsonObject backups = new JsonObject();
        backups.addProperty("updated_at", "2026-11-24T09:00:00Z");
        ops.add(OpsCacheSchema.BACKUPS_LIVE, backups);
        JsonObject oldOnly = new JsonObject();
        oldOnly.addProperty("scanned_at", "2026-01-01T00:00:00Z");
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), ops, null, null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, limits());
        assertEquals("2026-11-24T10:00:00Z", meta.get("activity_scanned_at").getAsString());
        assertEquals("2026-11-24T09:00:00Z", meta.get("backups_scanned_at").getAsString());
        ops.add(OpsCacheSchema.BACKUPS_LIVE, oldOnly);
        JsonObject meta2 = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta2, new JsonObject(), ops, null, null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, limits());
        assertFalse(meta2.has("backups_scanned_at"), "a stored scanned_at is ignored");
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject lagCache(String entryJson, int active) {
        return com.google.gson.JsonParser.parseString("{\"lag_issues\":{\"active_count\":" + active
                + ",\"entries\":[" + entryJson + "]}}").getAsJsonObject();
    }

    private static JsonObject metaFor(JsonObject ops) {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), ops, null, null,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")), 8, false, false, false, null, limits());
        return meta;
    }

    @Test
    void lagTldrCarriesWhenTheLagStarted() {
        JsonObject meta = metaFor(lagCache("{\"id\":\"LAG-a\",\"incident_id\":\"a\",\"severity\":\"warning\","
                + "\"title\":\"Lag\",\"narrative\":\"Ticks slow\",\"time\":\"2026-11-02T21:01:00+00:00\","
                + "\"started_at\":\"2026-11-02T20:58:00+00:00\"}", 1));
        assertEquals("2026-11-02T20:58:00+00:00",
                meta.getAsJsonObject("lag_tldr").get("started_at").getAsString());
    }

    @Test
    void lagTldrFallsBackToTheEntryTimeForAnOldCache() {
        JsonObject meta = metaFor(lagCache("{\"id\":\"LAG-a\",\"incident_id\":\"a\",\"severity\":\"warning\","
                + "\"title\":\"Lag\",\"time\":\"2026-11-02T21:01:00+00:00\"}", 1));
        assertEquals("2026-11-02T21:01:00+00:00",
                meta.getAsJsonObject("lag_tldr").get("started_at").getAsString());
    }

    @Test
    void noOpenIncidentMeansNoLagTldrAndNoStart() {
        JsonObject meta = metaFor(lagCache("{\"id\":\"LAG-a\",\"incident_id\":\"a\",\"title\":\"Lag\","
                + "\"started_at\":\"2026-11-02T20:58:00+00:00\"}", 0));
        assertFalse(meta.has("lag_tldr"));
    }
}
