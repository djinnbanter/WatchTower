package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** An old stored oom / mod_load row leaves the crash route mapped. Stored input is not changed. */
class CrashRoutesLegacyKindTest {

    private static JsonArray arr(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    @Test
    void summaryRowsComeOutMapped() {
        JsonArray summaries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"oom\"},"
                + "{\"file\":\"b.txt\",\"failure_kind\":\"mod_load\"},"
                + "{\"file\":\"c.txt\",\"failure_kind\":\"mod_load\",\"rule_id\":\"crash.x\"},"
                + "{\"file\":\"d.txt\",\"failure_kind\":\"watchdog\"}]");
        String before = summaries.toString();
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, new JsonArray());
        assertEquals("host_resource", out.get(0).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals("mod_load_dependency", out.get(1).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals("unknown", out.get(2).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals("watchdog", out.get(3).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals(before, summaries.toString());
    }

    @Test
    void opsOnlyEntriesComeOutMapped() {
        JsonArray entries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"oom\"}]");
        JsonArray out = CrashRoutes.mergeCrashRows(new JsonArray(), entries);
        assertEquals("host_resource", out.get(0).getAsJsonObject().get("failure_kind").getAsString());
    }

    @Test
    void overlayFromOldOpsEntryIsMapped() {
        JsonArray summaries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"unknown\"}]");
        JsonArray entries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"oom\"}]");
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, entries);
        assertEquals("host_resource", out.get(0).getAsJsonObject().get("failure_kind").getAsString());
    }

    /** The branch where the facts have no crash rows at all and only ops-cache entries remain. */
    @Test
    void noSummariesBranchMapsOldKinds() {
        JsonArray entries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"oom\"},"
                + "{\"file\":\"b.txt\",\"failure_kind\":\"mod_load\"},"
                + "{\"file\":\"c.txt\",\"failure_kind\":\"mod_load\",\"rule_id\":\"crash.x\"}]");
        String before = entries.toString();
        JsonArray out = CrashRoutes.mergeCrashRows(null, entries);
        assertEquals("host_resource", out.get(0).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals("mod_load_dependency", out.get(1).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals("unknown", out.get(2).getAsJsonObject().get("failure_kind").getAsString());
        assertEquals(before, entries.toString());
    }

    /** Facts rows exist, and an ops-cache entry for another file rides along. */
    @Test
    void opsRowMissingFromFactsIsMapped() {
        JsonArray summaries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"watchdog\"}]");
        JsonArray entries = arr("[{\"file\":\"b.txt\",\"failure_kind\":\"oom\"}]");
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, entries);
        assertEquals(2, out.size());
        assertEquals("host_resource", out.get(1).getAsJsonObject().get("failure_kind").getAsString());
    }

    /** A row saved by an older build comes out with one rule key, rule_id; the saved rows are not changed. */
    @Test
    void oldMatchedRuleIdComesOutAsRuleId() {
        JsonArray summaries = arr("[{\"file\":\"a.txt\",\"failure_kind\":\"watchdog\",\"matched_rule_id\":\"crash.old\"},"
                + "{\"file\":\"b.txt\",\"failure_kind\":\"watchdog\",\"rule_id\":\"crash.new\",\"matched_rule_id\":\"crash.old\"}]");
        JsonArray entries = arr("[{\"file\":\"c.txt\",\"failure_kind\":\"watchdog\",\"matched_rule_id\":\"crash.ops\"}]");
        String before = summaries.toString() + entries;
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, entries);
        assertEquals("crash.old", out.get(0).getAsJsonObject().get("rule_id").getAsString());
        assertEquals("crash.new", out.get(1).getAsJsonObject().get("rule_id").getAsString());
        assertEquals("crash.ops", out.get(2).getAsJsonObject().get("rule_id").getAsString());
        for (int i = 0; i < out.size(); i++) {
            assertEquals(false, out.get(i).getAsJsonObject().has("matched_rule_id"), "row " + i);
        }
        JsonArray opsOnly = CrashRoutes.mergeCrashRows(null, entries);
        assertEquals("crash.ops", opsOnly.get(0).getAsJsonObject().get("rule_id").getAsString());
        assertEquals(false, opsOnly.get(0).getAsJsonObject().has("matched_rule_id"));
        assertEquals(before, summaries.toString() + entries);
    }
}
