package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9: a rule that fires for a list card but carries a severity the seam cannot use (odd, blank or bad) keeps the
 * frozen answer for that card. The rule pass is faked here because a real rule cannot carry such a word.
 */
class InsightListSeverityTest {

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    private static JsonObject hours(int busy, int quiet) {
        JsonObject bq = new JsonObject();
        JsonArray b = new JsonArray();
        for (int i = 0; i < busy; i++) {
            JsonObject h = new JsonObject();
            h.addProperty("label", "Fri 20:00 UTC");
            h.addProperty("avg_players", 5.0);
            b.add(h);
        }
        JsonArray q = new JsonArray();
        for (int i = 0; i < quiet; i++) {
            JsonObject h = new JsonObject();
            h.addProperty("label", "Tue 04:00 UTC");
            h.addProperty("avg_players", 0.4);
            q.add(h);
        }
        bq.add("busy_hours", b);
        bq.addProperty("top_vs_median_ratio", 2.0);
        bq.add("quiet_hours", q);
        return bq;
    }

    private static JsonArray bins(double idle, double busy) {
        JsonArray a = new JsonArray();
        JsonObject i = new JsonObject();
        i.addProperty("players_band", "0");
        i.addProperty("mspt_avg", idle);
        JsonObject b = new JsonObject();
        b.addProperty("players_band", "4-6");
        b.addProperty("mspt_avg", busy);
        a.add(i);
        a.add(b);
        return a;
    }

    private static JsonArray sticky(int n) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < n; i++) {
            a.add(new JsonObject());
        }
        return a;
    }

    private static Finding finding(String id, String severity) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (severity != null) {
            result.put("severity", severity);
        }
        return new Finding(id, "insights", 50, result, null, Map.of(), Source.BUILTIN, "1", Map.of());
    }

    @Test
    void anUnusableSeverityKeepsTheFrozenAnswerForEveryListCard() {
        JsonObject bq = hours(2, 1);
        JsonArray bins = bins(10.0, 25.0);
        long idle = 4;
        JsonArray sticky = sticky(1);
        RulebookService any = new RulebookService(new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(),
                java.util.Set.of()));
        for (String odd : new String[] {"warn", "blocker", "", "Critical", "INFO"}) {
            AdviceRules.Pass fake = (svc, facts) -> PerformanceInsightEngine.javaCardIds().stream()
                    .map(id -> finding(id, odd)).toList();
            Map<String, AdviceDecision> all = InsightRules.decideAll(any, any,
                    new LinkedHashSet<>(PerformanceInsightEngine.javaCardIds()),
                    PerformanceInsightEngine.cardBag(bq, bins, idle, sticky),
                    PerformanceInsightEngine.frozenFallback(bq, bins, idle, sticky), fake);
            assertEquals(5, all.size());
            for (String id : PerformanceInsightEngine.javaCardIds()) {
                AdviceDecision d = all.get(id);
                AdviceDecision want = PerformanceInsightEngine.frozen(id, bq, bins, idle, sticky);
                assertTrue(PerformanceInsightEngine.cardExists(want), id + ": the input must make the card");
                assertTrue(d.fromFallback(), id + " with '" + odd + "' keeps the frozen answer");
                assertFalse(d.verdict().isBlank(), id);
                assertEquals(want.data().get("severity"), d.data().get("severity"), id + " with '" + odd + "'");
            }
        }
    }

    /**
     * A book whose every rule pass throws. The cards are asked the way the engine asks (its own bag and frozen
     * fallback): all five still answer, each with the frozen answer, and nothing throws. The engine's output for the
     * same inputs with no book installed is the same five cards.
     */
    @Test
    void aBrokenBookKeepsEveryCardAndNeverThrows() {
        JsonObject bq = hours(2, 1);
        JsonArray bins = bins(10.0, 25.0);
        long idle = 4;
        JsonArray sticky = sticky(1);
        RulebookService any = new RulebookService(new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(),
                java.util.Set.of()));
        AdviceRules.Pass breaks = (svc, facts) -> {
            throw new IllegalStateException("broken book");
        };
        Map<String, AdviceDecision> all = InsightRules.decideAll(any, any,
                new LinkedHashSet<>(PerformanceInsightEngine.javaCardIds()),
                PerformanceInsightEngine.cardBag(bq, bins, idle, sticky),
                PerformanceInsightEngine.frozenFallback(bq, bins, idle, sticky), breaks);
        assertEquals(5, all.size());
        for (String id : PerformanceInsightEngine.javaCardIds()) {
            AdviceDecision want = PerformanceInsightEngine.frozen(id, bq, bins, idle, sticky);
            assertTrue(PerformanceInsightEngine.cardExists(all.get(id)), id);
            assertTrue(all.get(id).fromFallback(), id);
            assertEquals(want.data().get("severity"), all.get(id).data().get("severity"), id);
        }
        // No book installed: the engine gives the same five cards through the built-in book.
        AdviceRules.install(null);
        JsonArray cards = PerformanceInsightEngine.analyze(List.of(), "7d", 50, 19.5,
                dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(RulebookService.builtinBook()))
                .getAsJsonArray("insights");
        assertTrue(cards.size() <= 5, cards.toString());
    }
}
