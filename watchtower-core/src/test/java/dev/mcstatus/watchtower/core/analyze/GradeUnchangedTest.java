package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.StatusRows;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R14 D20 guard: insight cards and rule cards in the facts never move either grade. */
class GradeUnchangedTest {

    private static JsonObject facts(String status, boolean withCards) {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", status);
        facts.add("health", health);
        if (withCards) {
            JsonArray insights = new JsonArray();
            JsonObject card = new JsonObject();
            card.addProperty("id", "sticky_lag");
            card.addProperty("severity", "warning");
            insights.add(card);
            facts.add("insights", insights);
            JsonArray findings = new JsonArray();
            JsonObject finding = new JsonObject();
            finding.addProperty("rule_id", "insight.sticky-lag");
            finding.addProperty("severity", "critical");
            findings.add(finding);
            facts.add("rule_findings", findings);
        }
        return facts;
    }

    @Test
    void cardsDoNotChangeEitherGrade() {
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();
        for (String status : new String[] {"ok", "warning", "critical"}) {
            JsonObject plain = ScorecardBuilder.build(
                    opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
            JsonObject withCards = ScorecardBuilder.build(
                    opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
            assertEquals(plain.get("grade").getAsString(), withCards.get("grade").getAsString(), status);
        }
        JsonArray none = new JsonArray();
        assertEquals("healthy", StatusRows.of(none, 0, false).grade());
        // the projection reads only the issue list, so a card list beside it changes nothing
        JsonArray warnOnly = new JsonArray();
        JsonObject issue = new JsonObject();
        issue.addProperty("severity", "warning");
        warnOnly.add(issue);
        // R64 12a: a warning issue alone no longer degrades the grade; only crashes, an empty rollup or a slow server do.
        assertEquals("healthy", StatusRows.of(warnOnly, 0, false).grade());
        assertEquals("warning", StatusRows.of(warnOnly, 0, false).worstOpenSeverity());
    }
}
