package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** R66: the live scan's sentence and ticking object survive the merge with the report summaries. */
class CrashRowsLiveSentenceTest {

    private static final String SENTENCE = "The block crashed while it was running. Back up the world first.";
    private static final String FILE = "crash-2026-04-21_21.35.01-server.txt";

    private static JsonObject ticking() {
        JsonObject t = new JsonObject();
        t.addProperty("kind", "block_entity");
        t.addProperty("type", "create:encased_fluid_pipe");
        return t;
    }

    private static JsonObject scanEntry() {
        JsonObject e = new JsonObject();
        e.addProperty("file", FILE);
        e.addProperty("mtime", 1_700_000_000L);
        e.addProperty("failure_kind", "mod_runtime");
        e.addProperty("rule_id", "crash.world.ticking-block");
        e.addProperty("rule_summary", SENTENCE);
        e.add("ticking", ticking());
        return e;
    }

    private static JsonArray rows(JsonObject... o) {
        JsonArray a = new JsonArray();
        for (JsonObject x : o) {
            a.add(x);
        }
        return a;
    }

    @Test
    void entriesOnlyKeepsTheSentenceAndTicking() {
        JsonArray out = CrashRoutes.mergeCrashRows(new JsonArray(), rows(scanEntry()));
        JsonObject row = out.get(0).getAsJsonObject();
        assertEquals(SENTENCE, row.get("rule_summary").getAsString());
        assertEquals("create:encased_fluid_pipe", row.getAsJsonObject("ticking").get("type").getAsString());
    }

    @Test
    void aReportRowWithoutThemGetsThemFromTheScanEntry() {
        JsonObject facts = new JsonObject();
        facts.addProperty("file", FILE);
        facts.addProperty("failure_kind", "mod_runtime");
        JsonArray out = CrashRoutes.mergeCrashRows(rows(facts), rows(scanEntry()));
        JsonObject row = out.get(0).getAsJsonObject();
        assertEquals(1, out.size());
        assertEquals(SENTENCE, row.get("rule_summary").getAsString());
        assertEquals("block_entity", row.getAsJsonObject("ticking").get("kind").getAsString());
    }

    @Test
    void aReportRowsOwnSentenceIsNotOverwritten() {
        JsonObject facts = new JsonObject();
        facts.addProperty("file", FILE);
        facts.addProperty("rule_summary", "From the report.");
        JsonArray out = CrashRoutes.mergeCrashRows(rows(facts), rows(scanEntry()));
        assertEquals("From the report.", out.get(0).getAsJsonObject().get("rule_summary").getAsString());
        assertFalse(out.get(0).getAsJsonObject().has("matched_rule_id"));
    }
}
