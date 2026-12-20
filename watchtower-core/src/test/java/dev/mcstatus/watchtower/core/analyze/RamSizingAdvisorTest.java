package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RamSizingAdvisorTest {

    @Test
    void insufficientDataUnderSevenDays() {
        JsonObject stats = new JsonObject();
        stats.addProperty("sufficient_data", false);
        stats.addProperty("span_days", 3.0);
        stats.addProperty("sample_minutes", 100);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEALTHY, limits());
        assertEquals(RamSizingAdvisor.VERDICT_INSUFFICIENT, out.get("verdict").getAsString());
        assertFalse(out.get("ram_upgrade_blocked").getAsBoolean());
    }

    @Test
    void overProvisionedWhenClearlyIdle() {
        JsonObject stats = baseStats(5.0, 30.0);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEALTHY, limits());
        assertEquals(RamSizingAdvisor.VERDICT_OVER, out.get("verdict").getAsString());
        assertTrue(out.has("suggested_xmx_gb_min"));
        assertTrue(out.get("advice").getAsString().contains("busy week"));
    }

    @Test
    void borderlineStaysRightSized() {
        // peak 7 of 12 (~58%) — above conservative 50% bar
        JsonObject stats = baseStats(7.0, 40.0);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEALTHY, limits());
        assertEquals(RamSizingAdvisor.VERDICT_RIGHT, out.get("verdict").getAsString());
        assertFalse(out.has("suggested_xmx_gb_min"));
    }

    @Test
    void underProvisionedOnHighPressure() {
        JsonObject stats = baseStats(11.0, 92.0);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEAP_BOUND, limits());
        assertEquals(RamSizingAdvisor.VERDICT_UNDER, out.get("verdict").getAsString());
        assertTrue(out.has("suggested_xmx_gb_min"));
    }

    @Test
    void singleThreadBlocksRamUpgrade() {
        JsonObject stats = baseStats(11.0, 92.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 12.0, "live", GcAdvisor.VERDICT_SINGLE_THREAD, limits());
        assertTrue(out.get("ram_upgrade_blocked").getAsBoolean());
        assertEquals(RamSizingAdvisor.VERDICT_RIGHT, out.get("verdict").getAsString());
        assertFalse(out.has("suggested_xmx_gb_min"));
        assertTrue(out.get("advice").getAsString().toLowerCase().contains("more ram will not"));
    }

    @Test
    void gcBoundBlocksRamUpgradeWhenHeapNotFull() {
        JsonObject stats = baseStats(6.0, 40.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 12.0, "live", GcAdvisor.VERDICT_GC_BOUND, limits());
        assertTrue(out.get("ram_upgrade_blocked").getAsBoolean());
        assertFalse(out.has("suggested_xmx_gb_min"));
        assertTrue(out.get("advice").getAsString().contains("Configs"));
    }

    @Test
    void buildRamSizingStatsMarksSufficientAfterSevenDays() {
        Instant now = Instant.now();
        List<JsonObject> rows = new ArrayList<>();
        // One row every 5 minutes: enough readings to pass limit.ram.min_samples (1440).
        for (int i = 0; i < 8 * 24 * 60; i += 5) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(8L * 24 * 60 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("heap_used_gb_avg", 5.0);
            row.addProperty("heap_used_gb_max", 5.5);
            row.addProperty("heap_pressure_pct_avg", 40.0);
            row.addProperty("mspt_avg", 20.0);
            rows.add(row);
        }
        JsonObject stats = PerformanceInsightEngine.buildRamSizingStats(rows, limits());
        assertTrue(stats.get("sufficient_data").getAsBoolean());
        assertTrue(stats.get("span_days").getAsDouble() >= 7.0);
        assertEquals(5.5, stats.get("heap_used_gb_peak").getAsDouble(), 0.01);
    }

    @Test
    void dashboardIncludesRamSizingWithLiveXmx() {
        Instant now = Instant.now();
        List<JsonObject> rows = new ArrayList<>();
        // 10 days so the 7d window split still has ≥7d span
        for (int i = 0; i < 10 * 24 * 60; i += 5) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(10L * 24 * 60 - i, ChronoUnit.MINUTES).toString());
            row.addProperty("heap_used_gb_avg", 4.0);
            row.addProperty("heap_used_gb_max", 4.5);
            row.addProperty("heap_pressure_pct_avg", 28.0);
            row.addProperty("heap_pressure_pct_max", 32.0);
            row.addProperty("gc_pause_pct_avg", 1.0);
            row.addProperty("mspt_avg", 18.0);
            row.addProperty("mspt_p95", 22.0);
            row.addProperty("tps_avg", 20.0);
            row.addProperty("players_max", 2);
            rows.add(row);
        }
        PerformanceContext ctx = new PerformanceContext(null, List.of(), null, 0, 12.0, "live");
        JsonObject dash = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, ctx, limits());
        assertTrue(dash.has("ram_sizing"));
        JsonObject ram = dash.getAsJsonObject("ram_sizing");
        assertEquals("live", ram.get("xmx_source").getAsString());
        assertEquals(12.0, ram.get("xmx_gb").getAsDouble(), 0.01);
        assertEquals("window", ram.get("gc_verdict_source").getAsString());
        assertTrue(ram.get("sufficient_data").getAsBoolean(),
                "span_days=" + ram.get("span_days"));
        assertEquals(RamSizingAdvisor.VERDICT_OVER, ram.get("verdict").getAsString());
    }

    @Test
    void classifyEnvelopeBands() {
        assertEquals(RamSizingAdvisor.ENVELOPE_LOW, RamSizingAdvisor.classifyEnvelope(8.0, 6.5, limits()));
        assertEquals(RamSizingAdvisor.ENVELOPE_OK, RamSizingAdvisor.classifyEnvelope(8.0, 6.0, limits()));
        assertEquals(RamSizingAdvisor.ENVELOPE_CRITICAL, RamSizingAdvisor.classifyEnvelope(8.0, 7.0, limits()));
        assertEquals(RamSizingAdvisor.ENVELOPE_CRITICAL, RamSizingAdvisor.classifyEnvelope(8.0, 7.2, limits()));
        assertEquals(RamSizingAdvisor.ENVELOPE_OK, RamSizingAdvisor.classifyEnvelope(16.0, 8.0, limits()));
        assertEquals(RamSizingAdvisor.ENVELOPE_UNKNOWN, RamSizingAdvisor.classifyEnvelope(Double.NaN, 8.0, limits()));
    }

    @Test
    void eightGigHostSixPointFiveXmxIsEnvelopeTight() {
        JsonObject stats = baseStats(5.0, 40.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 6.5, "live", GcAdvisor.VERDICT_HEALTHY, 8.0, "cgroup_v2", limits());
        assertEquals(RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, out.get("verdict").getAsString());
        assertEquals(RamSizingAdvisor.ENVELOPE_LOW, out.get("envelope").getAsString());
        assertEquals("cgroup_v2", out.get("ram_source").getAsString());
        assertEquals(8.0, out.get("host_mem_gb").getAsDouble(), 0.01);
        assertEquals(1.5, out.get("outside_headroom_gb").getAsDouble(), 0.01);
        assertTrue(out.get("ram_upgrade_blocked").getAsBoolean());
        assertTrue(out.has("suggested_xmx_gb_max"));
        assertTrue(out.get("suggested_xmx_gb_max").getAsLong()
                <= Math.round(RamSizingAdvisor.safeXmxMaxGb(8.0, limits())));
        String advice = out.get("advice").getAsString().toLowerCase();
        assertTrue(advice.contains("oom") || advice.contains("outside") || advice.contains("headroom")
                || advice.contains("container") || advice.contains("-xmx"));
    }

    @Test
    void eightGigHostSixGigXmxIsNowFine() {
        // 6/8 = 0.75 is below the 0.80 line (D4).
        assertEquals(RamSizingAdvisor.ENVELOPE_OK, RamSizingAdvisor.classifyEnvelope(8.0, 6.0, limits()));
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", baseStats(5.0, 40.0), 6.0, "live", GcAdvisor.VERDICT_HEALTHY, 8.0, "cgroup_v2", limits());
        assertNotEquals(RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, out.get("verdict").getAsString());
    }

    @Test
    void eightGigHostSevenGigStaysCritical() {
        assertEquals(RamSizingAdvisor.ENVELOPE_CRITICAL, RamSizingAdvisor.classifyEnvelope(8.0, 7.0, limits()));
    }

    @Test
    void sevenOfEightIsCriticalEnvelope() {
        JsonObject stats = baseStats(5.0, 40.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 7.0, "live", GcAdvisor.VERDICT_HEALTHY, 8.0, "cgroup_v2", limits());
        assertEquals(RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, out.get("verdict").getAsString());
        assertEquals(RamSizingAdvisor.ENVELOPE_CRITICAL, out.get("envelope").getAsString());
    }

    @Test
    void underProvisionedClampedToEnvelope() {
        JsonObject stats = baseStats(11.0, 92.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEAP_BOUND, 32.0, "proc", limits());
        assertEquals(RamSizingAdvisor.VERDICT_UNDER, out.get("verdict").getAsString());
        long maxSuggest = out.get("suggested_xmx_gb_max").getAsLong();
        assertTrue(maxSuggest <= Math.round(RamSizingAdvisor.safeXmxMaxGb(32.0, limits())));
    }

    @Test
    void unknownHostKeepsLegacyUnderPath() {
        JsonObject stats = baseStats(11.0, 92.0);
        JsonObject out = RamSizingAdvisor.evaluate(
                "7d", stats, 12.0, "live", GcAdvisor.VERDICT_HEAP_BOUND, limits());
        assertEquals(RamSizingAdvisor.VERDICT_UNDER, out.get("verdict").getAsString());
        assertEquals(RamSizingAdvisor.ENVELOPE_UNKNOWN, out.get("envelope").getAsString());
    }

    @Test
    void envelopeSnapshotCritical() {
        JsonObject snap = RamSizingAdvisor.envelopeSnapshot(8.0, 7.0, "cgroup_v2", limits());
        assertEquals(RamSizingAdvisor.ENVELOPE_CRITICAL, snap.get("envelope").getAsString());
        assertEquals(8.0, snap.get("host_mem_gb").getAsDouble(), 0.01);
        assertEquals("cgroup_v2", snap.get("ram_source").getAsString());
    }

    private static JsonObject baseStats(double peakGb, double pressureP95) {
        JsonObject stats = new JsonObject();
        stats.addProperty("sufficient_data", true);
        stats.addProperty("span_days", 7.5);
        stats.addProperty("sample_minutes", 10000);
        stats.addProperty("heap_used_gb_avg", peakGb * 0.9);
        stats.addProperty("heap_used_gb_p95", peakGb);
        stats.addProperty("heap_used_gb_peak", peakGb);
        stats.addProperty("heap_pressure_pct_avg", pressureP95 * 0.9);
        stats.addProperty("heap_pressure_pct_p95", pressureP95);
        return stats;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
