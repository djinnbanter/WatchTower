package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 T7: the ZGC gate and the seven GC actions are decided by {@code advice.gc.*} rules. The frozen matrix
 * ({@code frozenRecommendation}, {@code frozenZgcGate}) is the reference every rule answer is compared with.
 * The ZGC twin tests use the Aikar profile, because the sentence twin reaches its ZGC branch only there.
 */
class GcActionTest {

    private static final String MC = "1.21.1";
    private static final String LOADER = "neoforge";

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static Rulebook builtin() {
        return RulebookService.builtin().current();
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(builtin());
    }

    private static LimitResolver withNumbers(Map<String, Object> numbers) {
        Rulebook b = builtin();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.putAll(numbers);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    private static AdviceDecision gate(String verdict, String profile, int java, double xmx, int cpu,
                                       LimitResolver l) {
        return GcAdvisor.zgcDecision(verdict, profile, java, MC, LOADER, xmx, cpu, l);
    }

    private static AdviceDecision action(String verdict, String profile, int java, String mc, double xmx,
                                         boolean xmsEq, boolean largeOk, int cpu, JsonArray missing) {
        return GcAdvisor.actionDecision(verdict, profile, java, mc, LOADER, xmx, xmsEq, largeOk, 12, cpu, missing,
                limits());
    }

    private static AdviceDecision action(String verdict, String profile, int java, double xmx, boolean xmsEq,
                                         boolean largeOk, int cpu) {
        return action(verdict, profile, java, MC, xmx, xmsEq, largeOk, cpu, new JsonArray());
    }

    private static void expect(String ruleId, String action, AdviceDecision d) {
        assertEquals(ruleId, d.ruleId(), d.toString());
        assertEquals(action, d.action());
        assertFalse(d.fromFallback());
    }

    private static JsonObject gcBoundInput(String profile, double xmx, int cpu) {
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 60);
        in.addProperty("gc_pause_pct_of_wall", 12);
        in.addProperty("mspt", 30);
        in.addProperty("flags_profile", profile);
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", xmx);
        in.addProperty("cpu_count", cpu);
        return in;
    }

    // ---- the ZGC gate ----------------------------------------------------------------------

