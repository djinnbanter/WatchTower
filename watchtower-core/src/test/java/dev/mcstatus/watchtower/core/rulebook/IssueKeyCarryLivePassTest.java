package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStoreTestAdapters;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * R44 final fix round: the one-time key carry followed by real live passes. A reviewed row the carry renamed stays
 * reviewed when the detector sends it again, and a stale ranked mod peek raises no second row next to the renamed
 * one before the next log scan rebuilds the peek.
 */
class IssueKeyCarryLivePassTest {

    private static final String OLD_JOIN = "JOIN_SYNC:missing_mod|Steve|farmersdelight,jei";
    private static final String NEW_JOIN = IssueKeyMoves.joinKey("missing_mod", List.of("farmersdelight", "jei"));

    record Engine(String name, StateStore state, OpsStore ops) {
        @Override
        public String toString() {
            return name;
        }
    }

    @AfterAll
    static void cleanUp() throws Exception {
        StateStoreTestAdapters.cleanUp();
        OpsStoreTestAdapters.cleanUp();
    }

    static Stream<Arguments> engines() throws Exception {
        List<StateStoreTestAdapters.Named> states = StateStoreTestAdapters.all();
        List<OpsStoreTestAdapters.Named> ops = OpsStoreTestAdapters.all();
        assertEquals(states.size(), ops.size());
        return Stream.iterate(0, i -> i + 1).limit(states.size())
                .map(i -> Arguments.of(new Engine(states.get(i).name(), states.get(i).store(), ops.get(i).store())));
    }

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static JsonObject joinClinic() {
        return obj("{\"entries\":[{\"key\":\"missing_mod|Steve|farmersdelight,jei\",\"kind\":\"missing_mod\","
                + "\"player\":\"Steve\",\"time\":\"2026-11-08T11:50:00Z\","
                + "\"missing\":[{\"mod_id\":\"farmersdelight\"},{\"mod_id\":\"jei\"}],\"extra\":[],"
                + "\"wrong_version\":[]}]}");
    }

    private static JsonObject modPeek(String... ids) {
        JsonArray entries = new JsonArray();
        for (String id : ids) {
            String mod = id.replaceFirst("^MOD-", "").replaceFirst("-\\d+$", "");
            entries.add(obj("{\"id\":\"" + id + "\",\"mod_id\":\"" + mod + "\",\"severity\":\"warning\","
                    + "\"message\":\"" + mod + " logged errors\"}"));
        }
        JsonObject block = new JsonObject();
        block.add("entries", entries);
        return block;
    }

    private static void livePass(OpsStore ops) throws IOException {
        OpsCacheWriter.refreshIssuesLive(ops, true, 14, DetectorSettings.allOn(), 48,
                IssueSuppressionStore.load(null, "", ""), RulebookService.builtin());
    }

