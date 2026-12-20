package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.WeeklyDigestBuilder;
import dev.mcstatus.watchtower.core.brief.TldrBuilder;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The brief, status counts and weekly digest already read rule-made rows; notice rows stay out. */
class RuleMadeIssueReadersTest {

    private static final String NOW = "2026-07-28T14:00:00Z";
    private static final Instant FIXTURE_NOW = Instant.parse("2026-07-28T15:00:00Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS = new WeeklyDigestBuilder.Settings(true, 7, 8);
    private static final String RULE_ID = "disk.nearly-full";

    private static IssuesLiveRecord row(String id, String severity, boolean ruleMade) {
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id(id).key(id).severity(severity).status("open")
                .firstSeen(NOW).lastSeen(NOW).lastEvidenceAt(NOW)
                .source(ruleMade ? "rulebook" : "builtin")
                .message("Message for " + id);
        if (ruleMade) {
            b.ruleId(RULE_ID).ruleSource("local").rulePriority(0);
        }
        return b.build();
    }

    private static JsonObject ops(IssuesLiveRecord... rows) {
        JsonObject doc = new JsonObject();
        doc.add("crashes", new com.google.gson.Gson().toJsonTree(
                java.util.Map.of("entries", List.of(), "unreviewed", 0)));
        IssuesLiveStore.writeAll(doc, List.of(rows), NOW);
        return doc;
    }

    private static JsonObject facts(JsonObject ops) {
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context("srv", "host", "neoforge", "none", true, 5);
        return SupportFactsMapper.fromOpsCache(ops, ctx);
    }

    private static JsonObject digest(JsonObject ops) {
        return WeeklyDigestBuilder.build(ops, null, List.of(), new JsonArray(), "auto", SETTINGS, FIXTURE_NOW, limits());
    }

    @Test
    void briefGetsTheRow() {
        JsonObject f = facts(ops(row(RULE_ID, "warning", true)));
        JsonArray issues = f.getAsJsonArray("issues");
        assertEquals(1, issues.size());
        assertEquals(RULE_ID, issues.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("Message for " + RULE_ID, issues.get(0).getAsJsonObject().get("message").getAsString());
        assertEquals(1, f.getAsJsonObject("issue_counts").get("open_warning").getAsInt());
    }

    @Test
    void infoDoesNotCount() {
        JsonObject f = facts(ops(row(RuleFindingsSink.HELD_BACK_ID, "info", true)));
        assertEquals(0, f.getAsJsonObject("issue_counts").get("open_warning").getAsInt());
        assertEquals(0, f.getAsJsonObject("issue_counts").get("open_critical").getAsInt());
    }

    @Test
    void digestSelectsRuleRow() {
        JsonObject entry = digest(ops(row(RULE_ID, "warning", true)));
        assertEquals(RULE_ID, entry.getAsJsonObject("top_action").get("code").getAsString());
    }

    @Test
    void noticeNotInBrief() {
        for (String id : List.of("issue.rulebook.held-back", "issue.rulebook.update-failed")) {
            JsonObject withNotice = facts(ops(row(id, "info", true)));
            JsonObject without = withNotice.deepCopy();
            without.add("issues", new JsonArray());
            assertEquals(TldrBuilder.buildTldr(without), TldrBuilder.buildTldr(withNotice), id);
        }
    }

    @Test
    void noticeNotDigestTopAction() {
        JsonObject entry = digest(ops(row(RuleFindingsSink.HELD_BACK_ID, "info", true)));
        assertTrue(entry.get("top_action").isJsonNull());
    }

    @Test
    void digestSurvivesAJsonNullId() {
        JsonObject o = ops(row(RULE_ID, "warning", true));
        o.getAsJsonArray("issues_live").get(0).getAsJsonObject().add("id", com.google.gson.JsonNull.INSTANCE);
        JsonObject entry = digest(o);
        assertTrue(entry != null);
    }

    @Test
    void javaInfoRowUnchanged() {
        JsonObject o = ops(row("BACKUP_STALE", "info", false));
        assertEquals(EXPECTED_TLDR, TldrBuilder.buildTldr(facts(o)));
        assertEquals(EXPECTED_TOP, digest(o).get("top_action").toString());
    }

    private static final String EXPECTED_TLDR = "Server is up and logging normally.";
    private static final String EXPECTED_TOP =
            "{\"code\":\"BACKUP_STALE\",\"severity\":\"info\",\"message\":\"Message for BACKUP_STALE.\",\"tab_link\":\"issues\"}";

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