    @Test
    void zgcNeedsSixteenGb() {
        AdviceDecision low = gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 15, 8,
                limits());
        assertFalse(GcAdvisor.zgcEligible(low), low.toString());
        AdviceDecision ok = gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, 8,
                limits());
        assertTrue(GcAdvisor.zgcEligible(ok), ok.toString());
        assertEquals("advice.gc.optional-zgc", ok.ruleId());
        // The pasted text, end to end.
        JsonObject r15 = GcAdvisor.evaluate(gcBoundInput(JvmFlagsClassifier.PROFILE_AIKARS, 15, 8), limits());
        assertFalse(r15.has("optional_zgc_flags"));
        JsonObject r16 = GcAdvisor.evaluate(gcBoundInput(JvmFlagsClassifier.PROFILE_AIKARS, 16, 8), limits());
        assertTrue(r16.get("optional_zgc_flags").getAsString().contains("-XX:+UseZGC"));
    }

    @Test
    void zgcNeedsGcBound() {
        for (String v : List.of(GcAdvisor.VERDICT_HEAP_BOUND, GcAdvisor.VERDICT_SINGLE_THREAD,
                GcAdvisor.VERDICT_HEALTHY)) {
            assertFalse(GcAdvisor.zgcEligible(gate(v, JvmFlagsClassifier.PROFILE_AIKARS, 21, 32, 16, limits())), v);
        }
        assertTrue(GcAdvisor.zgcEligible(gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                32, 16, limits())));
    }

    @Test
    void zgcReadsLimitNotSixteen() {
        LimitResolver twenty = withNumbers(Map.of("limit.gc.zgc_min_gb", 20.0));
        assertFalse(GcAdvisor.zgcEligible(gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                16, 8, twenty)));
        assertFalse(GcAdvisor.zgcEligible(gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                19.9, 8, twenty)));
        AdviceDecision at20 = gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 20, 8,
                twenty);
        assertTrue(GcAdvisor.zgcEligible(at20));
        assertFalse(at20.fromFallback());
        LimitResolver ten = withNumbers(Map.of("limit.gc.zgc_min_gb", 10.0));
        AdviceDecision at12 = gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 12, 8, ten);
        assertTrue(GcAdvisor.zgcEligible(at12));
        assertFalse(at12.fromFallback());
    }

    @Test
    void zgcGateOtherInputs() {
        String gcb = GcAdvisor.VERDICT_GC_BOUND;
        // Java 20 is under the limit; four cores are under the cores limit; zero cores means unknown.
        assertFalse(GcAdvisor.zgcEligible(gate(gcb, JvmFlagsClassifier.PROFILE_AIKARS, 20, 16, 8, limits())));
        assertFalse(GcAdvisor.zgcEligible(gate(gcb, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, 4, limits())));
        assertTrue(GcAdvisor.zgcEligible(gate(gcb, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, 0, limits())));
        assertFalse(GcAdvisor.zgcEligible(gate(gcb, JvmFlagsClassifier.PROFILE_AIKARS, 21, Double.NaN, 8,
                limits())));
        // The profile set is aikars, g1_basic, g1_bruce, default.
        for (String p : List.of("aikars", "g1_basic", "g1_bruce", "default")) {
            assertTrue(GcAdvisor.zgcEligible(gate(gcb, p, 21, 16, 8, limits())), p);
        }
        for (String p : List.of("zgc", "custom", "unknown", "g1_meowice", "openj9", "AIKARS", "weird")) {
            assertFalse(GcAdvisor.zgcEligible(gate(gcb, p, 21, 16, 8, limits())), p);
        }
    }

    // ---- D5: the Java check reads a fact, not wording ---------------------------------------

    @Test
    void localTextOverrideDoesNotTurnOffFixJavaFirst() {
        Map<String, String> text = new HashMap<>(builtin().text());
        text.put("text.advice.gc.java21_needed", "Please update Java to 21 first.");
        RulebookText.install(new Rulebook("t", "1", List.of(), Map.of(), Map.of(), text, Set.of()));
        JsonObject in = gcBoundInput(JvmFlagsClassifier.PROFILE_AIKARS, 8, 8);
        in.addProperty("java_major", 17);
        in.addProperty("mc_version", MC);
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.ACTION_FIX_JAVA_FIRST, r.get("recommend_action").getAsString());
        assertEquals("Please update Java to 21 first.", r.get("advice").getAsString());
        assertTrue(r.get("recommended_flags").isJsonNull());
    }

    // ---- one test per action ----------------------------------------------------------------

    @Test
    void fixJavaFirst() {
        expect("advice.gc.fix-java-first", GcAdvisor.ACTION_FIX_JAVA_FIRST,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 17, 8, true, true, 8));
        // Java 17 is fine for Minecraft 1.19.4.
        assertEquals(GcAdvisor.ACTION_KEEP, action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS,
                17, "1.19.4", 8, true, true, 8, new JsonArray()).action());
        // Java 16 is too old even for 1.19.4.
        assertEquals(GcAdvisor.ACTION_FIX_JAVA_FIRST, action(GcAdvisor.VERDICT_HEALTHY,
                JvmFlagsClassifier.PROFILE_AIKARS, 16, "1.19.4", 8, true, true, 8, new JsonArray()).action());
        // It wins over every other step, a custom profile included.
        expect("advice.gc.fix-java-first", GcAdvisor.ACTION_FIX_JAVA_FIRST,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_CUSTOM, 17, 16, true, true, 8));
    }

    @Test
    void adoptBaseline() {
        expect("advice.gc.defaults-ok", GcAdvisor.ACTION_DEFAULTS_OK,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_DEFAULT, 21, 8, true, true, 8));
        expect("advice.gc.adopt-baseline", GcAdvisor.ACTION_ADOPT_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_UNKNOWN, 21, 8, true, true, 8));
        // Gaps do not turn it into complete_baseline for these two profiles; on Java 21 plain defaults they are not shown.
        JsonArray gaps = new JsonArray();
        gaps.add("Xmx");
        expect("advice.gc.defaults-ok", GcAdvisor.ACTION_DEFAULTS_OK,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_DEFAULT, 21, MC, 8, true, true, 8,
                        gaps));
        // A profile string the classifier does not know, with no gaps, is the last resort.
        expect("advice.gc.adopt-baseline", GcAdvisor.ACTION_ADOPT_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, "weird", 21, 8, true, true, 8));
    }

    @Test
    void defaultsOk() {
        for (String v : new String[] {GcAdvisor.VERDICT_HEALTHY, GcAdvisor.VERDICT_HEAP_BOUND,
                GcAdvisor.VERDICT_SINGLE_THREAD}) {
            expect("advice.gc.defaults-ok", GcAdvisor.ACTION_DEFAULTS_OK,
                    action(v, JvmFlagsClassifier.PROFILE_DEFAULT, 21, 8, true, true, 8));
            expect("advice.gc.defaults-ok", GcAdvisor.ACTION_DEFAULTS_OK,
                    action(v, JvmFlagsClassifier.PROFILE_DEFAULT, 25, 8, true, true, 8));
            expect("advice.gc.fix-java-first", GcAdvisor.ACTION_FIX_JAVA_FIRST,
                    action(v, JvmFlagsClassifier.PROFILE_DEFAULT, 17, 8, true, true, 8));
            expect("advice.gc.adopt-baseline", GcAdvisor.ACTION_ADOPT_BASELINE,
                    action(v, JvmFlagsClassifier.PROFILE_DEFAULT, -1, 8, true, true, 8));
        }
        expect("advice.gc.adopt-baseline", GcAdvisor.ACTION_ADOPT_BASELINE,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_DEFAULT, 21, 8, true, true, 8));
        expect("advice.gc.adopt-baseline", GcAdvisor.ACTION_ADOPT_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_UNKNOWN, 21, 8, true, true, 8));
    }

    @Test
    void completeBaseline() {
        expect("advice.gc.complete-baseline", GcAdvisor.ACTION_COMPLETE_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_G1_BASIC, 21, 8, true, true, 8));
        // Aikar set, large overrides OK, Xms not equal to Xmx.
        expect("advice.gc.complete-baseline", GcAdvisor.ACTION_COMPLETE_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, 8, false, true, 8));
        // Aikar set with a real gap in the flags.
        JsonArray gaps = new JsonArray();
        gaps.add("Xmx");
        expect("advice.gc.complete-baseline", GcAdvisor.ACTION_COMPLETE_BASELINE,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, MC, 8, true, true, 8,
                        gaps));
        // The soft marker alone is not a gap.
        JsonArray marker = new JsonArray();
        marker.add("aikars.marker");
        expect("advice.gc.keep", GcAdvisor.ACTION_KEEP,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, MC, 8, true, true, 8,
                        marker));
    }

    @Test
    void applyLargeOverrides() {
        expect("advice.gc.apply-large-overrides", GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, true, false, 8));
        // It wins over an eligible ZGC gate and over gaps.
        expect("advice.gc.apply-large-overrides", GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, false, false, 8));
    }

    @Test
    void keep() {
        expect("advice.gc.keep", GcAdvisor.ACTION_KEEP,
                action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, 8, true, true, 8));
        // gc_bound, but the host is under 16 GB, so no ZGC.
        expect("advice.gc.keep", GcAdvisor.ACTION_KEEP,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 15, true, true, 8));
    }

    @Test
    void keepAdvanced() {
        for (String p : List.of("custom", "zgc", "zgc_meowice", "g1_bruce", "g1_meowice", "graal_g1", "openj9",
                "shenandoah")) {
            expect("advice.gc.keep-advanced", GcAdvisor.ACTION_KEEP_ADVANCED,
                    action(GcAdvisor.VERDICT_HEALTHY, p, 21, 8, true, true, 8));
        }
        // g1_bruce while gc_bound but under the ZGC gate stays keep_advanced.
        expect("advice.gc.keep-advanced", GcAdvisor.ACTION_KEEP_ADVANCED,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_G1_BRUCE, 21, 8, true, true, 8));
    }

    @Test
    void optionalZgcIsAnActionForBruceAndForAikarsWithXmsEqualXmx() {
        expect("advice.gc.try-zgc", GcAdvisor.ACTION_OPTIONAL_ZGC,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_G1_BRUCE, 21, 16, true, true, 8));
        expect("advice.gc.try-zgc", GcAdvisor.ACTION_OPTIONAL_ZGC,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, true, true, 8));
        // g1_basic is in the gate but its action is complete_baseline, never optional_zgc.
        expect("advice.gc.complete-baseline", GcAdvisor.ACTION_COMPLETE_BASELINE,
                action(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_G1_BASIC, 21, 16, true, true, 8));
    }

    @Test
    void optionalZgcStaysAFieldWhereTheActionIsAnotherWord() {
        // Output on the JSON, as HEAD has it.
        JsonObject asAction = GcAdvisor.evaluate(gcBoundInput(JvmFlagsClassifier.PROFILE_G1_BRUCE, 16.4, 8),
                limits());
        assertEquals(GcAdvisor.ACTION_OPTIONAL_ZGC, asAction.get("recommend_action").getAsString());
        assertEquals("-Xms16G -Xmx16G -XX:+UseZGC -XX:+ZGenerational",
                asAction.get("optional_zgc_flags").getAsString());
        assertTrue(asAction.get("recommended_flags").isJsonNull());
        assertEquals(0, asAction.getAsJsonArray("missing_flags").size());
        // Aikar set with Xms not equal to Xmx: the action is complete_baseline, and the ZGC text is still set.
        JsonObject in = gcBoundInput(JvmFlagsClassifier.PROFILE_AIKARS, 16, 8);
        in.addProperty("xms_equals_xmx", false);
        JsonObject asField = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.ACTION_COMPLETE_BASELINE, asField.get("recommend_action").getAsString());
        assertTrue(asField.has("optional_zgc_flags"));
        assertFalse(asField.get("recommended_flags").isJsonNull());
        assertEquals("Xms=Xmx", asField.getAsJsonArray("missing_flags").get(0).getAsString());
    }

    // ---- the rules against the frozen matrix --------------------------------------------------

    @Test
    void rulesFollowTheFrozenMatrix() {
        String[] verdicts = {GcAdvisor.VERDICT_HEAP_BOUND, GcAdvisor.VERDICT_GC_BOUND,
                GcAdvisor.VERDICT_SINGLE_THREAD, GcAdvisor.VERDICT_HEALTHY};
        String[] profiles = {"aikars", "g1_basic", "g1_bruce", "g1_meowice", "zgc", "zgc_meowice", "shenandoah",
                "graal_g1", "openj9", "default", "custom", "unknown", "weird"};
        int[] javas = {-1, 17, 21};
        String[] mcs = {MC, "1.19.4"};
        double[] xmxs = {Double.NaN, 15.9, 16};
        int[] cpus = {0, 4, 8};
        String[][] gapSets = {{}, {"aikars.marker"}, {"Xmx", "G1NewSizePercent"}};
        LimitResolver l = limits();
        int n = 0;
        for (String v : verdicts) {
            for (String p : profiles) {
                for (int j : javas) {
                    for (String mc : mcs) {
                        for (double x : xmxs) {
                            for (boolean xmsEq : new boolean[]{true, false}) {
                                for (boolean largeOk : new boolean[]{true, false}) {
                                    for (int cpu : cpus) {
                                        for (String[] g : gapSets) {
                                            JsonArray gaps = new JsonArray();
                                            for (String s : g) {
                                                gaps.add(s);
                                            }
                                            String where = v + "/" + p + "/java " + j + "/" + mc + "/xmx " + x
                                                    + "/xmsEq " + xmsEq + "/large " + largeOk + "/cpu " + cpu
                                                    + "/gaps " + gaps;
                                            GcAdvisor.Recommendation frozen = GcAdvisor.frozenRecommendation(v, p, j,
                                                    mc, x, xmsEq, largeOk, 12, cpu, gaps, l);
                                            AdviceDecision d = GcAdvisor.actionDecision(v, p, j, mc, LOADER, x,
                                                    xmsEq, largeOk, 12, cpu, gaps, l);
                                            assertFalse(d.fromFallback(), where);
                                            assertEquals(frozen.action, d.action(), where);
                                            GcAdvisor.Recommendation now = GcAdvisor.resolveRecommendation(v, p, j,
                                                    mc, LOADER, x, xmsEq, largeOk, 12, cpu, gaps, l);
                                            assertEquals(frozen.action, now.action, where);
                                            assertEquals(frozen.recommendedFlags, now.recommendedFlags, where);
                                            assertEquals(frozen.optionalZgcFlags, now.optionalZgcFlags, where);
                                            assertEquals(frozen.missingFlags, now.missingFlags, where);
                                            assertEquals(frozen.exposeMissing, now.exposeMissing, where);
                                            assertEquals(GcAdvisor.frozenZgcGate(v, p, j, x, cpu, l),
                                                    GcAdvisor.zgcEligible(GcAdvisor.zgcDecision(v, p, j, mc, LOADER,
                                                            x, cpu, l)), where);
                                            n++;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(4 * 13 * 3 * 2 * 3 * 2 * 2 * 3 * 3, n);
    }

    // ---- facts, odd answers, the way out ------------------------------------------------------

    @Test
    void actionFactNamesAreTheKeysOfTheBag() {
        Facts bag = GcAdvisor.actionBag(GcAdvisor.VERDICT_GC_BOUND, "aikars", 21, MC, LOADER, 16, true, true, 8,
                false, false, true);
        Set<String> keys = new TreeSet<>();
        for (String n : FactCatalogue.builtin().names()) {
            if (bag.get(n).isPresent()) {
                keys.add(n);
            }
        }
        assertEquals(new TreeSet<>(GcAdvisor.actionFactNames()), keys);
    }

    @Test
    void unknownProfileIsPublishedAsOther() {
        Facts bag = GcAdvisor.actionBag(GcAdvisor.VERDICT_HEALTHY, "AIKARS", 21, MC, LOADER, 8, true, true, 8,
                false, false, false);
        assertEquals("other", bag.get("gc.flags_profile").orElseThrow());
    }

    // ---- odd answers from a winning rule fall back to the frozen answer ------------------------

    private static void installLocalRule(Path dir, String family, String dataLine) throws Exception {
        Path f = dir.resolve("rules/advice/gc/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.gc.odd\nshows_on: advice\npriority: 900\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: gc.verdict, present: true }\n"
                + "result: { severity: info, data: { family: " + family + dataLine + " } }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private void oddActionFallsBack(Path dir, String dataLine) throws Exception {
        installLocalRule(dir, "gc.action", dataLine);
        // Aikar set, large OK, Xms=Xmx, healthy: the frozen answer is keep.
        AdviceDecision d = action(GcAdvisor.VERDICT_HEALTHY, JvmFlagsClassifier.PROFILE_AIKARS, 21, 8, true, true,
                8);
        assertTrue(d.fromFallback(), d.toString());
        assertEquals(GcAdvisor.ACTION_KEEP, d.action());
        GcAdvisor.Recommendation r = GcAdvisor.resolveRecommendation(GcAdvisor.VERDICT_HEALTHY,
                JvmFlagsClassifier.PROFILE_AIKARS, 21, MC, LOADER, 8, true, true, 12, 8, new JsonArray(), limits());
        assertEquals(GcAdvisor.ACTION_KEEP, r.action);
        // The frozen answer for a heap that needs the large overrides.
        GcAdvisor.Recommendation big = GcAdvisor.resolveRecommendation(GcAdvisor.VERDICT_HEALTHY,
                JvmFlagsClassifier.PROFILE_AIKARS, 21, MC, LOADER, 16, true, false, 12, 8, new JsonArray(),
                limits());
        assertEquals(GcAdvisor.ACTION_APPLY_LARGE_OVERRIDES, big.action);
        assertTrue(big.exposeMissing);
    }

    @Test
    void blankActionWordFromARuleFallsBackToTheFrozenMatrix(@TempDir Path dir) throws Exception {
        oddActionFallsBack(dir, ", action: \"\"");
    }

    @Test
    void unknownActionWordFromARuleFallsBackToTheFrozenMatrix(@TempDir Path dir) throws Exception {
        oddActionFallsBack(dir, ", action: bogus");
    }

    @Test
    void missingActionWordFromARuleFallsBackToTheFrozenMatrix(@TempDir Path dir) throws Exception {
        oddActionFallsBack(dir, "");
    }

    private void oddGateFallsBack(Path dir, String dataLine) throws Exception {
        installLocalRule(dir, "gc.zgc", dataLine);
        // The frozen gate says yes here (gc_bound, Java 21, 16 GB, 8 cores, Aikar set).
        AdviceDecision yes = gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21, 16, 8,
                limits());
        assertTrue(GcAdvisor.zgcEligible(yes), yes.toString());
        assertTrue(yes.fromFallback(), yes.toString());
        // And no here (15 GB), even though the odd rule matches on any verdict.
        assertFalse(GcAdvisor.zgcEligible(gate(GcAdvisor.VERDICT_GC_BOUND, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                15, 8, limits())));
    }

    @Test
    void missingGateValueFromARuleFallsBackToTheFrozenGate(@TempDir Path dir) throws Exception {
        oddGateFallsBack(dir, "");
    }

    @Test
    void oddGateValueFromARuleFallsBackToTheFrozenGate(@TempDir Path dir) throws Exception {
        oddGateFallsBack(dir, ", zgc: maybe");
    }

    // ---- the sentence ---------------------------------------------------------------------------

    @Test
    void adviceSentenceFollowsTheFrozenMatrix() {
        LimitResolver l = limits();
        for (String p : List.of("aikars", "g1_bruce", "g1_basic", "default")) {
            for (int j : new int[]{-1, 17, 21}) {
                for (double x : new double[]{8, 15.9, 16, 32}) {
                    for (int cpu : new int[]{0, 4, 8}) {
                        JsonObject in = gcBoundInput(p, x, cpu);
                        in.addProperty("java_major", j);
                        JsonObject r = GcAdvisor.evaluate(in, l);
                        String where = p + "/java " + j + "/xmx " + x + "/cpu " + cpu;
                        GcAdvisor.Recommendation f = GcAdvisor.frozenRecommendation(GcAdvisor.VERDICT_GC_BOUND, p,
                                j, null, x, true, true, 12, cpu, new JsonArray(), l);
                        assertEquals(f.action, r.get("recommend_action").getAsString(), where);
                        assertEquals(f.optionalZgcFlags != null, r.has("optional_zgc_flags"), where);
                        if (f.optionalZgcFlags != null) {
                            assertEquals(f.optionalZgcFlags, r.get("optional_zgc_flags").getAsString(), where);
                        }
                        // The sentence names ZGC on the Aikar set exactly when the frozen gate passes, cores included
                        // (R64 T11: it used to leave the cores out and say ZGC on a 4-core host the action turned down).
                        boolean zgcSentence = r.get("advice").getAsString().contains("Generational ZGC");
                        if (p.equals("aikars")) {
                            assertEquals(GcAdvisor.frozenZgcGate(GcAdvisor.VERDICT_GC_BOUND, p, j, x, cpu, l),
                                    zgcSentence, where);
                        }
                    }
                }
            }
        }
    }
}