    private static List<JsonObject> rows(OpsStore ops, String key) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement el : ops.readDocument().getAsJsonArray("issues_live")) {
            JsonObject r = el.getAsJsonObject();
            if (key.equalsIgnoreCase(r.get("key").getAsString())) {
                out.add(r);
            }
        }
        return out;
    }

    private static int openModCount(OpsStore ops) throws IOException {
        int n = 0;
        for (JsonElement el : ops.readDocument().getAsJsonArray("issues_live")) {
            JsonObject r = el.getAsJsonObject();
            if ("open".equals(r.get("status").getAsString()) && r.get("key").getAsString().startsWith("issue.mod.log.")) {
                n++;
            }
        }
        return n;
    }

    @ParameterizedTest
    @MethodSource("engines")
    void carriedReviewedRowStaysReviewedOnLivePass(Engine e) throws IOException {
        e.state().write(new JsonObject());
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"MOD-create-0\",\"key\":\"MOD-create-0\",\"status\":\"reviewed\",\"window\":\"live\","
                    + "\"severity\":\"warning\",\"evidence_fingerprint\":\"mod:MOD-create-0\","
                    + "\"first_seen\":\"2026-10-05T00:00:00Z\"}"));
            live.add(obj("{\"id\":\"" + OLD_JOIN + "\",\"key\":\"" + OLD_JOIN + "\",\"status\":\"reviewed\","
                    + "\"window\":\"live\",\"severity\":\"warning\","
                    + "\"evidence_fingerprint\":\"join_sync:missing_mod|Steve|farmersdelight,jei\","
                    + "\"first_seen\":\"2026-09-20T00:00:00Z\"}"));
            save.document().add("issues_live", live);
            save.document().add("join_clinic", joinClinic());
            save.document().add("mod_issues", modPeek("MOD-create-0"));
        });

        assertFalse(IssueKeyMigration.apply(e.state(), e.ops()).failed());
        assertFalse(IssueIdMigration.apply(e.state(), e.ops()).failed());

        // The join row is detected on the first live pass after the carry.
        livePass(e.ops());
        List<JsonObject> join = rows(e.ops(), IssueIdMoves.live(NEW_JOIN).orElseThrow().key());
        assertEquals(1, join.size());
        assertEquals("reviewed", join.get(0).get("status").getAsString(),
                "the carried join row must stay reviewed when the detector sends it again");

        // The next log scan rebuilds the peek with the unranked id; the mod row is detected again.
        e.ops().save(save -> save.document().add("mod_issues", modPeek("MOD-create")));
        livePass(e.ops());
        List<JsonObject> mod = rows(e.ops(), "issue.mod.log.create");
        assertEquals(1, mod.size());
        assertEquals("reviewed", mod.get(0).get("status").getAsString(),
                "the carried mod row must stay reviewed when the rebuilt peek sends it again");
        assertEquals("reviewed", rows(e.ops(), IssueIdMoves.live(NEW_JOIN).orElseThrow().key()).get(0).get("status").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void stalePeekRaisesNoRankedRowBeforeNextScan(Engine e) throws IOException {
        e.state().write(new JsonObject());
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"MOD-create-0\",\"key\":\"MOD-create-0\",\"status\":\"open\",\"window\":\"live\","
                    + "\"severity\":\"warning\",\"evidence_fingerprint\":\"mod:MOD-create-0\"}"));
            live.add(obj("{\"id\":\"MOD-sable-1\",\"key\":\"MOD-sable-1\",\"status\":\"open\",\"window\":\"live\","
                    + "\"severity\":\"warning\",\"evidence_fingerprint\":\"mod:MOD-sable-1\"}"));
            save.document().add("issues_live", live);
            // The pre-R44 peek: ranked ids, kept until a log scan with new data rebuilds it.
            save.document().add("mod_issues", modPeek("MOD-create-0", "MOD-sable-1", "MOD-ae2-2"));
        });
        assertFalse(IssueKeyMigration.apply(e.state(), e.ops()).failed());
        assertFalse(IssueIdMigration.apply(e.state(), e.ops()).failed());
        int openBefore = openModCount(e.ops());
        JsonArray peek = e.ops().readDocument().getAsJsonObject("mod_issues").getAsJsonArray("entries");
        List<String> peekIds = new ArrayList<>();
        peek.forEach(el -> peekIds.add(el.getAsJsonObject().get("id").getAsString()));
        assertEquals(List.of("MOD-create", "MOD-sable", "MOD-ae2"), peekIds, "the carry renames the peek ids too");

        livePass(e.ops());
        for (JsonElement el : e.ops().readDocument().getAsJsonArray("issues_live")) {
            String key = el.getAsJsonObject().get("key").getAsString();
            assertTrue(IssueKeyMoves.legacyModTarget(key).isEmpty(), "no ranked mod row after the live pass: " + key);
        }
        assertEquals(1, rows(e.ops(), "issue.mod.log.create").size());
        assertEquals(1, rows(e.ops(), "issue.mod.log.sable").size());
        assertEquals(openBefore + 1, openModCount(e.ops()), "only the new mod (ae2) adds an open row");
    }

    @Test
    void aPeekTheCarryHasNotReachedYetStillGivesTheUnrankedKey() {
        JsonObject cache = new JsonObject();
        cache.add("mod_issues", modPeek("MOD-create-3", "MOD-lucky-block-1"));
        List<IssuesLiveRecord> rows = dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(cache);
        assertEquals(List.of("issue.mod.log.create", "issue.mod.log.lucky-block"),
                rows.stream().map(IssuesLiveRecord::key).toList(),
                "the rule keys the row by the entry's mod_id, so a rank on the peek id never reaches the key");
        assertEquals("MOD-create", rows.get(0).legacyKey());

        // A mod whose own id ends in -<digits> keeps it, and two entries for one mod give one row.
        JsonObject digits = new JsonObject();
        JsonArray entries = new JsonArray();
        entries.add(obj("{\"id\":\"MOD-foo-2\",\"mod_id\":\"foo-2\",\"severity\":\"warning\",\"message\":\"m\"}"));
        entries.add(obj("{\"id\":\"MOD-foo-2-4\",\"mod_id\":\"foo-2\",\"severity\":\"warning\",\"message\":\"m\"}"));
        JsonObject block = new JsonObject();
        block.add("entries", entries);
        digits.add("mod_issues", block);
        assertEquals(List.of("issue.mod.log.foo-2"),
                dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(digits).stream().map(IssuesLiveRecord::key).toList());
    }
}
