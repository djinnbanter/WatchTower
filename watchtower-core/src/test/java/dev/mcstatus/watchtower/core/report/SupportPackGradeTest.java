package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SupportPackGradeTest {

    /**
     * R46 (D2): the pack word is Overview's grade. The scorecard says the rollup has a full day of samples, so the
     * words below come from crashes and the other Overview inputs, not from an empty rollup.
     */
    private static String ops(String issues, String crashes) {
        return "{\"schema_version\":3,\"issues_live\":[" + issues + "]"
                + ",\"scorecard\":{\"sample_minutes_24h\":1440,\"low_tps_minutes_24h\":0}"
                + (crashes == null ? "" : ",\"crashes\":" + crashes) + "}";
    }

    private static String issue(String severity) {
        return "{\"id\":\"i1\",\"key\":\"i1\",\"severity\":\"" + severity
                + "\",\"status\":\"open\",\"message\":\"m\"}";
    }

    private static void check(String expected, String opsJson) {
        JsonObject ops = JsonParser.parseString(opsJson).getAsJsonObject();
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "crafty", true, 15, "1.2.0", "1.21.1", null);
        JsonObject health = SupportFactsMapper.fromOpsCache(ops, ctx, null).getAsJsonObject("health");
        assertEquals(expected, health.get("status").getAsString());
        assertEquals(health.get("status"), health.get("current_status"));
    }

    @Test
    void packGradeFollowsUnreviewedCrash() {
        check("critical", ops("", "{\"entries\":[],\"unreviewed\":1}"));
    }

    @Test
    void infoIssueStaysOk() {
        check("ok", ops(issue("info"), "{\"entries\":[],\"unreviewed\":0}"));
    }

    /** R46 (D2, F-status: support pack): open issues feed the counts, not the grade word. */
    @Test
    void warningIssueDoesNotMoveTheWord() {
        check("ok", ops(issue("warning"), "{\"entries\":[],\"unreviewed\":0}"));
        JsonObject block = factsFor(ops(issue("warning"), "{\"entries\":[],\"unreviewed\":0}"))
                .getAsJsonObject("status");
        assertEquals(1, block.get("open_issue_count").getAsInt());
        assertEquals("warning", block.get("worst_open_severity").getAsString());
    }

    @Test
    void criticalIssueDoesNotMoveTheWord() {
        check("ok", ops(issue("Critical"), "{\"entries\":[],\"unreviewed\":0}"));
        JsonObject block = factsFor(ops(issue("Critical"), "{\"entries\":[],\"unreviewed\":0}"))
                .getAsJsonObject("status");
        assertEquals(1, block.get("open_issue_count").getAsInt());
        assertEquals("critical", block.get("worst_open_severity").getAsString());
    }

    @Test
    void anEmptyRollupReadsAsWarning() {
        check("warning", "{\"schema_version\":3,\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}");
    }

    private static JsonObject factsFor(String opsJson) {
        JsonObject ops = JsonParser.parseString(opsJson).getAsJsonObject();
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "crafty", true, 15, "1.2.0", "1.21.1", null);
        return SupportFactsMapper.fromOpsCache(ops, ctx, null);
    }

    @Test
    void stringUnreviewedCountsAsZero() {
        JsonObject facts = factsFor(ops("", "{\"entries\":[],\"unreviewed\":\"abc\"}"));
        assertEquals("ok", facts.getAsJsonObject("health").get("status").getAsString());
        assertFalse(facts.getAsJsonObject("minecraft").has("unreviewed_crashes"));
    }

    @Test
    void objectUnreviewedCountsAsZero() {
        check("ok", ops("", "{\"entries\":[],\"unreviewed\":{}}"));
    }

    @Test
    void nullUnreviewedCountsAsZero() {
        check("ok", ops("", "{\"entries\":[],\"unreviewed\":null}"));
    }

    @Test
    void missingCrashBlockIsZero() {
        check("ok", ops("", null));
    }
}
