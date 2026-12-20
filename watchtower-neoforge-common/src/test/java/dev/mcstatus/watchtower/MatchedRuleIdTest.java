package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.CrashReviewState;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MatchedRuleIdTest {

    private static JsonObject facts(String rows) {
        return JsonParser.parseString("{\"optional\":{\"crash_summaries\":" + rows + "}}").getAsJsonObject();
    }

    @Test
    void crashInLatestFactsGivesItsRuleId() {
        JsonObject f = facts("[{\"file\":\"crash-a.txt\",\"rule_id\":\"crash.x.y\"}]");
        assertEquals("crash.x.y", CrashRoutes.ruleId(f, "crash-a.txt"));
    }

    @Test
    void crashReportsPrefixOnEitherSideStillMatches() {
        JsonObject f = facts("[{\"file\":\"crash-reports/crash-a.txt\",\"rule_id\":\"crash.x.y\"}]");
        assertEquals("crash.x.y", CrashRoutes.ruleId(f, "crash-a.txt"));
        JsonObject g = facts("[{\"file\":\"crash-a.txt\",\"rule_id\":\"crash.x.y\"}]");
        assertEquals("crash.x.y", CrashRoutes.ruleId(g, "crash-reports/crash-a.txt"));
    }

    @Test
    void crashNotInFactsOrNoIdGivesNull() {
        assertNull(CrashRoutes.ruleId(
                facts("[{\"file\":\"other.txt\",\"rule_id\":\"a\"}]"), "crash-a.txt"));
        assertNull(CrashRoutes.ruleId(facts("[{\"file\":\"crash-a.txt\"}]"), "crash-a.txt"));
        assertNull(CrashRoutes.ruleId(
                facts("[{\"file\":\"crash-a.txt\",\"rule_id\":null}]"), "crash-a.txt"));
        assertNull(CrashRoutes.ruleId(
                facts("[{\"file\":\"crash-a.txt\",\"rule_id\":\"  \"}]"), "crash-a.txt"));
        assertNull(CrashRoutes.ruleId(new JsonObject(), "crash-a.txt"));
        assertNull(CrashRoutes.ruleId(null, "crash-a.txt"));
    }

    @Test
    void factsSavedBeforeR10StillGiveTheirRuleId() {
        JsonObject old = facts("[{\"file\":\"crash-a.txt\",\"matched_rule_id\":\"crash.old.id\"}]");
        assertEquals("crash.old.id", CrashRoutes.ruleId(old, "crash-a.txt"));
        JsonObject both = facts("[{\"file\":\"crash-a.txt\",\"rule_id\":\"crash.new.id\","
                + "\"matched_rule_id\":\"crash.old.id\"}]");
        assertEquals("crash.new.id", CrashRoutes.ruleId(both, "crash-a.txt"));
    }

    @Test
    void ackForACrashNotInFactsHasNoRuleIdField() {
        String id = CrashRoutes.ruleId(facts("[]"), "crash-a.txt");
        JsonObject rec = CrashReviewState.ackRecord("wtadmin", Instant.now().toString(), id, null, null);
        assertFalse(rec.has("rule_id"));
    }

    @Test
    void crashInLiveOpsEntriesGivesItsRuleId() {
        JsonObject ops = JsonParser.parseString(
                "{\"crashes\":{\"entries\":[{\"file\":\"crash-reports/crash-live.txt\",\"rule_id\":\"crash.live.1\"}]}}")
                .getAsJsonObject();
        assertEquals("crash.live.1", CrashRoutes.ruleId(ops, "crash-live.txt"));
        assertEquals("crash.live.1", CrashRoutes.ruleId(ops, "crash-reports/crash-live.txt"));
    }
}
