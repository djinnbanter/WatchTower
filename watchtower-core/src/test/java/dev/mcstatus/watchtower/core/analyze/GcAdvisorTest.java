package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GcAdvisorTest {

    @Test
    void healthyWhenHeapAndGcFine() {
        JsonObject r = GcAdvisor.evaluate(input(45, 2, 30, JvmFlagsClassifier.PROFILE_AIKARS), limits());
        assertEquals(GcAdvisor.VERDICT_HEALTHY, r.get("verdict").getAsString());
        assertFalse(r.get("raise_gc_pressure_issue").getAsBoolean());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertEquals(GcAdvisor.ACTION_KEEP, r.get("recommend_action").getAsString());
    }

    @Test
    void healthyDefaultOnJava21NeedsNoPaste() {
        JsonObject r = GcAdvisor.evaluate(input(45, 2, 30, JvmFlagsClassifier.PROFILE_DEFAULT), limits());
        assertEquals(GcAdvisor.VERDICT_HEALTHY, r.get("verdict").getAsString());
        assertEquals(GcAdvisor.ACTION_DEFAULTS_OK, r.get("recommend_action").getAsString());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertTrue(r.get("advice").getAsString().contains("Java 21 and newer run well on their default settings"));
    }

    @Test
    void noAdviceTextNamesCompactObjectHeaders() {
        String[] profiles = {"aikars", "g1_basic", "g1_bruce", "g1_meowice", "zgc", "zgc_meowice", "shenandoah",
                "graal_g1", "openj9", "default", "custom", "unknown"};
        String[] verdicts = {GcAdvisor.VERDICT_HEALTHY, GcAdvisor.VERDICT_HEAP_BOUND, GcAdvisor.VERDICT_GC_BOUND,
                GcAdvisor.VERDICT_SINGLE_THREAD};
        for (String p : profiles) {
            for (String v : verdicts) {
                JsonObject in = input(v.equals(GcAdvisor.VERDICT_HEAP_BOUND) ? 92 : 50,
                        v.equals(GcAdvisor.VERDICT_GC_BOUND) ? 15 : 2,
                        v.equals(GcAdvisor.VERDICT_SINGLE_THREAD) ? 80 : 30, p);
                in.addProperty("xmx_gb", 16);
                JsonObject r = GcAdvisor.evaluate(in, limits());
                String text = r.get("advice").getAsString() + r.get("recommended_flags") + r.get("optional_zgc_flags");
                assertFalse(text.contains("UseCompactObjectHeaders"), p + "/" + v);
                for (String dropped : new String[] {"ParallelRefProcEnabled", "MaxGCPauseMillis=200", "G1HeapWastePercent"}) {
                    assertFalse(r.get("recommended_flags").toString().contains(dropped), p + "/" + v + " " + dropped);
                }
            }
        }
        for (String snippet : new String[] {GcAdvisor.aikarsSnippet(true), GcAdvisor.aikarsSnippet(false)}) {
            assertFalse(snippet.contains("UseCompactObjectHeaders"));
            assertFalse(snippet.contains("ParallelRefProcEnabled"));
            assertFalse(snippet.contains("MaxGCPauseMillis"));
            assertFalse(snippet.contains("G1HeapWastePercent"));
        }
    }

    @Test
    void g1BasicListsMissingAndCompletesBaseline() {
        JsonObject in = input(40, 2, 30, JvmFlagsClassifier.PROFILE_G1_BASIC);
        JsonArray missing = new JsonArray();
        missing.add("AlwaysPreTouch");
        missing.add("InitiatingHeapOccupancyPercent=15");
        missing.add("aikars.marker");
        in.add("missing_flags", missing);
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.ACTION_COMPLETE_BASELINE, r.get("recommend_action").getAsString());
        assertFalse(r.get("recommended_flags").isJsonNull());
        assertTrue(r.get("missing_flags").getAsJsonArray().size() >= 2);
        assertTrue(r.get("advice").getAsString().contains("AlwaysPreTouch")
                || r.get("advice").getAsString().toLowerCase().contains("incomplete"));
    }

    @Test
    void heapBoundWhenPressureHigh() {
        JsonObject r = GcAdvisor.evaluate(input(92, 3, 40, JvmFlagsClassifier.PROFILE_AIKARS), limits());
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, r.get("verdict").getAsString());
        assertTrue(r.get("raise_gc_pressure_issue").getAsBoolean());
        assertTrue(r.get("advice").getAsString().toLowerCase().contains("memory")
                || r.get("advice").getAsString().toLowerCase().contains("heap"));
    }

    @Test
    void heapBoundNeedsHeapStrictlyAboveDanger() {
        // Danger is 90. The Desk band is strictly above, so exactly 90 is not heap bound on its own.
        assertNotEquals(GcAdvisor.VERDICT_HEAP_BOUND,
                GcAdvisor.resolveVerdict(90, 0, 10, false, false, limits()));
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND,
                GcAdvisor.resolveVerdict(90.1, 0, 10, false, false, limits()));
    }

    @Test
    void gcBoundWhenPauseHighAndHeapNotFull() {
        JsonObject in = input(50, 15, 40, JvmFlagsClassifier.PROFILE_DEFAULT);
        in.addProperty("xmx_gb", 8);
        in.addProperty("pause_source", "delta");
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.VERDICT_GC_BOUND, r.get("verdict").getAsString());
        assertTrue(r.get("raise_gc_pressure_issue").getAsBoolean());
        assertFalse(r.get("recommended_flags").isJsonNull());
        assertTrue(r.get("recommended_flags").getAsString().contains("UseG1GC"));
        assertFalse(r.get("recommended_flags").getAsString().contains("MaxGCPauseMillis=200"));
        assertFalse(r.get("recommended_flags").getAsString().contains("ParallelRefProcEnabled"));
        assertEquals(GcAdvisor.ACTION_ADOPT_BASELINE, r.get("recommend_action").getAsString());
    }

    @Test
    void gcBoundDoesNotRaiseIssueFromUptimeCumulativeAlone() {
        JsonObject in = input(50, 15, 40, JvmFlagsClassifier.PROFILE_DEFAULT);
        in.addProperty("pause_source", "uptime_cumulative");
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.VERDICT_GC_BOUND, r.get("verdict").getAsString());
        assertFalse(r.get("raise_gc_pressure_issue").getAsBoolean());
    }

    @Test
    void singleThreadBoundWhenMsptHighAndMemoryFine() {
        JsonObject r = GcAdvisor.evaluate(input(40, 2, 80, JvmFlagsClassifier.PROFILE_AIKARS), limits());
        assertEquals(GcAdvisor.VERDICT_SINGLE_THREAD, r.get("verdict").getAsString());
        assertFalse(r.get("raise_gc_pressure_issue").getAsBoolean());
        assertTrue(r.get("advice").getAsString().toLowerCase().contains("main game thread")
                || r.get("advice").getAsString().toLowerCase().contains("mod work")
                || r.get("advice").getAsString().toLowerCase().contains("mods"));
    }

    @Test
    void customProfileNeverGetsFlagShameIssue() {
        JsonObject r = GcAdvisor.evaluate(input(40, 2, 30, JvmFlagsClassifier.PROFILE_CUSTOM), limits());
        assertEquals(GcAdvisor.VERDICT_HEALTHY, r.get("verdict").getAsString());
        assertFalse(r.get("raise_gc_pressure_issue").getAsBoolean());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertEquals(GcAdvisor.ACTION_KEEP_ADVANCED, r.get("recommend_action").getAsString());
        assertTrue(r.get("advice").getAsString().toLowerCase().contains("custom")
                || r.get("advice").getAsString().toLowerCase().contains("advanced"));
    }

    @Test
    void meowiceHealthyStaysNeutralNoAikarOverwrite() {
        JsonObject r = GcAdvisor.evaluate(input(40, 2, 30, JvmFlagsClassifier.PROFILE_G1_MEOWICE), limits());
        assertEquals(GcAdvisor.VERDICT_HEALTHY, r.get("verdict").getAsString());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertEquals(GcAdvisor.ACTION_KEEP_ADVANCED, r.get("recommend_action").getAsString());
        assertTrue(r.get("advice").getAsString().toLowerCase().contains("meowice")
                || r.get("advice").getAsString().toLowerCase().contains("advanced"));
    }

    @Test
    void bruceHealthyStaysNeutral() {
        JsonObject r = GcAdvisor.evaluate(input(40, 2, 30, JvmFlagsClassifier.PROFILE_G1_BRUCE), limits());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertEquals(GcAdvisor.ACTION_KEEP_ADVANCED, r.get("recommend_action").getAsString());
        assertTrue(r.get("advice").getAsString().toLowerCase().contains("bruce")
                || r.get("advice").getAsString().toLowerCase().contains("advanced"));
    }

    @Test
    void largeHeapMismatchRecommendsOverrides() {
        JsonObject in = input(40, 2, 30, JvmFlagsClassifier.PROFILE_AIKARS);
        in.addProperty("large_heap_overrides_ok", false);
        in.addProperty("xmx_gb", 16);
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES, r.get("recommend_action").getAsString());
        assertFalse(r.get("recommended_flags").isJsonNull());
        assertTrue(r.get("recommended_flags").getAsString().contains("G1HeapRegionSize=16M"));
        assertTrue(r.get("advice").getAsString().contains("12G")
                || r.get("advice").getAsString().contains("≥12"));
        assertEquals("large_heap", r.get("baseline_variant").getAsString());
    }

    @Test
    void java21RequiredBeforeFlagsOnModernMc() {
        JsonObject in = input(40, 2, 30, JvmFlagsClassifier.PROFILE_DEFAULT);
        in.addProperty("java_major", 17);
        in.addProperty("mc_version", "1.21.1");
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.ACTION_FIX_JAVA_FIRST, r.get("recommend_action").getAsString());
        assertTrue(r.get("recommended_flags").isJsonNull());
        assertTrue(r.get("advice").getAsString().contains("Java 21"));
    }

    @Test
    void contextIncludesLoaderAndMc() {
        JsonObject in = input(40, 2, 30, JvmFlagsClassifier.PROFILE_G1_BASIC); // D13: plain defaults on Java 21 carry no context sentence, so this uses a profile whose advice does
        in.addProperty("mc_version", "1.21.1");
        in.addProperty("loader", "neoforge");
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertTrue(r.has("context"));
        assertEquals("1.21.1", r.getAsJsonObject("context").get("mc_version").getAsString());
        assertEquals("neoforge", r.getAsJsonObject("context").get("loader").getAsString());
        assertTrue(r.get("advice").getAsString().contains("NeoForge")
                || r.get("advice").getAsString().contains("1.21.1"));
    }

    @Test
    void aikarsSnippetUsesPaperIhop20OnLarge() {
        String s = GcAdvisor.aikarsSnippet(true);
        assertTrue(s.contains("InitiatingHeapOccupancyPercent=20"));
        assertTrue(s.contains("G1HeapRegionSize=16M"));
        assertFalse(s.toLowerCase().contains("meowice"));
        assertFalse(s.contains("CompilerConfiguration"));
    }

    @Test
    void aikarBaselineGapsDetectsMissingPretouch() {
        JsonObject gaps = JvmFlagsClassifier.aikarBaselineGaps(
                List.of("-Xms8G", "-Xmx8G", "-XX:+UseG1GC",
                        "-XX:G1NewSizePercent=30", "-XX:G1MaxNewSizePercent=40",
                        "-XX:G1HeapRegionSize=8M", "-XX:InitiatingHeapOccupancyPercent=15",
                        "-XX:+DisableExplicitGC"),
                8.0);
        JsonArray missing = gaps.getAsJsonArray("missing_flags");
        boolean found = false;
        for (int i = 0; i < missing.size(); i++) {
            if ("AlwaysPreTouch".equals(missing.get(i).getAsString())) {
                found = true;
                break;
            }
        }
        assertTrue(found);
        assertTrue(gaps.getAsJsonObject("flags_coverage").get("expected").getAsInt() >= 10);
    }

    @Test
    void buildJvmHealthMergesCollector() {
        JsonObject sample = new JsonObject();
        sample.addProperty("java_version", "21.0.2");
        sample.addProperty("java_major", 21);
        sample.addProperty("sampled_at", "2026-07-20T00:00:00Z");
        JsonObject flags = new JsonObject();
        flags.addProperty("flags_profile", JvmFlagsClassifier.PROFILE_DEFAULT);
        flags.addProperty("xms_equals_xmx", true);
        flags.addProperty("large_heap_overrides_ok", true);
        flags.addProperty("xmx_gb", 8);
        JsonArray missing = new JsonArray();
        missing.add("UseG1GC");
        missing.add("AlwaysPreTouch");
        flags.add("missing_flags", missing);
        sample.add("flags", flags);
        JsonObject heap = new JsonObject();
        heap.addProperty("pressure_pct", 50);
        heap.addProperty("used_mb", 4096);
        heap.addProperty("max_mb", 8192);
        sample.add("heap", heap);
        JsonObject gc = new JsonObject();
        gc.addProperty("pause_pct_of_wall", 2.0);
        sample.add("jvm_gc", gc);
        sample.addProperty("current_flags", "-Xmx8G -XX:+UseG1GC");
        sample.addProperty("flags_source", "runtime_mxbean");

        JsonObject advisorIn = new JsonObject();
        advisorIn.addProperty("mc_version", "1.21.1");
        advisorIn.addProperty("loader", "neoforge");
        JsonObject health = GcAdvisor.buildJvmHealth(sample, advisorIn, limits());
        assertEquals(GcAdvisor.VERDICT_HEALTHY, health.get("verdict").getAsString());
        assertEquals(JvmFlagsClassifier.PROFILE_DEFAULT, health.get("flags_profile").getAsString());
        assertEquals(GcAdvisor.ACTION_DEFAULTS_OK, health.get("recommend_action").getAsString());
        assertTrue(health.get("recommended_flags").isJsonNull());
        assertTrue(health.has("context"));
        assertTrue(health.has("missing_flags"));
        assertEquals("-Xmx8G -XX:+UseG1GC", health.get("current_flags").getAsString());
        assertEquals("runtime_mxbean", health.get("flags_source").getAsString());
        assertTrue(health.has("missing_flags_paste"));
        assertTrue(health.getAsJsonArray("missing_flags_paste").size() == 0);
    }

    /** R64 T11 (ANA-09): with four cores neither the recommendation nor the advice text offers ZGC. */
    @Test
    void gcBoundTextAgreesWithRecommendation() {
        LimitResolver limits = limits();
        GcAdvisor.Recommendation reco = GcAdvisor.resolveRecommendation(GcAdvisor.VERDICT_GC_BOUND,
                JvmFlagsClassifier.PROFILE_AIKARS, 21, "1.21.1", "neoforge", 20, true, true, 15, 4,
                new JsonArray(), limits);
        assertNull(reco.optionalZgcFlags, "four cores: no ZGC flags");
        assertNotEquals(GcAdvisor.ACTION_OPTIONAL_ZGC, reco.action);
        String text = GcAdvisor.buildAdvice(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                "1.21.1", "neoforge", 20, true, true, 50, 15, 4, reco, limits);
        assertFalse(text.contains("ZGC"), text);
        GcAdvisor.Recommendation many = GcAdvisor.resolveRecommendation(GcAdvisor.VERDICT_GC_BOUND,
                JvmFlagsClassifier.PROFILE_AIKARS, 21, "1.21.1", "neoforge", 20, true, true, 15, 8,
                new JsonArray(), limits);
        String manyText = GcAdvisor.buildAdvice(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                "1.21.1", "neoforge", 20, true, true, 50, 15, 8, many, limits);
        assertTrue(manyText.contains("ZGC"), manyText);
    }

    /** R64 T11 (ANA-09): the gate condition is written once; the action decision calls it. */
    @Test
    void oneFrozenGate() throws Exception {
        java.nio.file.Path src = java.nio.file.Path.of(
                "src/main/java/dev/mcstatus/watchtower/core/analyze/GcAdvisor.java");
        if (!java.nio.file.Files.isRegularFile(src)) {
            src = java.nio.file.Path.of("watchtower-core").resolve(src);
        }
        String code = java.nio.file.Files.readString(src);
        int gates = code.split("limit\\.gc\\.zgc_min_gb", -1).length - 1;
        assertEquals(1, gates, "the ZGC gate condition is written once");
    }

    // ---- R8 Task 8: sentence pins (written against the old code) ----

    private static GcAdvisor.Recommendation rec(String action) {
        return new GcAdvisor.Recommendation(action, null, null, new JsonArray(), false);
    }

    private static GcAdvisor.Recommendation recGaps(String action, String... missing) {
        JsonArray a = new JsonArray();
        for (String m : missing) {
            a.add(m);
        }
        return new GcAdvisor.Recommendation(action, null, null, a, true);
    }

    private static String adv(String verdict, String profile, int java, String mc, String loader,
                              double xmx, boolean xmsEq, boolean largeOk, double heap, double pause,
                              int cpu, GcAdvisor.Recommendation r) {
        return GcAdvisor.buildAdvice(verdict, profile, java, mc, loader, xmx, xmsEq, largeOk, heap, pause, cpu, r);
    }

    private static final String CTX = "Forge, Minecraft 1.20.1, Java 17, 6G memory";
    private static final String HEAP_CORE = "Java’s memory limit is nearly full (92% used). Give the server a higher -Xmx, or look for a memory leak. "
            + "Tweaking GC flags alone will not help when memory is already maxed out.";
    private static final String ST_CORE = "Memory looks fine right now — Java is not struggling to clean up "
            + "(about 40% full, cleanup busy ~2% of the time). "
            + "Lag is more likely from mods or world work on the main game thread. "
            + "Profile with Spark; buying more RAM will not fix this.";
    private static final String GC_BASE = "Java is spending about 15% of its time cleaning up memory, but the memory limit itself is not full. "
            + "Buying more RAM usually will not help — fix the launch flags first. ";

    private static String heapCore(GcAdvisor.Recommendation r) {
        return adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, -1, null, null,
                Double.NaN, true, true, 91.6, 3, 0, r);
    }

    private static String heapCtx(GcAdvisor.Recommendation r) {
        return adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, 17, "1.20.1", "forge",
                6.4, true, true, 91.6, 3, 0, r);
    }

    private static String stCore(GcAdvisor.Recommendation r, boolean ctx) {
        return adv(GcAdvisor.VERDICT_SINGLE_THREAD, JvmFlagsClassifier.PROFILE_DEFAULT,
                ctx ? 17 : -1, ctx ? "1.20.1" : null, ctx ? "forge" : null,
                ctx ? 6.4 : Double.NaN, true, true, 40, 2, 0, r);
    }

    private static String healthy(String profile, boolean xmsEq, boolean largeOk) {
        return adv(GcAdvisor.VERDICT_HEALTHY, profile, 21, null, null, 8, xmsEq, largeOk, 40, 2, 0, rec("none"));
    }

    private static String healthyJava(int java, String mc) {
        return adv(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_DEFAULT, java, mc, null, 8, true, true, 40, 2, 0, rec("none"));
    }

    private static String healthyReco(String profile, int java, String mc, String loader, double xmx,
                                      boolean largeOk, GcAdvisor.Recommendation r) {
        return adv(GcAdvisor.VERDICT_HEALTHY, profile, java, mc, loader, xmx, true, largeOk, 40, 2, 0, r);
    }

    private static String gcBound(String profile, double xmx, boolean largeOk, int java, int cpu) {
        return adv(GcAdvisor.VERDICT_GC_BOUND, profile, java, null, null, xmx, true, largeOk, 50, 15, cpu, rec("none"));
    }

    private static String gcReco(GcAdvisor.Recommendation r) {
        return adv(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, 21, null, null, 8, true, true, 50, 15, 0, r);
    }

    @Test
    void pinJavaTips() {
        assertEquals("Install Java 21 before changing launch flags (Minecraft 1.20.5+ / current NeoForge need it).",
                adv(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_DEFAULT, 17, "1.21.1", null, 8, true, true, 40, 2, 0,
                        rec(GcAdvisor.ACTION_FIX_JAVA_FIRST)));
        assertEquals("Install Java 21 before changing launch flags (Minecraft 1.20.5+ / current NeoForge need it).",
                healthyJava(17, "1.21.1"));
        assertEquals("Install Java 17 or newer before changing launch flags for this Minecraft version.",
                healthyJava(11, "1.19.2"));
    }

    @Test
    void pinHeapBoundCoreAndUnknownNumber() {
        assertEquals(HEAP_CORE, heapCore(rec("none")));
        String nan = adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, 21, null, null,
                Double.NaN, true, true, Double.NaN, 3, 0, rec("none"));
        assertEquals("Java’s memory limit is nearly full (?% used). Give the server a higher -Xmx, or look for a memory leak. "
                + "Tweaking GC flags alone will not help when memory is already maxed out.", nan);
    }

    @Test
    void pinHeapBoundTails() {
        String free = " After you free memory headroom, the Aikar / flags.sh set below is still the right baseline";
        assertEquals(HEAP_CORE + free + ".", heapCore(rec(GcAdvisor.ACTION_ADOPT_BASELINE)));
        assertEquals(HEAP_CORE + free + " for " + CTX + ".", heapCtx(rec(GcAdvisor.ACTION_COMPLETE_BASELINE)));
        assertEquals(HEAP_CORE + free + ".", heapCore(rec(GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES)));
        assertEquals(HEAP_CORE + " You are already on WatchTower’s recommended Aikar / flags.sh setup.",
                heapCore(rec(GcAdvisor.ACTION_KEEP)));
        assertEquals(HEAP_CORE + " You are already on WatchTower’s recommended Aikar / flags.sh setup for " + CTX + ".",
                heapCtx(rec(GcAdvisor.ACTION_KEEP)));
    }

    @Test
    void pinContextLeadLoaders() {
        String keep = HEAP_CORE + " You are already on WatchTower’s recommended Aikar / flags.sh setup for ";
        assertEquals(keep + "Fabric.", adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, -1, null, "fabric",
                Double.NaN, true, true, 91.6, 3, 0, rec(GcAdvisor.ACTION_KEEP)));
        assertEquals(keep + "NeoForge, Minecraft 1.21.1, Java 21, 16G memory.",
                adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, 21, "1.21.1", "neoforge",
                        16, true, true, 91.6, 3, 0, rec(GcAdvisor.ACTION_KEEP)));
        assertEquals(keep + "Paper-family.", adv(GcAdvisor.VERDICT_HEAP_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, -1, null, "purpur",
                Double.NaN, true, true, 91.6, 3, 0, rec(GcAdvisor.ACTION_KEEP)));
    }

    @Test
    void pinSingleThreadCoreAndTails() {
        assertEquals(ST_CORE, stCore(rec("none"), false));
        String adopt = " WatchTower’s best starting setup for this server is the Aikar / flags.sh G1 set below";
        assertEquals(ST_CORE + adopt + ".", stCore(rec(GcAdvisor.ACTION_ADOPT_BASELINE), false));
        assertEquals(ST_CORE + adopt + " (" + CTX + ").", stCore(rec(GcAdvisor.ACTION_ADOPT_BASELINE), true));
        assertEquals(ST_CORE + " WatchTower recommends completing the Aikar / flags.sh G1 set.",
                stCore(rec(GcAdvisor.ACTION_COMPLETE_BASELINE), false));
        assertEquals(ST_CORE + " Missing flags worth adding: AlwaysPreTouch and ParallelRefProcEnabled.",
                stCore(recGaps(GcAdvisor.ACTION_COMPLETE_BASELINE, "AlwaysPreTouch", "aikars.marker", "ParallelRefProcEnabled"), false));
        assertEquals(ST_CORE + " Missing flags worth adding: A, B, and C.",
                stCore(recGaps(GcAdvisor.ACTION_COMPLETE_BASELINE, "A", "B", "C", "D"), false));
        assertEquals(ST_CORE + " Missing flags worth adding: OnlyOne.",
                stCore(recGaps(GcAdvisor.ACTION_COMPLETE_BASELINE, "OnlyOne"), false));
        assertEquals(ST_CORE + " WatchTower recommends completing the Aikar / flags.sh G1 set.",
                stCore(recGaps(GcAdvisor.ACTION_COMPLETE_BASELINE, "aikars.marker"), false));
        assertEquals(ST_CORE + " Aikar's original post suggests larger regions for heaps over 12G. If old-gen collections go up afterwards, go back to the base flags.",
                stCore(rec(GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES), false));
        assertEquals(ST_CORE + " You are already on WatchTower’s recommended Aikar / flags.sh setup.",
                stCore(rec(GcAdvisor.ACTION_KEEP), false));
        assertEquals(ST_CORE + " Keep your current advanced/custom setup if the server feels smooth"
                + " — WatchTower will not replace it with the Temurin Aikar default.",
                stCore(rec(GcAdvisor.ACTION_KEEP_ADVANCED), false));
        assertEquals(ST_CORE + " On this large heap with busy cleanup, Generational ZGC is an optional next step"
                + " after measuring with Spark — not a must-switch.",
                stCore(rec(GcAdvisor.ACTION_OPTIONAL_ZGC), false));
        assertEquals(ST_CORE, stCore(rec(GcAdvisor.ACTION_FIX_JAVA_FIRST), false));
    }

    @Test
    void pinHealthyBaselineSentences() {
        String d = "You are on plain default Java settings. WatchTower’s best starting setup for this server is the Aikar / flags.sh G1 set below";
        String p = JvmFlagsClassifier.PROFILE_DEFAULT;
        assertEquals(d + ".", healthyReco(p, -1, null, null, Double.NaN, true, rec(GcAdvisor.ACTION_ADOPT_BASELINE)));
        assertEquals(d + " (" + CTX + ").", healthyReco(p, 17, "1.20.1", "forge", 6.4, true, rec(GcAdvisor.ACTION_ADOPT_BASELINE)));
        assertEquals(d + ". Missing from your launch args: A and B.",
                healthyReco(p, -1, null, null, Double.NaN, true, recGaps(GcAdvisor.ACTION_ADOPT_BASELINE, "A", "B")));
        assertEquals(d + " (" + CTX + "). Missing from your launch args: A.",
                healthyReco(p, 17, "1.20.1", "forge", 6.4, true, recGaps(GcAdvisor.ACTION_ADOPT_BASELINE, "A")));

        String c = "G1 is on, but the recommended Aikar / flags.sh tuning is incomplete";
        String g1 = JvmFlagsClassifier.PROFILE_G1_BASIC;
        assertEquals(c + ". Use the full set below on the next restart.",
                healthyReco(g1, -1, null, null, Double.NaN, true, rec(GcAdvisor.ACTION_COMPLETE_BASELINE)));
        assertEquals(c + " for " + CTX + ". Worth adding: A, B, and C. Use the full set below on the next restart.",
                healthyReco(g1, 17, "1.20.1", "forge", 6.4, true, recGaps(GcAdvisor.ACTION_COMPLETE_BASELINE, "A", "B", "C")));
        assertEquals("Aikar-style flags are present, but this 12G+ server still uses small-server region settings. "
                + "Apply the large-heap set below on the next restart.",
                healthyReco(JvmFlagsClassifier.PROFILE_AIKARS, 21, null, null, 16, false, rec(GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES)));
    }

    @Test
    void pinGcBoundSentences() {
        String d = GC_BASE + "Use the recommended Aikar / flags.sh G1 set below (same start and max memory)";
        assertEquals(d + ". Optional check: /spark gcmonitor.", gcBound(JvmFlagsClassifier.PROFILE_DEFAULT, 8, true, 21, 0));
        assertEquals(d + " with the large-server (12G+) extras. Optional check: /spark gcmonitor.",
                gcBound(JvmFlagsClassifier.PROFILE_G1_BASIC, 16, false, 21, 0));
        assertEquals(d + ". Optional check: /spark gcmonitor.", gcBound(JvmFlagsClassifier.PROFILE_G1_BASIC, 16, true, 21, 0));
        assertEquals(GC_BASE + "This server has a large memory limit (12G+) but still uses the small-server "
                + "Aikar settings. Switch to the 12G+ recommended set on the next restart "
                + "(bigger regions, higher young-gen %).", gcBound(JvmFlagsClassifier.PROFILE_AIKARS, 16, false, 21, 0));
        String adv = GC_BASE + "You are already on advanced/custom Java flags — WatchTower will not replace them. "
                + "Check /spark gcmonitor, and only change the collector after measuring.";
        assertEquals(adv, gcBound(JvmFlagsClassifier.PROFILE_CUSTOM, 8, true, 21, 0));
        assertEquals(adv, gcBound(JvmFlagsClassifier.PROFILE_OPENJ9, 8, true, 21, 0));
        String zgc = GC_BASE + "On Java 21 with a large memory limit you can try Generational ZGC "
                + "(-XX:+UseZGC -XX:+ZGenerational) with matching start/max memory.";
        // R64 T11 (ANA-09): four cores is under the ZGC gate, so the text no longer offers ZGC and then says skip it.
        assertEquals(GC_BASE + "Optional check before changing collectors: /spark gcmonitor.",
                gcBound(JvmFlagsClassifier.PROFILE_AIKARS, 16, true, 21, 4));
        assertEquals(zgc + " Some large hosts use ZGC at 32G+ with many cores (MeowIce); measure before switching.",
                gcBound(JvmFlagsClassifier.PROFILE_AIKARS, 16, true, 21, 0));
        assertEquals(zgc + " Some large hosts use ZGC at 32G+ with many cores (MeowIce); measure before switching.",
                gcBound(JvmFlagsClassifier.PROFILE_AIKARS, 16, true, 21, 8));
        assertEquals(GC_BASE + "Optional check before changing collectors: /spark gcmonitor.",
                gcBound(JvmFlagsClassifier.PROFILE_AIKARS, 8, true, 21, 0));
        assertEquals(GC_BASE + "Optional check before changing collectors: /spark gcmonitor.",
                gcBound(JvmFlagsClassifier.PROFILE_UNKNOWN, 16, true, 21, 0));
    }

    @Test
    void pinDefaultsOkSentences() {
        String ok = "You are on plain default Java settings. Java 21 and newer run well on their default settings. "
                + "Only add tuned flags if Spark shows long garbage collection pauses.";
        assertEquals(ok, healthyReco(JvmFlagsClassifier.PROFILE_DEFAULT, 21, null, null, 8, true,
                rec(GcAdvisor.ACTION_DEFAULTS_OK)));
        String tail = " Java 21 and newer run well on their default settings. Only add tuned flags if Spark shows long garbage collection pauses.";
        assertEquals(HEAP_CORE + tail, heapCore(rec(GcAdvisor.ACTION_DEFAULTS_OK)));
        assertEquals(ST_CORE + tail, stCore(rec(GcAdvisor.ACTION_DEFAULTS_OK), false));
    }

    @Test
    void pinGcBoundWorthAdding() {
        String core = GC_BASE + "Use the recommended Aikar / flags.sh G1 set below (same start and max memory). Optional check: /spark gcmonitor.";
        assertEquals(core, gcReco(rec(GcAdvisor.ACTION_ADOPT_BASELINE)));
        assertEquals(core + " Worth adding: A and B.", gcReco(recGaps(GcAdvisor.ACTION_ADOPT_BASELINE, "A", "B")));
    }

    @Test
    void pinHealthySentences() {
        assertEquals("Set start memory (-Xms) equal to max memory (-Xmx) on a dedicated server. "
                + "Memory and cleanup look otherwise fine.", healthy(JvmFlagsClassifier.PROFILE_AIKARS, false, true));
        assertEquals("You are on plain default Java settings. Consider the recommended Aikar / flags.sh set "
                + "(matching start/max memory). "
                + "Memory and cleanup look fine right now.", healthy(JvmFlagsClassifier.PROFILE_DEFAULT, true, true));
        assertEquals("Basic G1 cleanup is on, but the full Aikar / flags.sh tuning is incomplete. "
                + "Use the recommended set on the next restart for smoother memory cleanup.", healthy(JvmFlagsClassifier.PROFILE_G1_BASIC, true, true));
        assertEquals("Aikar-style flags are present, but this 12G+ server still uses small-server region settings. "
                + "Apply the 12G+ recommended set on the next restart.", healthy(JvmFlagsClassifier.PROFILE_AIKARS, true, false));
        assertEquals("Launch flags look good (Aikar / flags.sh). If the server still lags, it is likely "
                + "mods or world work — not memory cleanup.", healthy(JvmFlagsClassifier.PROFILE_AIKARS, true, true));
        assertEquals("Advanced G1 settings (Bruce-style) detected. Keep them if the server feels smooth — "
                + "WatchTower will not force a different pause goal.", healthy(JvmFlagsClassifier.PROFILE_G1_BRUCE, true, true));
        assertEquals("MeowIce-style G1 settings detected. Keep them if the server feels smooth. "
                + "WatchTower’s default recommendation for Temurin Java 21 remains Aikar / flags.sh.", healthy(JvmFlagsClassifier.PROFILE_G1_MEOWICE, true, true));
        String zgc = "Low-pause ZGC is in use. If TPS feels fine, keep it. Do not switch back to G1 without measuring.";
        assertEquals(zgc, healthy(JvmFlagsClassifier.PROFILE_ZGC, true, true));
        assertEquals(zgc, healthy(JvmFlagsClassifier.PROFILE_ZGC_MEOWICE, true, true));
        assertEquals("Shenandoah cleanup is in use. Many Minecraft hosts prefer G1 or ZGC — "
                + "keep Shenandoah only if measured cleanup stays healthy.", healthy(JvmFlagsClassifier.PROFILE_SHENANDOAH, true, true));
        assertEquals("Graal with G1 detected. Keep it if the server feels smooth; "
                + "measure carefully before changing collectors.", healthy(JvmFlagsClassifier.PROFILE_GRAAL_G1, true, true));
        assertEquals("OpenJ9 detected — it uses a different memory system. "
                + "Do not paste HotSpot Aikar flags into it blindly.", healthy(JvmFlagsClassifier.PROFILE_OPENJ9, true, true));
        assertEquals("Custom Java flags detected — WatchTower will not replace them. "
                + "Use Spark’s GC tools if you notice stuttering from memory cleanup.", healthy(JvmFlagsClassifier.PROFILE_CUSTOM, true, true));
        assertEquals("Memory and cleanup look fine — lag is more likely from mods or world work, not RAM.",
                healthy(JvmFlagsClassifier.PROFILE_UNKNOWN, true, true));
    }

    @Test
    void pinSnippetsExact() {
        String rest = "-XX:G1MixedGCCountTarget=4 "
                + "-XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 "
                + "-XX:SurvivorRatio=32 -XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1 "
                + "-Dusing.aikars.flags=https://mcflags.emc.gs -Daikars.new.flags=true";
        String base = "-XX:+UseG1GC -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch ";
        String large = "-XX:G1NewSizePercent=40 -XX:G1MaxNewSizePercent=50 -XX:G1HeapRegionSize=16M "
                + "-XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20 ";
        String std = "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M "
                + "-XX:G1ReservePercent=20 -XX:InitiatingHeapOccupancyPercent=15 ";
        assertEquals("-Xms12G -Xmx12G " + base + large + rest, GcAdvisor.aikarsSnippet(true));
        assertEquals("-Xms8G -Xmx8G " + base + std + rest, GcAdvisor.aikarsSnippet(false));
        assertEquals("-Xms16G -Xmx16G " + base + large + rest, GcAdvisor.aikarsSnippetForHeapGb(16.4));
        assertEquals("-Xms6G -Xmx6G " + base + std + rest, GcAdvisor.aikarsSnippetForHeapGb(6.4));
        assertEquals("-Xms8G -Xmx8G " + base + std + rest, GcAdvisor.aikarsSnippetForHeapGb(Double.NaN));
        assertEquals("-Xms8G -Xmx8G " + base + std + rest, GcAdvisor.aikarsSnippetForHeapGb(0));
        assertEquals("-Xms1G -Xmx1G " + base + std + rest, GcAdvisor.aikarsSnippetForHeapGb(0.4));
    }

    @Test
    void pinBaselineNameAndOptionalZgcFlags() {
        JsonObject in = input(50, 15, 40, JvmFlagsClassifier.PROFILE_G1_BRUCE);
        in.addProperty("xmx_gb", 16.4);
        in.addProperty("pause_source", "delta");
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals("Aikar / flags.sh G1", r.get("baseline_name").getAsString());
        assertEquals(GcAdvisor.ACTION_OPTIONAL_ZGC, r.get("recommend_action").getAsString());
        assertEquals("-Xms16G -Xmx16G -XX:+UseZGC -XX:+ZGenerational", r.get("optional_zgc_flags").getAsString());
    }

    private static JsonObject input(double heap, double pause, double mspt, String profile) {
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", heap);
        in.addProperty("gc_pause_pct_of_wall", pause);
        in.addProperty("mspt", mspt);
        in.addProperty("flags_profile", profile);
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        return in;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
