package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.panel.HostChoices;
import dev.mcstatus.watchtower.core.panel.HostMemorySteps;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crash route words a memory crash's fix plan for the current setup; other crashes are left alone. */
class CrashHostStepsTest {

    private static JsonArray rows(String category) {
        return JsonParser.parseString("[{\"file\":\"crash-a.txt\",\"mtime\":1794736800,\"failure_kind\":\"mod_runtime\","
                + "\"category\":\"" + category + "\"}]").getAsJsonArray();
    }

    private static List<String> stepsOfFirst(JsonObject grouped) {
        JsonObject member = grouped.getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        List<String> out = new ArrayList<>();
        for (JsonElement e : member.getAsJsonObject("fix_plan").getAsJsonArray("steps")) {
            out.add(e.getAsString());
        }
        return out;
    }

    @Test
    void aMemoryCrashCardCarriesTheStepsForTheSetup() {
        List<String> steps = HostMemorySteps.forHost(HostChoices.resolve("shockbyte", null));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), rows("OOM_heap"), null,
                new JsonObject(), null, Map.of(), steps);
        assertTrue(stepsOfFirst(out).containsAll(steps), stepsOfFirst(out).toString());
        assertTrue(stepsOfFirst(out).stream().anyMatch(s -> s.contains("Shockbyte")));
    }

    @Test
    void aMemoryCrashThatAlreadyHasAPlanIsWordedAgainForTheCurrentChoice() {
        JsonArray summaries = JsonParser.parseString("[{\"file\":\"crash-a.txt\",\"title\":\"Out of memory\","
                + "\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\","
                + "\"fix_plan\":{\"headline\":\"Old\",\"steps\":[\"Old step.\"]}}]").getAsJsonArray();
        List<String> steps = HostMemorySteps.forHost(HostChoices.resolve("docker", null));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, new JsonArray(), null,
                new JsonObject(), null, Map.of(), steps);
        assertTrue(stepsOfFirst(out).containsAll(steps), stepsOfFirst(out).toString());
        assertFalse(stepsOfFirst(out).contains("Old step."));
    }

    @Test
    void aMetaspaceCrashGetsNoHostSteps() {
        List<String> steps = HostMemorySteps.forHost(HostChoices.resolve("shockbyte", null));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), rows("OOM_metaspace"), null,
                new JsonObject(), null, Map.of(), steps);
        for (String s : steps) {
            assertFalse(stepsOfFirst(out).contains(s), s);
        }
    }

    @Test
    void changingToAnOwnMachineTakesTheOldSetupLinesOffAStoredPlan() {
        List<String> old = HostMemorySteps.forHost(HostChoices.resolve("docker", null));
        JsonArray summaries = JsonParser.parseString("[{\"file\":\"crash-a.txt\",\"title\":\"Out of memory\","
                + "\"failure_kind\":\"mod_runtime\",\"category\":\"OOM_heap\","
                + "\"fix_plan\":{\"headline\":\"Old\",\"steps\":[\"" + old.get(0) + "\"]}}]").getAsJsonArray();
        List<String> self = HostMemorySteps.forHost(HostChoices.resolve("self", null));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, new JsonArray(), null,
                new JsonObject(), null, Map.of(), self);
        assertFalse(stepsOfFirst(out).contains(old.get(0)), stepsOfFirst(out).toString());
    }

    @Test
    void aCrashThatIsNotAboutMemoryGetsNoHostSteps() {
        List<String> steps = HostMemorySteps.forHost(HostChoices.resolve("shockbyte", null));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), rows("MOD_LOAD"), null,
                new JsonObject(), null, Map.of(), steps);
        for (String s : steps) {
            assertFalse(stepsOfFirst(out).contains(s), s);
        }
    }

    @Test
    void noStepsGivenLeavesThePlanAsBefore() {
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), rows("OOM_heap"), null,
                new JsonObject(), null, Map.of(), null);
        assertEquals(stepsOfFirst(DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), rows("OOM_heap"), null,
                new JsonObject(), null, Map.of())), stepsOfFirst(out));
    }
}
