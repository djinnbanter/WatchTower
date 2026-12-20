package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/** Pins the sort ranks the digest and the insight list keep after the shared order: critical first, unknown like info. */
class SeverityRankPinTest {

    @Test
    void digestRanksCriticalFirstAndUnknownLikeInfo() {
        assertEquals(0, WeeklyDigestBuilder.severityRank("critical"));
        assertEquals(0, WeeklyDigestBuilder.severityRank("error"));
        assertEquals(1, WeeklyDigestBuilder.severityRank("warning"));
        assertEquals(1, WeeklyDigestBuilder.severityRank("warn"));
        assertEquals(2, WeeklyDigestBuilder.severityRank("info"));
        assertEquals(2, WeeklyDigestBuilder.severityRank("low"));
        assertEquals(2, WeeklyDigestBuilder.severityRank(null));
    }

    @Test
    void insightListSortsCriticalFirstAndUnknownLikeInfo() {
        JsonArray cards = new JsonArray();
        cards.add(card("a", "info"));
        cards.add(card("b", "mystery"));
        cards.add(card("c", "warning"));
        cards.add(card("d", "critical"));
        cards.add(card("e", null));
        JsonArray out = PerformanceInsightEngine.sortBySeverity(cards);
        StringBuilder ids = new StringBuilder();
        out.forEach(e -> ids.append(e.getAsJsonObject().get("id").getAsString()));
        assertEquals("dcabe", ids.toString());
        assertEquals(2, PerformanceInsightEngine.severityRank(card("x", "mystery")));
        assertEquals(2, PerformanceInsightEngine.severityRank(card("x", null)));
    }

    private static JsonObject card(String id, String severity) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        if (severity != null) {
            o.addProperty("severity", severity);
        }
        return o;
    }
}
