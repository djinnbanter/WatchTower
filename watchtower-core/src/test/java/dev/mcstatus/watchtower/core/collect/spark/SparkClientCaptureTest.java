package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LL2 #21 (client captures say client time) and the #22 single-stall sentence reaching the tick finding. */
class SparkClientCaptureTest {

    private static JsonObject enriched(String type, String context) {
        return enriched(type, context, "");
    }

    private static JsonObject enriched(String type, String context, String extra) {
        JsonObject p = JsonParser.parseString("{\"mode\":\"execution\",\"platform\":{\"type\":\"" + type
                + "\"}," + extra + "\"context\":" + context + "}").getAsJsonObject();
        SparkRecommendationBuilder.enrich(p, LimitResolver.bookOnly(RulebookService.builtinBook()));
        return p;
    }

    private static JsonObject finding(JsonObject p, String id) {
        for (JsonElement e : p.getAsJsonArray("key_findings")) {
            if (id.equals(e.getAsJsonObject().get("id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void clientCaptureSaysClientTime() {
        JsonObject f = finding(enriched("client", "{}"), "spark.capture.mode");
        String detail = f.get("detail").getAsString();
        assertTrue(detail.contains("This profile was taken on a player's computer, not the server. "
                + "It shows client frame time."), detail);
        assertFalse(detail.contains("Server thread"), detail);
    }

    @Test
    void serverCaptureUnchanged() {
        String detail = finding(enriched("server", "{}"), "spark.capture.mode").get("detail").getAsString();
        assertTrue(detail.contains("Server thread"), detail);
    }

    @Test
    void singleHitchSummaryNamesTheStall() {
        JsonObject p = enriched("server", "{\"tps_1m\":19.9,\"mspt_p95_1m\":2,\"mspt_max_5m\":1600}",
                "\"timeline\":[{\"mspt_max\":1600}],");
        JsonObject f = finding(p, "spark.tick.health");
        assertNotNull(f);
        String s = f.get("detail").getAsString();
        assertTrue(s.contains("single stall"), s);
        assertTrue(s.contains("1600 ms") && s.contains("within 2 ms"), s);
    }

    private static String hint(boolean allocation, boolean client) {
        SparkParser.ModRollup r = new SparkParser.ModRollup("examplemod");
        r.topLabel = "Ticker.tick";
        return r.toHintJson(allocation, client, new JsonObject()).get("summary").getAsString();
    }

    @Test
    void clientHintSaysClientTime() {
        assertEquals("Ticker.tick had the highest observed share of client frame time", hint(false, true));
    }

    @Test
    void serverHintUnchanged() {
        assertEquals("Ticker.tick had the highest observed exclusive Server thread share", hint(false, false));
        assertEquals("Ticker.tick had the highest observed exclusive allocation share", hint(true, false));
    }
}
