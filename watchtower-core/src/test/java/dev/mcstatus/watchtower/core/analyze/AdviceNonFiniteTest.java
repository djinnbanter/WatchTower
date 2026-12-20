package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R12 T9 fix round 1: a NaN or infinite number reaching an advice bag must not throw. The answer is the frozen
 * answer, which is what the tree gave before the rules.
 */
class AdviceNonFiniteTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");
    private static final double[] ODD = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    @Test
    void diskNonFiniteFreeSpaceAnswersLikeTheFrozenAnalyzer() {
        for (double odd : ODD) {
            List<JsonObject> rows = DiskRulesTest.rows(12, 100, 1.0);
            assertEquals(
                    DiskProjectionAnalyzer.frozenAnalyze(rows, odd, 50.0, 24, 6, 5.0, null, NOW).toString(),
                    DiskProjectionAnalyzer.analyze(rows, odd, 50.0, 24, 6, 5.0, null, NOW, limits()).toString(),
                    "free " + odd);
        }
    }

    @Test
    void diskNonFiniteRowValueAnswersLikeTheFrozenAnalyzer() {
        for (double odd : ODD) {
            List<JsonObject> rows = DiskRulesTest.rows(12, 100, 1.0);
            rows.get(5).addProperty("disk_free_gb_avg", odd);
            assertEquals(
                    DiskProjectionAnalyzer.frozenAnalyze(rows, 40.0, 50.0, 24, 6, 5.0, null, NOW).toString(),
                    DiskProjectionAnalyzer.analyze(rows, 40.0, 50.0, 24, 6, 5.0, null, NOW, limits()).toString(),
                    "row " + odd);
        }
    }

    @Test
    void gcVerdictNonFiniteNumberAnswersLikeTheFrozenTree() {
        for (double odd : ODD) {
            for (int slot = 0; slot < 3; slot++) {
                double h = slot == 0 ? odd : 50, p = slot == 1 ? odd : 2, m = slot == 2 ? odd : 30;
                assertEquals(GcAdvisor.resolveVerdict(h, p, m, true, true, limits()),
                        GcAdvisor.verdictDecision(h, p, m, true, true, "1.21.1", "neoforge", limits()).verdict(),
                        "slot " + slot + " " + odd);
            }
        }
    }

    @Test
    void gcActionAndGateNonFiniteHeapAnswerLikeTheFrozenMatrix() {
        for (double odd : ODD) {
            for (String v : List.of(GcAdvisor.VERDICT_GC_BOUND, GcAdvisor.VERDICT_HEAP_BOUND,
                    GcAdvisor.VERDICT_HEALTHY)) {
                assertEquals(GcAdvisor.frozenZgcGate(v, JvmFlagsClassifier.PROFILE_AIKARS, 21, odd, 16, limits()),
                        GcAdvisor.zgcEligible(GcAdvisor.zgcDecision(v, JvmFlagsClassifier.PROFILE_AIKARS, 21,
                                "1.21.1", "neoforge", odd, 16, limits())), v + " gate " + odd);
                String frozen = GcAdvisor.frozenRecommendation(v, JvmFlagsClassifier.PROFILE_AIKARS, 21, "1.21.1",
                        odd, true, true, 12, 16, new JsonArray(), limits()).action;
                assertEquals(frozen, GcAdvisor.actionDecision(v, JvmFlagsClassifier.PROFILE_AIKARS, 21, "1.21.1",
                        "neoforge", odd, true, true, 12, 16, new JsonArray(), limits()).action(),
                        v + " action " + odd);
            }
        }
    }

    private static JsonObject stats(double peak, double p95) {
        JsonObject s = new JsonObject();
        s.addProperty("sufficient_data", true);
        s.addProperty("span_days", 7.5);
        s.addProperty("sample_minutes", 10000);
        s.addProperty("heap_used_gb_avg", 5);
        s.addProperty("heap_used_gb_p95", 8);
        s.addProperty("heap_used_gb_peak", peak);
        s.addProperty("heap_pressure_pct_avg", 50);
        s.addProperty("heap_pressure_pct_p95", p95);
        return s;
    }

    private static void sameRam(JsonObject s, double xmx, double host, String where) {
        assertEquals(
                RamSizingAdvisor.frozenEvaluate("7d", s, xmx, "live", GcAdvisor.VERDICT_HEALTHY, host, "host",
                        limits()).toString(),
                RamSizingAdvisor.evaluate("7d", s, xmx, "live", GcAdvisor.VERDICT_HEALTHY, host, "host",
                        limits()).toString(), where);
    }

    @Test
    void ramNonFiniteNumberAnswersLikeTheFrozenSizing() {
        for (double odd : ODD) {
            sameRam(stats(odd, 60), 12, 32, "peak " + odd);
            sameRam(stats(6, odd), 12, 32, "pressure " + odd);
            sameRam(stats(6, 60), odd, 32, "xmx " + odd);
            sameRam(stats(6, 60), 12, odd, "host " + odd);
        }
    }
}
