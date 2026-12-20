package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import dev.mcstatus.watchtower.core.analyze.RestartHygieneAdvisor;
import dev.mcstatus.watchtower.core.analyze.SafeRestartAdvisor;
import dev.mcstatus.watchtower.core.analyze.SecurityModScanner;
import dev.mcstatus.watchtower.core.analyze.WeeklyDigestBuilder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The Java advisors read their numbers and mod lists from the rulebook, not from constants. */
class LimitsReplaceConstantsTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");
    private static final String NOW_TEXT = "2026-07-28T19:00:00Z";

    private static Rulebook builtin() {
        return RulebookService.builtin().current();
    }

    private static LimitResolver builtinLimits() {
        return LimitResolver.bookOnly(builtin());
    }

    /** The built-in book with some numbers and lists swapped, as a pack or an edit would. */
    private static Rulebook bookWith(Map<String, Object> numbers, Map<String, List<String>> lists) {
        Rulebook b = builtin();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.putAll(numbers);
        Map<String, List<String>> ls = new LinkedHashMap<>(b.lists());
        ls.putAll(lists);
        return new Rulebook(b.id(), b.version(), b.rules(), nums, ls, b.text(), b.factsRead(),
                b.minWatchtower(), b.maxWatchtower());
    }

    private static LimitResolver withNumbers(Map<String, Object> numbers) {
        return LimitResolver.bookOnly(bookWith(numbers, Map.of()));
    }

    // ---- weekly digest -------------------------------------------------------------------

    private static int lowTpsMinutes(double tps, LimitResolver limits) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", "2026-07-27T12:00:00Z");
        row.addProperty("tps_avg", tps);
        row.addProperty("mspt_avg", 20.0);
        List<JsonObject> rows = new ArrayList<>(List.of(row));
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "healthy");
        scorecard.addProperty("grade_word", "Healthy");
        JsonObject entry = WeeklyDigestBuilder.build(new JsonObject(), scorecard, rows, null, "auto",
                new WeeklyDigestBuilder.Settings(true, 7, 8), NOW, limits);
        return entry.getAsJsonObject("performance").get("low_tps_minutes").getAsInt();
    }

    @Test
    void digestLowTpsFollowsLimit() {
        LimitResolver r = withNumbers(Map.of("limit.band.tps.warn", 17.0));
        assertEquals(1, lowTpsMinutes(16.9, r));
        assertEquals(0, lowTpsMinutes(17.5, r));
    }

    @Test
    void confMovesDigest() {
        LimitResolver r = new LimitResolver(builtin(), Map.of("TPS_WARN", "17"));
        assertEquals(1, lowTpsMinutes(16.9, r));
        assertEquals(0, lowTpsMinutes(17.1, r));
    }

    @Test
    void digestDefaultCutIsEighteen() {
        assertEquals(1, lowTpsMinutes(17.8, builtinLimits()));
        assertEquals(0, lowTpsMinutes(18.2, builtinLimits()));
    }

    // ---- gc advisor ----------------------------------------------------------------------

    private static JsonObject gcInput(double heap) {
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", heap);
        in.addProperty("gc_pause_pct_of_wall", 3);
        in.addProperty("mspt", 40);
        in.addProperty("flags_profile", "aikars");
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        return in;
    }

    @Test
    void gcHeapBoundFollowsLimit() {
        JsonObject byDefault = GcAdvisor.evaluate(gcInput(81), builtinLimits());
        assertFalse(GcAdvisor.VERDICT_HEAP_BOUND.equals(byDefault.get("verdict").getAsString()));

        JsonObject lowered = GcAdvisor.evaluate(gcInput(81),
                withNumbers(Map.of("limit.band.heap_pct.danger", 80.0)));
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, lowered.get("verdict").getAsString());
        assertTrue(lowered.has("recommend_action"));
        assertTrue(lowered.get("raise_gc_pressure_issue").getAsBoolean());
    }

    private static JsonObject zgcInput(int cpu) {
        JsonObject in = gcInput(60);
        in.addProperty("gc_pause_pct_of_wall", 12);
        in.addProperty("xmx_gb", 16);
        in.addProperty("cpu_count", cpu);
        return in;
    }

    @Test
    void gcZgcGateFollowsLimits() {
        assertTrue(GcAdvisor.evaluate(zgcInput(8), builtinLimits()).has("optional_zgc_flags"));
        assertFalse(GcAdvisor.evaluate(zgcInput(8), withNumbers(Map.of("limit.gc.zgc_min_gb", 32.0)))
                .has("optional_zgc_flags"));
        assertFalse(GcAdvisor.evaluate(zgcInput(8), withNumbers(Map.of("limit.gc.zgc_min_java", 25.0)))
                .has("optional_zgc_flags"));
        assertFalse(GcAdvisor.evaluate(zgcInput(8), withNumbers(Map.of("limit.gc.zgc_min_cores", 16.0)))
                .has("optional_zgc_flags"));
    }

    @Test
    void gcZgcSentenceTwinFollowsLimits() {
        String byDefault = GcAdvisor.evaluate(zgcInput(8), builtinLimits()).get("advice").getAsString();
        String raised = GcAdvisor.evaluate(zgcInput(8), withNumbers(Map.of("limit.gc.zgc_min_gb", 32.0)))
                .get("advice").getAsString();
        assertFalse(byDefault.equals(raised));
        String few = GcAdvisor.evaluate(zgcInput(4), builtinLimits()).get("advice").getAsString();
        String fewMoved = GcAdvisor.evaluate(zgcInput(4), withNumbers(Map.of("limit.gc.zgc_min_cores", 4.0)))
                .get("advice").getAsString();
        assertFalse(few.equals(fewMoved));
    }

    @Test
    void gcLargeHeapFollowsLimit() {
        JsonObject in = gcInput(60);
        in.addProperty("xmx_gb", 12);
        assertEquals("large_heap", GcAdvisor.evaluate(in, builtinLimits()).get("baseline_variant").getAsString());
        assertEquals("standard", GcAdvisor.evaluate(in, withNumbers(Map.of("limit.gc.large_heap_gb", 20.0)))
                .get("baseline_variant").getAsString());
    }

    @Test
    void classifierLargeHeapLineFollowsLimit() {
        java.util.List<String> args = java.util.List.of("-Xms12G", "-Xmx12G", "-XX:+UseG1GC",
                "-XX:G1NewSizePercent=30", "-XX:G1MaxNewSizePercent=40", "-XX:G1HeapRegionSize=8M",
                "-XX:G1ReservePercent=20", "-XX:InitiatingHeapOccupancyPercent=15", "-XX:+DisableExplicitGC",
                "-XX:+AlwaysPreTouch", "-XX:+UnlockExperimentalVMOptions", "-XX:G1MixedGCLiveThresholdPercent=90",
                "-XX:G1RSetUpdatingPauseTimePercent=5", "-XX:SurvivorRatio=32", "-XX:+PerfDisableSharedMem",
                "-XX:MaxTenuringThreshold=1", "-Daikars.new.flags=true", "-Dusing.aikars.flags=https://mcflags.emc.gs");
        String big = dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier.classify(args, 12.0, 12.0)
                .getAsJsonArray("missing_flags").toString();
        String std = dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier.classify(args, 12.0, 20.0)
                .getAsJsonArray("missing_flags").toString();
        org.junit.jupiter.api.Assertions.assertTrue(big.contains("G1ReservePercent=15"), big);
        org.junit.jupiter.api.Assertions.assertFalse(std.contains("G1ReservePercent=15"), std);
    }

    // ---- restart hygiene -----------------------------------------------------------------

    private static JsonObject stats(double heapP95) {
        JsonObject o = new JsonObject();
        o.addProperty("sample_minutes", 720);
        o.addProperty("gc_pause_pct_avg", 2.0);
        o.addProperty("heap_pressure_pct_p95", heapP95);
        return o;
    }

    private static JsonObject hygieneInput(double heapP95) {
        JsonObject cell = new JsonObject();
        cell.addProperty("dow", 3);
        cell.addProperty("hour_utc", 3);
        cell.addProperty("avg_players", 0.2);
        cell.addProperty("avg_mspt", 24.0);
        cell.addProperty("sample_minutes", 42);
        JsonArray hours = new JsonArray();
        hours.add(cell);
        JsonObject in = new JsonObject();
        in.addProperty("enabled", true);
        in.addProperty("now", NOW_TEXT);
        in.addProperty("uptime_sec", 40 * 3600);
        in.add("current_stats", stats(heapP95));
        in.add("prior_stats", stats(heapP95));
        in.add("hour_of_week", hours);
        return in;
    }

    @Test
    void restartHygieneSharesHeap() {
        JsonObject byDefault = RestartHygieneAdvisor.evaluate(hygieneInput(82), builtinLimits());
        assertFalse(byDefault.get("active").getAsBoolean());

        LimitResolver lowered = withNumbers(Map.of(
                "limit.band.heap_pct.warn", 80.0, "limit.band.heap_pct.danger", 80.0));
        JsonObject out = RestartHygieneAdvisor.evaluate(hygieneInput(82), lowered);
        assertTrue(out.get("active").getAsBoolean());
    }

    // ---- safe restart --------------------------------------------------------------------

    @Test
    void safeRestartDiskInclusive() {
        JsonObject in = new JsonObject();
        in.addProperty("now", NOW_TEXT);
        in.addProperty("backup_warn_days", 7);
        in.addProperty("disk_warn_pct", 85);
        in.addProperty("lookback_hours", 24);
        in.addProperty("backup_tracking_enabled", false);
        in.addProperty("disk_use_pct", 75);
        JsonObject r = SafeRestartAdvisor.evaluate(in, builtinLimits());
        boolean warn = false;
        for (var el : r.getAsJsonArray("reasons")) {
            if ("disk_warn".equals(el.getAsJsonObject().get("id").getAsString())) {
                warn = true;
            }
        }
        assertTrue(warn, "disk at exactly the warn value counts as warn: " + r);
    }

    // ---- lists ---------------------------------------------------------------------------

    private static JsonArray mods(String... ids) {
        JsonArray a = new JsonArray();
        for (String id : ids) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            a.add(m);
        }
        return a;
    }

    @Test
    void listsReplaceSets() {
        JsonArray mods = mods("foo", "irlandacore");
        LimitResolver listed = LimitResolver.bookOnly(
                bookWith(Map.of(), Map.of("list.mods.security_denylist", List.of("irlandacore"))));
        JsonArray byDefault = SecurityModScanner.scan(mods, listed);
        assertEquals(1, byDefault.size());
        assertEquals("irlandacore", byDefault.get(0).getAsJsonObject().get("mod_id").getAsString());

        LimitResolver custom = LimitResolver.bookOnly(
                bookWith(Map.of(), Map.of("list.mods.security_denylist", List.of("foo"))));
        JsonArray flags = SecurityModScanner.scan(mods, custom);
        assertEquals(1, flags.size());
        assertEquals("foo", flags.get(0).getAsJsonObject().get("mod_id").getAsString());
    }
}
