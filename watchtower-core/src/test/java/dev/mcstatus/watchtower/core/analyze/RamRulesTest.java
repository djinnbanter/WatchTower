package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 T8: the RAM verdict is decided by {@code advice.ram.*} rules on facts the advisor publishes. The frozen
 * evaluate ({@code frozenEvaluate}) is the reference every rule answer is compared with.
 */
class RamRulesTest {

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject stats(double peakGb, double pressureP95) {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        s.addProperty("span_days", 7.5);
        s.addProperty("sample_minutes", 10000);
        s.addProperty("heap_used_gb_avg", peakGb * 0.9);
        s.addProperty("heap_used_gb_p95", peakGb);
        s.addProperty("heap_used_gb_peak", peakGb);
        s.addProperty("heap_pressure_pct_avg", pressureP95 * 0.9);
        s.addProperty("heap_pressure_pct_p95", pressureP95);
        return s;
    }

    private static JsonObject golden(String name) throws Exception {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path root : new Path[]{cwd, cwd.resolve(".."), cwd.resolve("../..")}) {
            Path p = root.resolve("samples/fixtures/rulebook-golden/inputs/advice").resolve(name);
            if (Files.exists(p)) {
                return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }
        throw new IllegalStateException("golden input not found: " + name);
    }

    private static AdviceDecision decideGolden(JsonObject in) {
        double host = in.has("host_mem_gb") && !in.get("host_mem_gb").isJsonNull()
                ? in.get("host_mem_gb").getAsDouble() : Double.NaN;
        return RamSizingAdvisor.decide(in.getAsJsonObject("stats"), in.get("xmx_gb").getAsDouble(),
                in.get("gc_verdict").getAsString(), host, limits());
    }

    private static void expect(String ruleId, String verdict, AdviceDecision d) {
        assertEquals(ruleId, d.ruleId(), d.toString());
        assertEquals(verdict, d.verdict(), d.toString());
    }

    // ---- one per verdict, from the five golden inputs -----------------------------------------

    @Test
    void goldenEnvelopeTight() throws Exception {
        expect("advice.ram.envelope-tight", RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT,
                decideGolden(golden("ram-envelope-tight.json")));
    }

    @Test
    void goldenInsufficient() throws Exception {
        expect("advice.ram.insufficient-data", RamSizingAdvisor.VERDICT_INSUFFICIENT,
                decideGolden(golden("ram-insufficient.json")));
    }

    @Test
    void goldenOverProvisioned() throws Exception {
        expect("advice.ram.over-provisioned", RamSizingAdvisor.VERDICT_OVER,
                decideGolden(golden("ram-over-provisioned.json")));
    }

    @Test
    void goldenRightSized() throws Exception {
        expect("advice.ram.right-sized", RamSizingAdvisor.VERDICT_RIGHT,
                decideGolden(golden("ram-right-sized.json")));
    }

    @Test
    void goldenUnderProvisioned() throws Exception {
        expect("advice.ram.under-provisioned", RamSizingAdvisor.VERDICT_UNDER,
                decideGolden(golden("ram-under-provisioned.json")));
    }

    // ---- the order of HEAD ----------------------------------------------------------------------

    @Test
    void envelopeBeatsInsufficient() {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", false);
        AdviceDecision d = RamSizingAdvisor.decide(s, 7.0, GcAdvisor.VERDICT_HEALTHY, 8.0, limits());
        expect("advice.ram.envelope-tight", RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, d);
    }

    @Test
    void upgradeBlockedIsRightSized() {
        // Single thread, and gc-bound with p95 under 85: both are right_sized with the block flag set.
        AdviceDecision single = RamSizingAdvisor.decide(stats(11, 92), 12, GcAdvisor.VERDICT_SINGLE_THREAD,
                Double.NaN, limits());
        expect("advice.ram.upgrade-blocked", RamSizingAdvisor.VERDICT_RIGHT, single);
        assertEquals(true, single.data().get("upgrade_blocked"));
        AdviceDecision gc = RamSizingAdvisor.decide(stats(6, 40), 12, GcAdvisor.VERDICT_GC_BOUND,
                Double.NaN, limits());
        expect("advice.ram.upgrade-blocked", RamSizingAdvisor.VERDICT_RIGHT, gc);
        // gc-bound with p95 at 85 or more is not blocked: the heap really is full.
        AdviceDecision full = RamSizingAdvisor.decide(stats(11, 92), 12, GcAdvisor.VERDICT_GC_BOUND,
                Double.NaN, limits());
        expect("advice.ram.under-provisioned", RamSizingAdvisor.VERDICT_UNDER, full);
    }

