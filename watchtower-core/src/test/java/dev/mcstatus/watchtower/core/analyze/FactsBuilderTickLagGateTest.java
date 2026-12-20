package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FactsBuilderTickLagGateTest {

    @Test
    void oneCantKeepUpLineDoesNotOpenTickLag() {
        JsonObject facts = FactsBuilder.buildFacts(staging(1), limits());
        assertFalse(hasTickLag(facts));
    }

    @Test
    void fiveCantKeepUpLinesOpenTickLag() {
        JsonObject facts = FactsBuilder.buildFacts(staging(5), limits());
        assertEquals(1, tickLagCount(facts));
    }

    /** LL2 #2: one past "Can't keep up" spike is not slow ticks now, even in a snapshot an older build wrote. */
    @Test
    void logEstimateTickTimeIsNotTicksNow() {
        JsonObject staging = staging(1);
        JsonObject mc = staging.getAsJsonObject("minecraft");
        mc.addProperty("worst_tick_lag_ms", 4012.0);
        JsonObject tps = new JsonObject();
        tps.addProperty("source", "log-estimate");
        JsonObject ow = new JsonObject();
        ow.addProperty("tps", 0.0);
        ow.addProperty("mspt", 4012.0);
        tps.add("overworld", ow);
        mc.add("tps", tps);
        JsonObject facts = FactsBuilder.buildFacts(staging, limits());
        assertEquals(0, issueCount(facts, "issue.lag.mspt-now"));
    }

    @Test
    void liveTickTimeStillRaisesTicksNow() {
        JsonObject staging = staging(1);
        JsonObject tps = new JsonObject();
        tps.addProperty("source", "spark");
        JsonObject ow = new JsonObject();
        ow.addProperty("tps", 11.8);
        ow.addProperty("mspt", 85.0);
        tps.add("overworld", ow);
        staging.getAsJsonObject("minecraft").add("tps", tps);
        JsonObject facts = FactsBuilder.buildFacts(staging, limits());
        assertEquals(1, issueCount(facts, "issue.lag.mspt-now"));
    }

    private static int issueCount(JsonObject facts, String id) {
        int n = 0;
        JsonArray issues = facts.getAsJsonArray("issues");
        for (int i = 0; i < issues.size(); i++) {
            if (id.equals(issues.get(i).getAsJsonObject().get("id").getAsString())) {
                n++;
            }
        }
        return n;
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
            if ("issue.lag.cant-keep-up".equals(issues.get(i).getAsJsonObject().get("id").getAsString())) {
                n++;
            }
        }
        return n;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
