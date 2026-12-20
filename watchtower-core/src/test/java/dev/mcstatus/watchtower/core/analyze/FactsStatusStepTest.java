package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one status of a report, on the ops path and the no-ops path (R64 12a, fix round RF3). */
class FactsStatusStepTest {

    @TempDir
    Path tmp;

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** A live cache that has history, so the stamp makes no "no history" claim. */
    private static JsonObject opsWithHistory(int unreviewed) {
        return json("{\"crashes\":{\"unreviewed\":" + unreviewed + "},"
                + "\"scorecard\":{\"low_tps_minutes_24h\":0,\"low_tps_minutes_7d\":0,\"sample_minutes_24h\":60}}");
    }

    private static JsonObject report(JsonObject staging, JsonObject ops) {
        return new FactsAssembly(List.of(FactsStatusStep.forReport(ops, FactsAssemblyCases.limits(),
                FactsAssemblyCases.NOW))).assemble(FactsGather.gather(staging, FactsAssemblyCases.NOW,
                FactsAssemblyCases.limits())).json();
    }

    private static String word(JsonObject facts, String block, String key) {
        return facts.getAsJsonObject(block).get(key).getAsString();
    }

    private static String worstIssue(JsonObject facts) {
        String worst = "none";
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            String sev = el.getAsJsonObject().get("severity").getAsString();
            if ("critical".equals(sev)) {
                return "critical";
            }
            if ("warning".equals(sev)) {
                worst = "warning";
            }
        }
        return worst;
    }

    // ---- C1: an older cache must not hide a crash the report can see

    @Test
    void staleOpsCacheDoesNotHideAnUnreviewedReportCrash() throws Exception {
        JsonObject staging = FactsAssemblyCases.serverStaging(tmp.resolve("crashes"), true);
        JsonObject facts = report(staging, opsWithHistory(0));

        assertEquals("critical", word(facts, "health", "status"));
        assertEquals("critical", word(facts, "status", "status"));
        assertTrue(facts.getAsJsonObject("status").get("unreviewed_crashes").getAsInt() >= 1);
        assertTrue(BriefWriter.writeBrief(facts).contains("Overall: CRITICAL"), "the brief must say CRITICAL");
        // The group count belongs to the cache count, so no consumer gets a group figure that does not match.
        assertFalse(facts.getAsJsonObject("status").has("unreviewed_crash_groups"));
    }

    @Test
    void theHigherCrashCountWinsWhenTheCacheHasMore() throws Exception {
        JsonObject staging = FactsAssemblyCases.serverStaging(tmp.resolve("crashes"), true);
        int reported = FactsBuilder.countUnreviewedCrashSummaries(
                FactsBuilder.buildFacts(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits())
                        .getAsJsonObject("optional"));
        JsonObject facts = report(FactsAssemblyCases.serverStaging(tmp.resolve("crashes2"), true), opsWithHistory(9));
        assertTrue(reported >= 1 && reported < 9);
        assertEquals(9, facts.getAsJsonObject("status").get("unreviewed_crashes").getAsInt());
    }

    @Test
    void inDisasterRecoveryTheReportCountIsUsedNotTheCache() throws Exception {
        JsonObject staging = FactsAssemblyCases.serverStaging(tmp.resolve("quiet"), false);
        staging.getAsJsonObject("meta").addProperty("disaster_recovery", true);
        // A cache left by the last good run says 5; the server is down and nothing live fed it.
        JsonObject facts = report(staging, opsWithHistory(5));
        assertEquals(0, facts.getAsJsonObject("status").get("unreviewed_crashes").getAsInt());
        assertEquals("ok", word(facts, "health", "status"));
    }

    // ---- one rule on both paths: an open issue counts and names its severity, it does not change the word

    @Test
    void anOpenIssueDoesNotChangeTheWordOnEitherPath() throws Exception {
        JsonObject withOps = report(FactsAssemblyCases.serverStaging(tmp.resolve("a"), false), opsWithHistory(0));
        JsonObject noOps = report(FactsAssemblyCases.serverStaging(tmp.resolve("b"), false), null);

        // The fixture has an open warning or critical issue and no crash.
        assertNotEquals("none", worstIssue(noOps), "fixture must carry an open issue");
        for (JsonObject facts : List.of(withOps, noOps)) {
            assertEquals("ok", word(facts, "status", "status"));
            assertEquals("ok", word(facts, "health", "status"));
            assertEquals("healthy", word(facts, "status", "grade"));
            assertTrue(BriefWriter.writeBrief(facts).contains("Overall: OK"), BriefWriter.writeBrief(facts));
        }
    }

    @Test
    void noOpsBlockCountsTheReportsIssuesAndMakesNoPerformanceClaim() throws Exception {
        JsonObject facts = report(FactsAssemblyCases.serverStaging(tmp.resolve("b"), false), null);
        JsonObject block = facts.getAsJsonObject("status");
        JsonArray reasons = block.getAsJsonArray("reasons");
        assertEquals(0, reasons.size(), "no ops cache: no no_rollup_history claim and no invented reason");
        assertEquals(facts.getAsJsonArray("issues").size(), block.get("open_issue_count").getAsInt());
        assertEquals(worstIssue(facts), block.get("worst_open_severity").getAsString());
        assertFalse(reasons.toString().contains("no_rollup_history"));
    }
}
