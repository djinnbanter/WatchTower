package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStoreTestAdapters;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * R11 task 13, fix round 2: the one-time carry moves an old world row by the severity it stored. A stored critical
 * row goes to the critical twin and a warning row to the warning rule, so the row the live pass raises next is the
 * row the carry made. The admin's review and the first-seen day survive, on json, memory and sqlite.
 */
class WorldCarryCriticalTest {

    private static final String OLD_KEY = "WORLD_PRESSURE:item_storm:minecraft:overworld";
    private static final String WARN_KEY = "issue.world.item-storm.minecraft-overworld";
    private static final String CRIT_KEY = "issue.world.item-storm-critical.minecraft-overworld";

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

    /** The scan's world block: {@code items} dropped items at a 40 percent share, streak well past three. */
    private static JsonObject worldBlock(long items) {
        return obj("{\"learning\":false,\"correlated_with_mspt\":false,\"dimensions\":[{\"id\":\"minecraft:overworld\","
                + "\"entities\":" + (items * 5 / 2) + ",\"items\":" + items + ",\"living\":0,\"players\":1,"
                + "\"baseline\":{\"entities_p95\":0}}],\"streaks\":{\"item_storm:minecraft:overworld\":6},"
                + "\"chunk_write_streaks\":{}}");
    }

    private static void seed(Engine e, String severity, String status, long items) throws IOException {
        e.state().write(new JsonObject());
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"" + OLD_KEY + "\",\"key\":\"" + OLD_KEY + "\",\"status\":\"" + status + "\","
                    + "\"window\":\"live\",\"severity\":\"" + severity + "\","
                    + "\"evidence_fingerprint\":\"world_pressure:item_storm:minecraft:overworld\","
                    + "\"first_seen\":\"2026-10-19T17:45:46.002Z\",\"enriched_at\":\"2026-10-19T17:50:00Z\"}"));
            save.document().add("issues_live", live);
            save.document().add("world_pressure", worldBlock(items));
        });
        assertFalse(IssueKeyMigration.apply(e.state(), e.ops()).failed());
        assertFalse(IssueIdMigration.apply(e.state(), e.ops()).failed());
    }

    private static void livePass(OpsStore ops) throws IOException {
        OpsCacheWriter.refreshIssuesLive(ops, true, 14, DetectorSettings.allOn(), 48,
                IssueSuppressionStore.load(null, "", ""), RulebookService.builtin());
    }

    private static List<JsonObject> worldRows(OpsStore ops) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement el : ops.readDocument().getAsJsonArray("issues_live")) {
            JsonObject r = el.getAsJsonObject();
            if (r.get("key").getAsString().startsWith("issue.world.item-storm")) {
                out.add(r);
            }
        }
        return out;
    }

    @ParameterizedTest
    @MethodSource("engines")
    void carriedReviewedCriticalRowStaysReviewed(Engine e) throws IOException {
        seed(e, "critical", "reviewed", 4000);
        List<JsonObject> carried = worldRows(e.ops());
        assertEquals(1, carried.size());
        assertEquals(CRIT_KEY, carried.get(0).get("key").getAsString(), "a stored critical row moves to the critical id");
        assertEquals("issue.world.item-storm-critical", carried.get(0).get("rule_id").getAsString());
        assertEquals(OLD_KEY, carried.get(0).get("legacy_key").getAsString());

        livePass(e.ops());
        List<JsonObject> rows = worldRows(e.ops());
        assertEquals(1, rows.size(), "no second row opens next to the carried one: " + rows);
        JsonObject row = rows.get(0);
        assertEquals(CRIT_KEY, row.get("key").getAsString());
        assertEquals("reviewed", row.get("status").getAsString(), "the carried review survives its first live pass");
        assertEquals("2026-10-19T17:45:46.002Z", row.get("first_seen").getAsString());
        assertEquals("2026-10-19T17:50:00Z", row.get("enriched_at").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void carriedReviewedWarningRowStaysReviewed(Engine e) throws IOException {
        seed(e, "warning", "reviewed", 2000);
        assertEquals(WARN_KEY, worldRows(e.ops()).get(0).get("key").getAsString());
        livePass(e.ops());
        List<JsonObject> rows = worldRows(e.ops());
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("reviewed", rows.get(0).get("status").getAsString());
        assertEquals("2026-10-19T17:45:46.002Z", rows.get(0).get("first_seen").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void carriedCriticalRowThatDroppedToWarningKeepsOneRow(Engine e) throws IOException {
        // The row was critical when stored; the storm is a warning by the first live pass. One family, one open row.
        seed(e, "critical", "reviewed", 2000);
        livePass(e.ops());
        List<JsonObject> active = new ArrayList<>();
        for (JsonObject r : worldRows(e.ops())) {
            if (!"resolved".equals(r.get("status").getAsString())) {
                active.add(r);
            }
        }
        assertEquals(1, active.size(), worldRows(e.ops()).toString());
        assertEquals(WARN_KEY, active.get(0).get("key").getAsString());
        assertEquals("reviewed", active.get(0).get("status").getAsString());
        assertEquals("2026-10-19T17:45:46.002Z", active.get(0).get("first_seen").getAsString());
    }
}
