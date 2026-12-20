package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 final fix: a limit changed in the live book must move the answer on every production path, not only in
 * the advisor's own tests. Each test runs one path twice, once with the shipped limits and once with a book that
 * changes one limit, and the output has to differ.
 */
public class LiveLimitsReachEveryPathTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");

    /** The shipped book with one limit changed, as a local book would give it. */
    public static LimitResolver moved(String name, Object value) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.put(name, value);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    public static LimitResolver shipped() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static String verdictOf(JsonArray rows, String key) {
        for (JsonElement el : rows) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("key") && key.equals(o.get("key").getAsString())) {
                return o.get("verdict").getAsString();
            }
        }
        throw new AssertionError("no row " + key + " in " + rows);
    }

    // ---- report: startup check (FactsBuilder) --------------------------------------------------------

    private static JsonObject stagingWithProps(Path dir, String properties) throws Exception {
        Files.writeString(dir.resolve("server.properties"), properties, StandardCharsets.UTF_8);
        JsonObject staging = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", dir.toString());
        staging.add("meta", meta);
        staging.add("flags", new JsonObject());
        staging.add("minecraft", new JsonObject());
        staging.add("system", new JsonObject());
        staging.add("optional", new JsonObject());
        return staging;
    }

    @Test
    void theReportsStartupCheckReadsTheLiveLimits(@TempDir Path dir) throws Exception {
        JsonObject staging = stagingWithProps(dir, "network-compression-threshold=1500\n");
        String key = "network-compression-threshold";
        JsonArray a = FactsBuilder.buildFacts(staging, NOW, shipped()).getAsJsonObject("optional")
                .getAsJsonObject("config_launch_audit").getAsJsonArray("properties");
        JsonArray b = FactsBuilder.buildFacts(staging, NOW, moved("limit.properties.compression.lower_above", 2048))
                .getAsJsonObject("optional").getAsJsonObject("config_launch_audit").getAsJsonArray("properties");
        assertEquals("consider_lowering", verdictOf(a, key));
        assertEquals("fine", verdictOf(b, key));
    }

    // ---- report: after-GC reading (FactsBuilder, jvm_health_l1) --------------------------------------

    private static JsonObject healthOf(JsonObject staging) {
        return FactsBuilder.buildFacts(staging, NOW, shipped()).getAsJsonObject("optional")
                .getAsJsonObject("jvm_health");
    }

    private static JsonObject stagingWithL1(Path dir, Double afterGc, double gcPause) throws Exception {
        JsonObject staging = stagingWithProps(dir, "view-distance=10\n");
        JsonObject optional = staging.getAsJsonObject("optional");
        JsonObject sample = new JsonObject();
        sample.add("heap", new JsonObject());
        sample.addProperty("current_flags", "-Xms8G -Xmx8G");
        sample.addProperty("sampled_at", "2026-07-28T14:59:00Z");
        optional.add("jvm_health_sample", sample);
        JsonObject l1 = new JsonObject();
        if (afterGc != null) {
            l1.addProperty("heap_after_gc_pct_avg", afterGc);
        }
        l1.addProperty("gc_pause_pct_avg", gcPause);
        l1.addProperty("heap_pressure_pct_avg", 60.0);
        optional.add("jvm_health_l1", l1);
        return staging;
    }

    @Test
    void theReportFollowsTheAfterGcNumberWhenTheL1RowHasOne(@TempDir Path dir) throws Exception {
        String missing = "no after-cleanup memory readings";
        JsonObject without = healthOf(stagingWithL1(dir, null, 12.0));
        JsonObject full = healthOf(stagingWithL1(dir, 92.0, 12.0));
        JsonObject low = healthOf(stagingWithL1(dir, 40.0, 12.0));
        assertTrue(without.get("advice").getAsString().contains(missing), without.toString());
        assertFalse(full.get("advice").getAsString().contains(missing), full.toString());
        assertEquals("heap_bound", full.get("verdict").getAsString(), full.toString());
        assertNotEquals("heap_bound", low.get("verdict").getAsString(), low.toString());
    }

    // ---- Spark profile (SparkRecommendationBuilder) --------------------------------------------------

    @Test
    void theSparkProfileSettingsAdviceReadsTheLiveLimits() {
        JsonObject a = sparkProfile();
        SparkRecommendationBuilder.enrich(a, shipped());
        JsonObject b = sparkProfile();
        SparkRecommendationBuilder.enrich(b, moved("limit.properties.compression.lower_above", 2048));
        String key = "network-compression-threshold";
        assertEquals("consider_lowering", verdictOf(a.getAsJsonArray("settings_advice"), key));
        assertEquals("fine", verdictOf(b.getAsJsonArray("settings_advice"), key));
    }

    private static JsonObject sparkProfile() {
        JsonObject profile = new JsonObject();
        JsonObject capture = new JsonObject();
        JsonObject selected = new JsonObject();
        selected.addProperty("network-compression-threshold", "1500");
        capture.add("selected_server_properties", selected);
        profile.add("capture", capture);
        return profile;
    }

    // ---- Insights / Overview dashboard (PerformanceDashboardBuilder) ---------------------------------

    /** One row an hour for 25 hours, free space falling half a GB an hour, the last row now. */
    public static List<JsonObject> hourlyDiskRows(Instant now) {
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 25; h >= 0; h--) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minusSeconds(h * 3600L).toString());
            row.addProperty("disk_free_gb_avg", 40.0 - (25 - h) * 0.5);
            row.addProperty("disk_use_pct_avg", 50.0);
            row.addProperty("mspt_avg", 10.0);
            row.addProperty("tps_avg", 20.0);
            row.addProperty("players_max", 2);
            rows.add(row);
        }
        return rows;
    }

    @Test
    void theDashboardDiskProjectionReadsTheLiveLimits() {
        Instant now = Instant.now();
        List<JsonObject> rows = hourlyDiskRows(now);
        PerformanceContext ctx = new PerformanceContext(null, List.of(), null, 0L, null, null, null, 10.0,
                27.0, 50.0, null, 14, 24, 6, 5.0, 50.0);
        JsonObject a = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, now, shipped())
                .getAsJsonObject("disk_projection");
        JsonObject b = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, now,
                moved("limit.disk.projection_ok_hours", 100.0)).getAsJsonObject("disk_projection");
        assertEquals("ok", a.get("confidence").getAsString(), a.toString());
        assertEquals("low", b.get("confidence").getAsString(), b.toString());
    }

    /** R14 T5: the dashboard's baseline threshold, when the context has none of its own, is the limit. */
    @Test
    void theDashboardBaselineThresholdReadsTheLiveLimits() {
        Instant now = Instant.now();
        List<JsonObject> rows = hourlyDiskRows(now);
        PerformanceContext ctx = new PerformanceContext(null, List.of(), null, 0L, null, null);
        double a = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, now, shipped())
                .getAsJsonObject("baseline_regression").get("threshold_pct").getAsDouble();
        double b = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, now,
                moved("limit.baseline.regression_pct", 15.0))
                .getAsJsonObject("baseline_regression").get("threshold_pct").getAsDouble();
        assertEquals(10.0, a);
        assertEquals(15.0, b);
    }
}
