package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FactsBuilderTickLagGateTest {

    @Test
    void oneCantKeepUpLineDoesNotOpenTickLag() {
        JsonObject facts = FactsBuilder.buildFacts(staging(1));
        assertFalse(hasTickLag(facts));
    }

    @Test
    void fiveCantKeepUpLinesOpenTickLag() {
        JsonObject facts = FactsBuilder.buildFacts(staging(5));
        assertEquals(1, tickLagCount(facts));
    }

    private static JsonObject staging(int sessionCount) {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject mc = new JsonObject();
        mc.addProperty("cant_keep_up_session_count", sessionCount);
        staging.add("minecraft", mc);
        return staging;
    }

    private static boolean hasTickLag(JsonObject facts) {
        return tickLagCount(facts) > 0;
    }

    private static int tickLagCount(JsonObject facts) {
        int n = 0;
        JsonArray issues = facts.getAsJsonArray("issues");
        for (int i = 0; i < issues.size(); i++) {
            if ("TICK_LAG".equals(issues.get(i).getAsJsonObject().get("id").getAsString())) {
                n++;
            }
        }
        return n;
    }
}
