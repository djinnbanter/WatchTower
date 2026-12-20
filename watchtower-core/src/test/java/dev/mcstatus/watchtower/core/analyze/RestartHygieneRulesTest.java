package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T7: the three hygiene signal rows come from the advice.restart.* rules (families restart.gc and
 * restart.heap). The gate, the overall severity and the quiet window stay Java (D20).
 * {@link RestartHygieneReference} is the verbatim pre-T7 advisor; the grid compares the whole output object.
 */
class RestartHygieneRulesTest {

    private static final String NOW = "2026-07-28T19:00:00Z";

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    // ---- inputs ---------------------------------------------------------------------------------------

    private static JsonObject stats(int samples, Double gc, Double p95, Double avg) {
        JsonObject o = new JsonObject();
        o.addProperty("sample_minutes", samples);
        if (gc != null) {
            o.addProperty("gc_pause_pct_avg", gc);
        }
        if (p95 != null) {
            o.addProperty("heap_pressure_pct_p95", p95);
        }
        if (avg != null) {
            o.addProperty("heap_pressure_pct_avg", avg);
        }
        return o;
    }

    private static JsonObject stats(double gc, double p95) {
        return stats(720, gc, p95, null);
    }

    private static JsonArray quiet() {
        JsonArray a = new JsonArray();
        a.add(cell(3, 3, 0.2, 24.0, 42));
        a.add(cell(3, 4, 0.2, 24.0, 42));
        return a;
    }

    private static JsonObject cell(int dow, int hour, double players, double mspt, int samples) {
        JsonObject o = new JsonObject();
        o.addProperty("dow", dow);
        o.addProperty("hour_utc", hour);
        o.addProperty("avg_players", players);
        o.addProperty("avg_mspt", mspt);
        o.addProperty("sample_minutes", samples);
        return o;
    }

    private static JsonObject input(long uptimeSec, JsonObject cur, JsonObject prior, JsonArray hours) {
        JsonObject in = new JsonObject();
        in.addProperty("enabled", true);
        in.addProperty("now", NOW);
        in.addProperty("uptime_sec", uptimeSec);
        if (cur != null) {
            in.add("current_stats", cur);
        }
        if (prior != null) {
            in.add("prior_stats", prior);
        }
        if (hours != null) {
            in.add("hour_of_week", hours);
        }
        return in;
    }

