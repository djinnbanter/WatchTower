package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GC verdict tree. R12 T2 reproduced spec 9.4 (parked until T12). R12 T6 moved the four verdict steps into
 * {@code advice.gc.*} rules, so each step is pinned by the rule that answers it.
 */
class GcTreeTest {

    @Test
    void heap87Pause12IsHeapBound() {
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 87);
        in.addProperty("gc_pause_pct_of_wall", 12);
        in.addProperty("mspt", 30);
        in.addProperty("flags_profile", JvmFlagsClassifier.PROFILE_AIKARS);
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        in.addProperty("sustained_heap_pressure", false);
        JsonObject r = GcAdvisor.evaluate(in, LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, r.get("verdict").getAsString());
    }

    private static JsonObject heapSample(Double pressure, Double afterGc) {
        JsonObject heap = new JsonObject();
        heap.addProperty("used_mb", 400.0);
        heap.addProperty("max_mb", 512.0);
        if (pressure != null) {
            heap.addProperty("pressure_pct", pressure);
        }
        if (afterGc != null) {
            heap.addProperty("after_gc_pct", afterGc);
        }
        JsonObject sample = new JsonObject();
        sample.add("heap", heap);
        JsonObject gc = new JsonObject();
        gc.addProperty("pause_pct_of_wall", 2.0);
        sample.add("jvm_gc", gc);
        return sample;
    }

    private static String collectorVerdict(Double pressure, Double afterGc) {
        JsonObject in = new JsonObject();
        in.addProperty("mspt", 20);
        in.addProperty("xmx_gb", 8);
        return GcAdvisor.buildJvmHealth(heapSample(pressure, afterGc), in, limits()).get("verdict").getAsString();
    }

    /** R12 T12, spec 9.2: a sawtooth peak before the collection is not heap bound; only the after-GC reading counts. */
    @Test
    void sawtoothPeakIsNotHeapBound() {
        assertEquals(GcAdvisor.VERDICT_HEALTHY, collectorVerdict(95.0, 40.0));
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, collectorVerdict(95.0, 95.0));
        // Q2: no after-GC reading means the heap is missing, not guessed from the peak.
        assertEquals(GcAdvisor.VERDICT_HEALTHY, collectorVerdict(95.0, null));
    }

    @Test
    void windowInputReadsAfterGcOnly() {
        JsonObject stats = new JsonObject();
        stats.addProperty("heap_pressure_pct_p95", 95.0);
        stats.addProperty("heap_pressure_pct_avg", 90.0);
        JsonObject noAfter = dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine
                .buildWindowGcAdvisorInput(stats, 50.0);
        assertFalse(noAfter.has("heap_pressure_pct"), noAfter.toString());
        assertFalse(noAfter.has("sustained_heap_pressure"), noAfter.toString());
        stats.addProperty("heap_after_gc_pct_p95", 52.0);
        JsonObject withAfter = dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine
                .buildWindowGcAdvisorInput(stats, 50.0);
        assertEquals(52.0, withAfter.get("heap_pressure_pct").getAsDouble(), 0.001);
    }

    @Test
    void afterGcFactNamesAreTheKeysOfTheBag() {
        Facts bag = GcAdvisor.verdictBag(50, 5, 40, false, false, "1.21.1", "neoforge");
        assertTrue(bag.get("jvm.heap_after_gc_pct").isPresent());
        assertTrue(GcAdvisor.factNames().contains("jvm.heap_after_gc_pct"));
        assertFalse(GcAdvisor.factNames().contains("gc.heap_pressure_pct"));
        assertFalse(GcAdvisor.verdictBag(Double.NaN, 5, 40, false, false, "1.21.1", "neoforge")
                .get("jvm.heap_after_gc_pct").isPresent());
    }

    /** Q2: with no after-GC reading the advice says the memory number is missing, never "about ?% full". */
    @Test
    void missingHeapSaysSoInThePlainAdvice() {
        JsonObject in = new JsonObject();
        in.addProperty("gc_pause_pct_of_wall", 0.4);
        in.addProperty("mspt", 62.5);
        in.addProperty("flags_profile", JvmFlagsClassifier.PROFILE_AIKARS);
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        JsonObject r = GcAdvisor.evaluate(in, limits());
        assertEquals(GcAdvisor.VERDICT_SINGLE_THREAD, r.get("verdict").getAsString());
        String advice = r.get("advice").getAsString();
        assertFalse(advice.contains("?%"), advice);
        assertTrue(advice.contains("no memory reading from just after a cleanup"), advice);
        in.addProperty("heap_pressure_pct", 50);
        assertTrue(GcAdvisor.evaluate(in, limits()).get("advice").getAsString().contains("about 50% full"));
    }

    private static final double NA = Double.NaN;

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static AdviceDecision decide(double heap, double pause, double mspt, boolean tickLag,
                                         boolean sustained) {
        return GcAdvisor.verdictDecision(heap, pause, mspt, tickLag, sustained, "1.21.1", "neoforge", limits());
    }

    private static void expect(String ruleId, String verdict, AdviceDecision d) {
        assertEquals(ruleId, d.ruleId(), d.toString());
        assertEquals(verdict, d.verdict());
        assertFalse(d.fromFallback());
    }

    @Test
    void heapAboveDangerIsHeapBound() {
        expect("advice.gc.heap-bound", GcAdvisor.VERDICT_HEAP_BOUND, decide(90.1, 2, 10, false, false));
        expect("advice.gc.heap-bound", GcAdvisor.VERDICT_HEAP_BOUND, decide(97, 40, 80, true, false));
        // At exactly danger (90) and just under, with no sustained flag and no pause: not heap bound.
        // The Desk band is strictly above danger, so the advice agrees.
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(90, 2, 10, false, false));
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(89.9, 2, 10, false, false));
    }

    @Test
    void sustainedAtSoftIsHeapBound() {
        expect("advice.gc.heap-bound", GcAdvisor.VERDICT_HEAP_BOUND, decide(85, 2, 10, false, true));
        expect("advice.gc.heap-bound", GcAdvisor.VERDICT_HEAP_BOUND, decide(88, 2, 10, false, true));
        // Same heap without the sustained flag is not heap bound.
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(85, 2, 10, false, false));
        // Sustained but under the soft line.
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(84.9, 2, 10, false, true));
    }

    @Test
    void missingHeapIsNotHeapBound() {
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(NA, 2, 10, false, true));
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(NA, NA, NA, false, true));
    }

    @Test
    void highPauseWithHeapUnderSoftIsGcBound() {
        expect("advice.gc.gc-bound", GcAdvisor.VERDICT_GC_BOUND, decide(80, 10, 10, false, false));
        expect("advice.gc.gc-bound", GcAdvisor.VERDICT_GC_BOUND, decide(84.9, 25, 10, false, true));
        // Heap missing counts as under the soft line.
        expect("advice.gc.gc-bound", GcAdvisor.VERDICT_GC_BOUND, decide(NA, 12, 10, false, false));
        // Pause just under the limit.
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(80, 9.9, 10, false, false));
    }

    @Test
    void highMsptWithCalmHeapAndGcIsSingleThreadBound() {
        expect("advice.gc.single-thread", GcAdvisor.VERDICT_SINGLE_THREAD, decide(50, 2, 50, false, false));
        expect("advice.gc.single-thread", GcAdvisor.VERDICT_SINGLE_THREAD, decide(50, 2, 10, true, false));
        expect("advice.gc.single-thread", GcAdvisor.VERDICT_SINGLE_THREAD, decide(NA, NA, 80, false, false));
        expect("advice.gc.single-thread", GcAdvisor.VERDICT_SINGLE_THREAD, decide(69.9, 4.9, 50, false, false));
        // Heap at 70 or pause at 5 rules a GC cause back in, so it is not single thread.
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(70, 2, 80, false, false));
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(50, 5, 80, false, false));
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(50, 2, 49.9, false, false));
    }

    @Test
    void everythingElseIsHealthy() {
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(45, 2, 30, false, false));
        expect("advice.gc.healthy", GcAdvisor.VERDICT_HEALTHY, decide(NA, NA, NA, false, false));
    }

    @Test
    void rulesFollowTheOrderOfTheFrozenTree() {
        double[] heaps = {NA, 0, 50, 69.9, 70, 84.9, 85, 89.9, 90, 99};
        double[] pauses = {NA, 0, 4.9, 5, 9.9, 10, 30};
        double[] msptS = {NA, 10, 49.9, 50, 90};
        for (double h : heaps) {
            for (double p : pauses) {
                for (double m : msptS) {
                    for (boolean lag : new boolean[]{false, true}) {
                        for (boolean sus : new boolean[]{false, true}) {
                            AdviceDecision d = decide(h, p, m, lag, sus);
                            assertFalse(d.fromFallback(), "heap " + h + " pause " + p + " mspt " + m);
                            assertEquals(GcAdvisor.resolveVerdict(h, p, m, lag, sus, limits()), d.verdict(),
                                    "heap " + h + " pause " + p + " mspt " + m + " lag " + lag + " sus " + sus);
                        }
                    }
                }
            }
        }
    }

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    private static void installLocalVerdictRule(Path dir, String verdictLine) throws Exception {
        Path f = dir.resolve("rules/advice/gc/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.gc.odd\nshows_on: advice\npriority: 900\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: gc.sustained_heap_pressure, present: true }\n"
                + "result: { " + verdictLine + ", severity: info, data: { family: gc.verdict } }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(java.util.List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    @Test
    void unknownVerdictWordFromARuleFallsBackToTheFrozenTree(@TempDir Path dir) throws Exception {
        installLocalVerdictRule(dir, "verdict: mystery");
        AdviceDecision d = decide(92, 3, 40, false, false);
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, d.verdict());
        assertTrue(d.fromFallback(), d.toString());
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 45);
        in.addProperty("gc_pause_pct_of_wall", 2);
        in.addProperty("mspt", 30);
        assertEquals(GcAdvisor.VERDICT_HEALTHY, GcAdvisor.evaluate(in, limits()).get("verdict").getAsString());
    }

    @Test
    void blankVerdictFromARuleFallsBackToTheFrozenTree(@TempDir Path dir) throws Exception {
        installLocalVerdictRule(dir, "verdict: \"\"");
        AdviceDecision d = decide(60, 15, 10, false, false);
        assertEquals(GcAdvisor.VERDICT_GC_BOUND, d.verdict());
        assertTrue(d.fromFallback(), d.toString());
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 60);
        in.addProperty("gc_pause_pct_of_wall", 15);
        in.addProperty("mspt", 10);
        assertEquals(GcAdvisor.VERDICT_GC_BOUND, GcAdvisor.evaluate(in, limits()).get("verdict").getAsString());
    }

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Facts bag = GcAdvisor.verdictBag(50, 2, 30, false, false, "1.21.1", "neoforge");
        Set<String> keys = new TreeSet<>();
        for (String n : FactCatalogue.builtin().names()) {
            if (bag.get(n).isPresent()) {
                keys.add(n);
            }
        }
        assertEquals(new TreeSet<>(GcAdvisor.factNames()), keys);
    }

    @Test
    void actionStaysOnObject() {
        // The rule's answer is a verdict only; the action word is still chosen by the advisor and the
        // object carries no new field (D3).
        AdviceDecision d = decide(92, 3, 40, false, false);
        assertEquals("", d.action());
        JsonObject in = new JsonObject();
        in.addProperty("heap_pressure_pct", 92);
        in.addProperty("gc_pause_pct_of_wall", 3);
        in.addProperty("mspt", 40);
        in.addProperty("flags_profile", JvmFlagsClassifier.PROFILE_AIKARS);
        in.addProperty("java_major", 21);
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        JsonObject r = GcAdvisor.evaluate(in, limits());
        Set<String> keys = new TreeSet<>(r.keySet());
        assertEquals(new TreeSet<>(Set.of("verdict", "advice", "recommend_action", "baseline_name",
                "baseline_variant", "recommended_flags", "missing_flags", "missing_flags_paste", "context",
                "raise_gc_pressure_issue")), keys);
        assertEquals(GcAdvisor.VERDICT_HEAP_BOUND, r.get("verdict").getAsString());
        assertTrue(r.has("recommend_action"));
    }

    private static JsonObject missingHeapInput(String profile, double pause, double mspt) {
        JsonObject in = new JsonObject();
        if (!Double.isNaN(pause)) {
            in.addProperty("gc_pause_pct_of_wall", pause);
        }
        in.addProperty("mspt", mspt);
        in.addProperty("flags_profile", profile);
        in.addProperty("java_major", 21);
        in.addProperty("mc_version", "1.21.1");
        in.addProperty("loader", "neoforge");
        in.addProperty("xms_equals_xmx", true);
        in.addProperty("large_heap_overrides_ok", true);
        in.addProperty("xmx_gb", 8);
        return in;
    }

    /** Q2 fix round: with no after-GC reading every verdict says so; none reads as a clean bill for memory. */
    @Test
    void missingAfterGcIsSaidForEveryVerdict() {
        String says = "no after-cleanup memory readings";
        String[] profiles = {JvmFlagsClassifier.PROFILE_DEFAULT, JvmFlagsClassifier.PROFILE_G1_BASIC,
            JvmFlagsClassifier.PROFILE_AIKARS, JvmFlagsClassifier.PROFILE_ZGC, JvmFlagsClassifier.PROFILE_CUSTOM,
            JvmFlagsClassifier.PROFILE_UNKNOWN};
        for (String profile : profiles) {
            JsonObject healthy = GcAdvisor.evaluate(missingHeapInput(profile, 1.0, 20.0), limits());
            assertEquals(GcAdvisor.VERDICT_HEALTHY, healthy.get("verdict").getAsString(), profile);
            assertTrue(healthy.get("advice").getAsString().contains(says), profile + ": " + healthy);

            JsonObject gcBound = GcAdvisor.evaluate(missingHeapInput(profile, 15.0, 20.0), limits());
            assertEquals(GcAdvisor.VERDICT_GC_BOUND, gcBound.get("verdict").getAsString(), profile);
            assertTrue(gcBound.get("advice").getAsString().contains(says), profile + ": " + gcBound);

            JsonObject single = GcAdvisor.evaluate(missingHeapInput(profile, 1.0, 62.5), limits());
            assertEquals(GcAdvisor.VERDICT_SINGLE_THREAD, single.get("verdict").getAsString(), profile);
            assertTrue(single.get("advice").getAsString().contains("no memory reading from just after a cleanup"),
                    profile + ": " + single);

            JsonObject singleNoPause = GcAdvisor.evaluate(missingHeapInput(profile, Double.NaN, 62.5), limits());
            assertTrue(singleNoPause.get("advice").getAsString().contains("no cleanup or memory readings"),
                    profile + ": " + singleNoPause);
        }
    }

    @Test
    void aPresentAfterGcReadingAddsNoMissingSentence() {
        JsonObject in = missingHeapInput(JvmFlagsClassifier.PROFILE_AIKARS, 1.0, 20.0);
        in.addProperty("heap_pressure_pct", 40);
        String advice = GcAdvisor.evaluate(in, limits()).get("advice").getAsString();
        assertFalse(advice.contains("after-cleanup memory readings"), advice);
    }

    @Test
    void theMissingWordsNeverSayYet() {
        JsonObject healthy = GcAdvisor.evaluate(missingHeapInput(JvmFlagsClassifier.PROFILE_AIKARS, 1.0, 20.0), limits());
        JsonObject noData = GcAdvisor.evaluate(missingHeapInput(JvmFlagsClassifier.PROFILE_AIKARS, Double.NaN, 62.5), limits());
        JsonObject noHeap = GcAdvisor.evaluate(missingHeapInput(JvmFlagsClassifier.PROFILE_AIKARS, 1.0, 62.5), limits());
        for (JsonObject r : new JsonObject[] {healthy, noData, noHeap}) {
            assertFalse(r.get("advice").getAsString().toLowerCase().contains(" yet"), r.toString());
            assertFalse(r.get("advice").getAsString().contains("?"), r.toString());
        }
    }
}