    @Test
    void underFallsToEnvelopeWhenHostShort() {
        // Host 20 GB: safe max is 15, Xmx 15.5 rounds to 16 and is over it, yet the envelope is still "ok".
        AdviceDecision d = RamSizingAdvisor.decide(stats(12, 92), 15.5, GcAdvisor.VERDICT_HEAP_BOUND, 20.0, limits());
        expect("advice.ram.under-host-short", RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, d);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats(12, 92), 15.5, "live", GcAdvisor.VERDICT_HEAP_BOUND,
                20.0, "proc", limits());
        assertEquals(RamSizingAdvisor.VERDICT_ENVELOPE_TIGHT, out.get("verdict").getAsString());
        assertEquals(RamSizingAdvisor.ENVELOPE_LOW, out.get("envelope").getAsString());
    }

    @Test
    void rightFineWhenSoftTargetIsNotBelowXmx() {
        // Peak 3 of 6 GB, healthy: clearly over, but the soft target (6) is not below Xmx 6.
        AdviceDecision d = RamSizingAdvisor.decide(stats(3, 20), 6, GcAdvisor.VERDICT_HEALTHY, Double.NaN, limits());
        expect("advice.ram.right-sized-small-heap", RamSizingAdvisor.VERDICT_RIGHT, d);
        JsonObject out = RamSizingAdvisor.evaluate("7d", stats(3, 20), 6, "live", GcAdvisor.VERDICT_HEALTHY,
                limits());
        assertTrue(out.get("advice").getAsString().contains("sizing looks fine"), out.toString());
    }

    // ---- facts ------------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBag() {
        // Everything present: host known, xmx known, peak known, p95 known.
        Facts bag = RamSizingAdvisor.ramBag(stats(5, 40), 12, GcAdvisor.VERDICT_HEALTHY, 32.0, limits());
        Set<String> keys = new TreeSet<>();
        for (String n : FactCatalogue.builtin().names()) {
            if (bag.get(n).isPresent()) {
                keys.add(n);
            }
        }
        assertEquals(new TreeSet<>(RamSizingAdvisor.factNames()), keys);
    }

    @Test
    void missingNumbersAreLeftOutOfTheBag() {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        Facts bag = RamSizingAdvisor.ramBag(s, Double.NaN, GcAdvisor.VERDICT_HEALTHY, Double.NaN, limits());
        assertFalse(bag.get("ram.pressure_p95_pct").isPresent());
        assertFalse(bag.get("ram.peak_frac_of_xmx").isPresent());
        assertFalse(bag.get("ram.safe_xmx_gb").isPresent());
        assertFalse(bag.get("ram.safe_xmx_below_xmx").isPresent());
        assertFalse(bag.get("ram.soft_target_at_or_above_xmx").isPresent());
        assertEquals("unknown", bag.get("ram.envelope").orElseThrow());
    }

    // ---- odd answers from a winning rule fall back to the frozen answer ---------------------------

    private static void installLocalRule(Path dir, String resultLine) throws Exception {
        Path f = dir.resolve("rules/advice/ram/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.ram.odd\nshows_on: advice\npriority: 950\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: ram.envelope, present: true }\n"
                + "result: { severity: info" + resultLine + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private void oddFallsBack(Path dir, String resultLine) throws Exception {
        installLocalRule(dir, resultLine);
        JsonObject s = stats(11, 92);
        AdviceDecision d = RamSizingAdvisor.decide(s, 12, GcAdvisor.VERDICT_HEAP_BOUND, Double.NaN, limits());
        assertTrue(d.fromFallback(), d.toString());
        JsonObject now = RamSizingAdvisor.evaluate("7d", s, 12, "live", GcAdvisor.VERDICT_HEAP_BOUND, Double.NaN,
                null, limits());
        JsonObject frozen = RamSizingAdvisor.frozenEvaluate("7d", s, 12, "live", GcAdvisor.VERDICT_HEAP_BOUND,
                Double.NaN, null, limits());
        assertEquals(frozen, now);
        assertEquals(RamSizingAdvisor.VERDICT_UNDER, now.get("verdict").getAsString());
    }

    @Test
    void blankVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: \"\"");
    }

    @Test
    void unknownVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: bogus");
    }

    @Test
    void missingVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, "");
    }

    @Test
    void envelopeVerdictWithoutAHostFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        // A rule says envelope_tight but no host memory is known, so there is nothing to build the advice from.
        oddFallsBack(dir, ", verdict: envelope_tight");
    }

    @Test
    void overVerdictWithoutAPeakFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        installLocalRule(dir, ", verdict: over_provisioned");
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        s.addProperty("heap_pressure_pct_p95", 20);
        AdviceDecision d = RamSizingAdvisor.decide(s, 12, GcAdvisor.VERDICT_HEALTHY, Double.NaN, limits());
        assertTrue(d.fromFallback(), d.toString());
        assertEquals(RamSizingAdvisor.frozenEvaluate("7d", s, 12, "live", GcAdvisor.VERDICT_HEALTHY, Double.NaN,
                null, limits()),
                RamSizingAdvisor.evaluate("7d", s, 12, "live", GcAdvisor.VERDICT_HEALTHY, Double.NaN, null,
                        limits()));
    }

    // ---- the rules against the frozen advisor -----------------------------------------------------

    @Test
    void rulesFollowTheFrozenAdvisor() {
        String[] gcs = {GcAdvisor.VERDICT_HEAP_BOUND, GcAdvisor.VERDICT_GC_BOUND,
                GcAdvisor.VERDICT_SINGLE_THREAD, GcAdvisor.VERDICT_HEALTHY, null, "wobbly"};
        double[] peaks = {Double.NaN, 1, 2.9, 3, 3.1, 5, 7, 11, 12, 14};
        double[] p95s = {Double.NaN, 10, 35, 35.1, 60, 84.9, 85, 92};
        double[] xmxs = {Double.NaN, 0, 4, 6, 6.5, 8, 12, 24};
        double[] hosts = {Double.NaN, 0, 6, 8, 12.5, 16, 24, 32, 64};
        boolean[] sufficient = {true, false};
        boolean[] avgOnly = {false, true};
        LimitResolver l = limits();
        int n = 0;
        for (String gc : gcs) {
            for (double peak : peaks) {
                for (double p95 : p95s) {
                    for (double xmx : xmxs) {
                        for (double host : hosts) {
                            for (boolean suff : sufficient) {
                              for (boolean noP95 : avgOnly) {
                                JsonObject s = new JsonObject();
                                s.addProperty("sufficient_data", suff);
                                s.addProperty("span_days", 7.5);
                                s.addProperty("sample_minutes", 10000);
                                if (!Double.isNaN(peak)) {
                                    s.addProperty("heap_used_gb_peak", peak);
                                    s.addProperty("heap_used_gb_p95", peak);
                                    s.addProperty("heap_used_gb_avg", peak * 0.9);
                                }
                                if (!Double.isNaN(p95)) {
                                    if (!noP95) {
                                        s.addProperty("heap_pressure_pct_p95", p95);
                                    }
                                    s.addProperty("heap_pressure_pct_avg", p95 * 0.9);
                                }
                                String where = "gc " + gc + "/peak " + peak + "/p95 " + p95 + "/xmx " + xmx
                                        + "/host " + host + "/sufficient " + suff + "/avgOnly " + noP95;
                                JsonObject frozen = RamSizingAdvisor.frozenEvaluate("7d", s, xmx, "live", gc, host,
                                        "cgroup_v2", l);
                                JsonObject now = RamSizingAdvisor.evaluate("7d", s, xmx, "live", gc, host,
                                        "cgroup_v2", l);
                                assertEquals(frozen, now, where);
                                assertFalse(RamSizingAdvisor.decide(s, xmx, gc, host, l).fromFallback(), where);
                                n++;
                              }
                            }
                        }
                    }
                }
            }
        }
        assertTrue(n > 10000, "grid ran " + n);
    }

    @Test
    void goldenInputsGiveTheSameJsonAsTheFrozenAdvisor() throws Exception {
        for (String name : List.of("ram-envelope-tight.json", "ram-insufficient.json", "ram-over-provisioned.json",
                "ram-right-sized.json", "ram-under-provisioned.json")) {
            JsonObject in = golden(name);
            double host = in.has("host_mem_gb") && !in.get("host_mem_gb").isJsonNull()
                    ? in.get("host_mem_gb").getAsDouble() : Double.NaN;
            String src = in.has("ram_source") && !in.get("ram_source").isJsonNull()
                    ? in.get("ram_source").getAsString() : null;
            JsonObject frozen = RamSizingAdvisor.frozenEvaluate(in.get("window").getAsString(),
                    in.getAsJsonObject("stats"), in.get("xmx_gb").getAsDouble(), in.get("xmx_source").getAsString(),
                    in.get("gc_verdict").getAsString(), host, src, limits());
            JsonObject now = RamSizingAdvisor.evaluate(in.get("window").getAsString(), in.getAsJsonObject("stats"),
                    in.get("xmx_gb").getAsDouble(), in.get("xmx_source").getAsString(),
                    in.get("gc_verdict").getAsString(), host, src, limits());
            assertEquals(frozen, now, name);
        }
    }
}