    private static JsonObject input(JsonObject cur, JsonObject prior) {
        return input(40 * 3600, cur, prior, quiet());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject eval(JsonObject in, Map<String, AdviceDecision> sink) {
        return RestartHygieneAdvisor.evaluate(in, limits(), sink);
    }

    private static JsonObject signal(JsonObject out, String id) {
        JsonArray rows = out.getAsJsonArray("signals");
        if (rows == null) {
            return null;
        }
        for (int i = 0; i < rows.size(); i++) {
            if (id.equals(rows.get(i).getAsJsonObject().get("id").getAsString())) {
                return rows.get(i).getAsJsonObject();
            }
        }
        return null;
    }

    /** One signal: the family's winner is the named rule, the row exists, and the output is HEAD's. */
    private static void signalCase(JsonObject in, String family, String ruleId, String verdict) {
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = eval(in, sink);
        assertEquals(ruleId, sink.get(family).ruleId(), family);
        assertEquals(verdict, sink.get(family).verdict(), family);
        assertNotNull(signal(out, verdict), verdict + " row in " + out);
        assertEquals(RestartHygieneReference.evaluate(in, limits()).toString(), out.toString(), verdict);
    }

    // ---- one test per signal -----------------------------------------------------------------------------

    @Test
    void gcRising() {
        JsonObject in = input(stats(4.2, 71.0), stats(2.8, 69.0));
        signalCase(in, "restart.gc", "advice.restart.gc-rising", "gc_rising");
        JsonObject row = signal(eval(in, new LinkedHashMap<>()), "gc_rising");
        assertEquals(4.2, row.get("current").getAsDouble());
        assertEquals(2.8, row.get("prior").getAsDouble());
        assertEquals(50.0, row.get("delta_pct").getAsDouble());
    }

    @Test
    void gcRisingFromAZeroPrior() {
        JsonObject in = input(stats(0.9, 50.0), stats(0.0, 50.0));
        signalCase(in, "restart.gc", "advice.restart.gc-rising", "gc_rising");
        assertEquals(100.0, signal(eval(in, new LinkedHashMap<>()), "gc_rising").get("delta_pct").getAsDouble());
    }

    @Test
    void heapPressureFromTheWarnBand() {
        JsonObject in = input(stats(2.0, 88.0), stats(2.0, 87.0));
        signalCase(in, "restart.heap", "advice.restart.heap-pressure", "heap_pressure");
    }

    @Test
    void heapPressureFromTheRise() {
        JsonObject in = input(stats(2.0, 75.0), stats(2.0, 60.0));
        signalCase(in, "restart.heap", "advice.restart.heap-pressure", "heap_pressure");
        assertEquals(60.0, signal(eval(in, new LinkedHashMap<>()), "heap_pressure").get("prior").getAsDouble());
    }

    @Test
    void heapStableNextToRisingGc() {
        JsonObject in = input(stats(4.2, 71.0), stats(2.8, 69.0));
        signalCase(in, "restart.heap", "advice.restart.heap-stable", "heap_stable");
        assertNull(signal(eval(in, new LinkedHashMap<>()), "heap_pressure"));
    }

    @Test
    void heapFallsBackToTheAverageWhenThereIsNoP95() {
        JsonObject in = input(stats(720, 4.2, null, 88.0), stats(720, 2.8, null, 70.0));
        signalCase(in, "restart.heap", "advice.restart.heap-pressure", "heap_pressure");
    }

    @Test
    void noHeapNumbersMeansNoHeapRow() {
        JsonObject in = input(stats(720, 4.2, null, null), stats(720, 2.8, null, null));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = eval(in, sink);
        assertNull(signal(out, "heap_pressure"));
        assertNull(signal(out, "heap_stable"));
        assertEquals(RestartHygieneReference.evaluate(in, limits()).toString(), out.toString());
    }

    // ---- the gate and the quiet window stay Java ---------------------------------------------------------------

    @Test
    void quietWindowStaysJava() {
        for (Rule r : RulebookService.builtinBook().rules()) {
            if (r.id().startsWith("advice.restart.")) {
                for (String fact : r.factsRead()) {
                    assertFalse(fact.contains("hour_of_week") || fact.contains("quiet"), r.id() + " reads " + fact);
                }
            }
        }
        for (String name : RestartHygieneAdvisor.factNames()) {
            assertFalse(name.contains("hour_of_week") || name.contains("quiet"), name);
        }
        JsonObject in = input(stats(4.2, 71.0), stats(2.8, 69.0));
        JsonObject out = eval(in, new LinkedHashMap<>());
        assertEquals(RestartHygieneReference.evaluate(in, limits()).getAsJsonObject("quiet_window"),
                out.getAsJsonObject("quiet_window"));
        assertNotNull(out.getAsJsonObject("quiet_window"));
        // No hour_of_week, no window, whatever the rules say.
        JsonObject bare = input(40 * 3600, stats(4.2, 71.0), stats(2.8, 69.0), null);
        assertFalse(eval(bare, new LinkedHashMap<>()).has("quiet_window"));
    }

    @Test
    void theGateAndTheOverallSeverityStayJava() {
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject off = input(stats(4.2, 71.0), stats(2.8, 69.0));
        off.addProperty("enabled", false);
        assertEquals("disabled", eval(off, sink).get("suppressed_reason").getAsString());
        assertTrue(sink.isEmpty(), "no rule runs behind a closed gate");
        JsonObject healthy = input(stats(2.0, 60.0), stats(2.1, 59.0));
        assertEquals("healthy_metrics", eval(healthy, sink).get("suppressed_reason").getAsString());
        assertTrue(sink.isEmpty());
        assertEquals("warning", eval(input(stats(12.0, 70.0), stats(5.0, 68.0)), sink).get("severity").getAsString());
    }

    // ---- grid -------------------------------------------------------------------------------------------

    @Test
    void everyInputGivesHeadsOutputByteForByte() {
        double[][] gcPairs = {{-1, -1}, {4.2, 2.8}, {2.0, 2.1}, {12, 5}, {0, 0}, {0.6, 0}, {0, 0.6}, {3.3, 2.8},
            {3.31, 2.8}, {3.3, 2.7}, {2.6, 2.1}, {1.5, 1.0}, {5.5, 5.0}, {0.5, 0}, {8, 1}};
        Double[][] curHeaps = {{null, null}, {60.0, null}, {75.0, null}, {80.0, null}, {88.0, null}, {null, 85.0},
            {null, 60.0}, {50.0, 90.0}};
        Double[][] priorHeaps = {{null, null}, {60.0, null}, {65.0, null}, {70.0, null}, {null, 70.0}, {null, 80.0}};
        long[] uptimes = {10 * 3600, 36 * 3600, 40 * 3600};
        int[] samples = {100, 720};
        LimitResolver[] books = {limits(),
            LiveLimitsReachEveryPathTest.moved("limit.restart.gc_rise_abs", 0.1),
            LiveLimitsReachEveryPathTest.moved("limit.restart.gc_rise_rel", 0.5),
            LiveLimitsReachEveryPathTest.moved("limit.restart.heap_rise_abs", 4.0),
            LiveLimitsReachEveryPathTest.moved("limit.band.heap_pct.warn", 70.0)};
        int cases = 0;
        int active = 0;
        for (LimitResolver book : books) {
            for (double[] gc : gcPairs) {
                for (Double[] ch : curHeaps) {
                    for (Double[] ph : priorHeaps) {
                        for (long up : uptimes) {
                            for (int n : samples) {
                                Double cg = gc[0] < 0 ? null : gc[0];
                                Double pg = gc[1] < 0 ? null : gc[1];
                                JsonObject in = input(up, stats(n, cg, ch[0], ch[1]), stats(n, pg, ph[0], ph[1]),
                                        cases % 3 == 0 ? null : quiet());
                                JsonObject want = RestartHygieneReference.evaluate(in, book);
                                JsonObject got = RestartHygieneAdvisor.evaluate(in, book);
                                assertEquals(want.toString(), got.toString(), in.toString());
                                if (want.get("active").getAsBoolean()) {
                                    active++;
                                }
                                cases++;
                            }
                        }
                    }
                }
            }
        }
        assertTrue(cases > 10000, "grid size " + cases);
        assertTrue(active > 1000, "active cases " + active);
    }

    @Test
    void oddInputsAreHeadsToo() {
        JsonObject missingStats = input(40 * 3600, null, null, quiet());
        assertEquals(RestartHygieneReference.evaluate(missingStats, limits()).toString(),
                RestartHygieneAdvisor.evaluate(missingStats, limits()).toString());
        assertEquals(RestartHygieneReference.evaluate(null, limits()).get("suppressed_reason"),
                RestartHygieneAdvisor.evaluate(null, limits()).get("suppressed_reason"));
        for (String word : new String[] {"Infinity", "-Infinity", "NaN"}) {
            JsonObject cur = stats(720, null, 60.0, null);
            cur.addProperty("gc_pause_pct_avg", word);
            JsonObject heap = stats(720, 3.0, null, null);
            heap.addProperty("heap_pressure_pct_p95", word);
            for (JsonObject c : List.of(cur, heap)) {
                JsonObject in = input(c, stats(2.0, 60.0));
                String want;
                try {
                    want = RestartHygieneReference.evaluate(in, limits()).toString();
                } catch (RuntimeException e) {
                    want = e.getClass().getName();
                }
                String got;
                try {
                    got = RestartHygieneAdvisor.evaluate(in, limits()).toString();
                } catch (RuntimeException e) {
                    got = e.getClass().getName();
                }
                assertEquals(want, got, word + " " + in);
            }
        }
    }

    // ---- odd answers fall back, naming the family ---------------------------------------------------------

    private static final List<String> FAMILIES = List.of("restart.gc", "restart.heap");

    private static final Map<String, Set<String>> FAMILY_ROWS = Map.of(
            "restart.gc", Set.of("gc_rising"),
            "restart.heap", Set.of("heap_pressure", "heap_stable"));

    /** Per family: inputs where the family really fires at HEAD. */
    private static Map<String, List<JsonObject>> firingInputs() {
        Map<String, List<JsonObject>> m = new LinkedHashMap<>();
        m.put("restart.gc", List.of(
                input(stats(4.2, 71.0), stats(2.8, 69.0)),
                input(stats(12.0, 70.0), stats(5.0, 68.0)),
                input(stats(6.0, 90.0), stats(3.0, 60.0))));
        m.put("restart.heap", List.of(
                input(stats(2.0, 88.0), stats(2.0, 70.0)),
                input(stats(2.0, 75.0), stats(2.0, 60.0)),
                input(stats(4.2, 71.0), stats(2.8, 69.0))));
        return m;
    }

    private static boolean prints(JsonObject out, String family) {
        for (String id : FAMILY_ROWS.get(family)) {
            if (signal(out, id) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Installs one local rule that names the family and answers with the given verdict and severity. The loader
     * refuses a severity that is not critical, warning or info, so a bad word is put into the loaded rule afterwards.
     */
    private static void installOdd(Path dir, String family, String verdict, String severity) throws Exception {
        boolean bad = !List.of("critical", "warning", "info").contains(severity);
        Path f = dir.resolve("rules/advice/restart/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.restart.odd\nshows_on: advice\npriority: 1000\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: restart.heap_pct, present: true }\n"
                + "result: { verdict: " + verdict + ", severity: " + (bad ? "info" : severity)
                + ", data: { family: " + family + " } }\n"
                + "text: { title: Odd, summary: Odd. }\n", StandardCharsets.UTF_8);
        var r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        if (bad) {
            for (var rule : r.book().rules()) {
                if (rule.id().equals("advice.restart.odd")) {
                    java.lang.reflect.Field spec = rule.getClass().getDeclaredField("resultSpec");
                    spec.setAccessible(true);
                    Map<String, Object> changed = new LinkedHashMap<>(rule.resultSpec());
                    changed.put("severity", severity);
                    spec.set(rule, changed);
                }
            }
        }
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private static void oddCase(Path dir, String family, String verdict, String severity, String what,
                                boolean verdictIsOdd) throws Exception {
        if (!verdictIsOdd) {
            // control: the same rule with a good severity does win these inputs
            installOdd(dir, family, verdict, "info");
            for (JsonObject in : firingInputs().get(family)) {
                Map<String, AdviceDecision> control = new LinkedHashMap<>();
                RestartHygieneAdvisor.evaluate(in, limits(), control);
                assertEquals("advice.restart.odd", control.get(family).ruleId(), family + " control wins " + in);
            }
        }
        installOdd(dir, family, verdict, severity);
        for (JsonObject in : firingInputs().get(family)) {
            JsonObject expected = RestartHygieneReference.evaluate(in, limits());
            assertTrue(prints(expected, family), family + " must fire at HEAD for " + in);
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            JsonObject out = RestartHygieneAdvisor.evaluate(in, limits(), sink);
            AdviceDecision d = sink.get(family);
            if (verdictIsOdd) {
                // the local rule won the family, so the advisor itself had to refuse it
                assertEquals("advice.restart.odd", d.ruleId(), family + " " + what + ": local rule won");
            } else {
                // decideAll refuses a winner with a bad severity word and answers from the family's fallback
                assertTrue(d.fromFallback(), family + " " + what + ": decideAll fell back");
            }
            assertEquals(expected.toString(), out.toString(), family + " " + what + " for " + in);
        }
    }

    @Test
    void anOddVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            String cross = family.equals("restart.gc") ? "heap_pressure" : "gc_rising";
            for (String verdict : new String[] {"mystery", cross, "players_online"}) {
                oddCase(dir, family, verdict, "info", "odd verdict " + verdict, true);
            }
        }
    }

    @Test
    void aBlankVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            for (String blank : new String[] {"\"\"", "\"   \""}) {
                oddCase(dir, family, blank, "info", "blank verdict " + blank, true);
            }
        }
    }

    @Test
    void aBadSeverityFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            for (String sev : new String[] {"blocker", "loud", "warn"}) {
                oddCase(dir, family, "mystery", sev, "bad severity " + sev, false);
            }
        }
    }

    @Test
    void aLocalRuleMayChooseAmongTheFamilyWords(@TempDir Path dir) throws Exception {
        // A good word is used: heap_stable instead of heap_pressure when a local rule says so.
        installOdd(dir, "restart.heap", "heap_stable", "info");
        JsonObject in = input(stats(2.0, 88.0), stats(2.0, 70.0));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = RestartHygieneAdvisor.evaluate(in, limits(), sink);
        assertEquals("advice.restart.odd", sink.get("restart.heap").ruleId());
        assertNotNull(signal(out, "heap_stable"), out.toString());
        assertNull(signal(out, "heap_pressure"));
    }

    // ---- the bag ----------------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Set<String> keys = new java.util.LinkedHashSet<>();
        List<JsonObject> inputs = List.of(
                input(stats(4.2, 71.0), stats(2.8, 69.0)),
                input(stats(720, 0.9, null, 88.0), stats(720, 0.0, null, 70.0)));
        for (JsonObject in : inputs) {
            Facts bag = RestartHygieneAdvisor.signalBag(in, limits());
            for (String name : RestartHygieneAdvisor.factNames()) {
                if (bag.get(name).isPresent()) {
                    keys.add(name);
                }
            }
            for (String name : bag.own()) {
                assertTrue(RestartHygieneAdvisor.factNames().contains(name), name);
            }
        }
        assertEquals(RestartHygieneAdvisor.factNames(), keys);
    }

    // ---- live limits reach every production caller -------------------------------------------------------------

    @Test
    void theRulesReadTheLiveGcRiseLimitsInBothDirections() {
        JsonObject in = input(stats(4.2, 90.0), stats(2.8, 90.0)); // the heap is high, so the gate is open
        Map<String, AdviceDecision> shipped = new LinkedHashMap<>();
        assertNotNull(signal(RestartHygieneAdvisor.evaluate(in, LiveLimitsReachEveryPathTest.shipped(), shipped),
                "gc_rising"));
        assertEquals("advice.restart.gc-rising", shipped.get("restart.gc").ruleId());
        // stricter limit: the rule must stop answering (a rule that kept the shipped numbers would still win)
        Map<String, AdviceDecision> strict = new LinkedHashMap<>();
        JsonObject out = RestartHygieneAdvisor.evaluate(in,
                LiveLimitsReachEveryPathTest.moved("limit.restart.gc_rise_abs", 5.0), strict);
        assertNull(signal(out, "gc_rising"), out.toString());
        assertTrue(strict.get("restart.gc").fromFallback(), strict.toString());
        // lower limit: a weak rise (0.2 points, 7%) is quiet by default; with both limits lowered it counts
        JsonObject weak = input(stats(3.0, 90.0), stats(2.8, 90.0));
        assertNull(signal(RestartHygieneAdvisor.evaluate(weak, LiveLimitsReachEveryPathTest.shipped()), "gc_rising"));
        Rulebook book = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(book.limits());
        nums.put("limit.restart.gc_rise_abs", 0.1);
        nums.put("limit.restart.gc_rise_rel", 0.05);
        LimitResolver lowered = LimitResolver.bookOnly(new Rulebook(book.id(), book.version(), book.rules(), nums,
                book.lists(), book.text(), book.factsRead(), book.minWatchtower(), book.maxWatchtower()));
        Map<String, AdviceDecision> low = new LinkedHashMap<>();
        JsonObject lowOut = RestartHygieneAdvisor.evaluate(weak, lowered, low);
        assertNotNull(signal(lowOut, "gc_rising"), lowOut.toString());
        assertEquals("advice.restart.gc-rising", low.get("restart.gc").ruleId());
    }

    @Test
    void theRulesReadTheLiveHeapLimitsInBothDirections() {
        JsonObject in = input(stats(4.2, 75.0), stats(2.8, 60.0)); // rise of 15, p95 of 75
        Map<String, AdviceDecision> shipped = new LinkedHashMap<>();
        assertNotNull(signal(RestartHygieneAdvisor.evaluate(in, LiveLimitsReachEveryPathTest.shipped(), shipped),
                "heap_pressure"));
        assertEquals("advice.restart.heap-pressure", shipped.get("restart.heap").ruleId());
        Map<String, AdviceDecision> strict = new LinkedHashMap<>();
        JsonObject out = RestartHygieneAdvisor.evaluate(in,
                LiveLimitsReachEveryPathTest.moved("limit.restart.heap_rise_abs", 20.0), strict);
        assertNull(signal(out, "heap_pressure"), out.toString());
        assertNotNull(signal(out, "heap_stable"));
        assertEquals("advice.restart.heap-stable", strict.get("restart.heap").ruleId());
        // the warn band: 75 is under the shipped band and over a lowered one
        JsonObject flat = input(stats(4.2, 75.0), stats(2.8, 75.0));
        Map<String, AdviceDecision> flatSink = new LinkedHashMap<>();
        assertNotNull(signal(RestartHygieneAdvisor.evaluate(flat, LiveLimitsReachEveryPathTest.shipped(), flatSink),
                "heap_stable"));
        Map<String, AdviceDecision> band = new LinkedHashMap<>();
        JsonObject bandOut = RestartHygieneAdvisor.evaluate(flat,
                LiveLimitsReachEveryPathTest.moved("limit.band.heap_pct.warn", 70.0), band);
        assertNotNull(signal(bandOut, "heap_pressure"), bandOut.toString());
        assertEquals("advice.restart.heap-pressure", band.get("restart.heap").ruleId());
    }
}
