package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B1 of the AMP beta.1 feedback: a trimmed copy of the ops cache of the AMP server (five mods with data files the game
 * could not load, two mods with skipped client code, a Fabric jar, a stale backup). It used to raise 13 rows, four of
 * them about the same log lines twice. It must now raise one row for the data files and one for the client code.
 */
class AmpBeta1IssueFloodTest {

    private static JsonObject cache() throws Exception {
        try (Reader r = new InputStreamReader(
                AmpBeta1IssueFloodTest.class.getResourceAsStream("/amp-beta1-ops-cache.json"), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    private static List<IssuesLiveRecord> rows() throws Exception {
        return LiveRuleSupport.raise(cache(), List.of(), "2026-12-14T00:21:10Z");
    }

    @Test
    void oneRowForTheDataFilesOfEveryMod() throws Exception {
        List<IssuesLiveRecord> rows = rows();
        IssuesLiveRecord row = one(rows, "issue.mod.data-files");
        assertEquals("warning", row.severity());
        assertTrue(row.message().startsWith("4 mods have data files the game could not load: "), row.message());
        // Worst first: railways has the most log lines.
        assertTrue(row.message().contains("railways, create_connected, createcasing and create_things_and_misc"),
                row.message());
        // The summary has no raw file ids; the evidence lists the mods with their counts.
        assertFalse(row.message().contains(":blocks/"), row.message());
        assertEquals(4, row.evidenceRefs().size(), row.evidenceRefs().toString());
        assertTrue(row.evidenceRefs().get(0).startsWith("railways: 984 log lines"), row.evidenceRefs().get(0));
        assertEquals(3, row.fixSteps().size());
        assertTrue(row.fixSteps().get(0).startsWith("Check for an update of railways, "), row.fixSteps().get(0));
        for (String mod : List.of("railways", "create-connected", "createcasing", "create-things-and-misc")) {
            assertFalse(has(rows, "issue.mod.log." + mod), mod);
        }
    }

    @Test
    void otherMessagesOfAModKeepTheirOwnRow() throws Exception {
        // thirstcanteen has a version-mismatch line, not data files.
        assertEquals("info", one(rows(), "issue.mod.log.thirstcanteen").severity());
    }

    @Test
    void noDatapackRegistryDuplicates() throws Exception {
        assertTrue(rows().stream().noneMatch(r -> "issue.script.datapack-registry".equals(r.ruleId())),
                rows().stream().map(IssuesLiveRecord::id).toList().toString());
    }

    @Test
    void oneRowNamesTheClientCodeMods() throws Exception {
        IssuesLiveRecord row = one(rows(), "issue.known.client-class-skipped");
        assertEquals("info", row.severity());
        assertEquals("The server skipped client-only code in these mods: struts and create_sa. This is normal and needs no fix.",
                row.message());
    }

    @Test
    void theOtherRowsStay() throws Exception {
        List<IssuesLiveRecord> rows = rows();
        assertTrue(rows.stream().anyMatch(r -> "issue.mod.wrong-loader".equals(r.ruleId())),
                rows.stream().map(IssuesLiveRecord::id).toList().toString());
        assertTrue(has(rows, "issue.backup.stale"), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        // data files, client code, thirstcanteen, wrong loader, backup
        assertEquals(5, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
    }
    /** The Issues page: the peek entries of the same mods must not come back as one row per mod. */
    @Test
    void theIssuesListHasNoRowPerMod() throws Exception {
        JsonObject c = cache();
        com.google.gson.JsonArray live = new com.google.gson.JsonArray();
        rows().forEach(r -> live.add(r.toJson()));
        c.add("issues_live", live);
        com.google.gson.JsonArray list = IssueListBuilder.build(c, c, List.of());
        List<String> keys = new java.util.ArrayList<>();
        list.forEach(e -> keys.add(e.getAsJsonObject().get("key").getAsString()));
        assertTrue(keys.stream().noneMatch(k -> k.startsWith("mod:")), keys.toString());
        assertEquals(1, keys.stream().filter(k -> k.contains("data-files")).count(), keys.toString());
    }
}
