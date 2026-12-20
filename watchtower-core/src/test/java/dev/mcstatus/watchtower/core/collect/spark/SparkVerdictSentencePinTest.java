package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R13 T4: the Spark verdict headline and summary are pinned byte for byte, so moving them into text ids
 * cannot change a sentence. {@code buildVerdict} is private, so the pin reaches it by reflection.
 */
class SparkVerdictSentencePinTest {

    private static String verdict(String profileJson, String topMod, double pct) throws Exception {
        Class<?> rollup = Class.forName(SparkParser.class.getName() + "$ModRollup");
        Map<String, Object> rollups = new LinkedHashMap<>();
        if (topMod != null) {
            Constructor<?> c = rollup.getDeclaredConstructor(String.class);
            c.setAccessible(true);
            Object r = c.newInstance(topMod);
            Field f = rollup.getDeclaredField("pct");
            f.setAccessible(true);
            f.setDouble(r, pct);
            rollups.put(topMod, r);
        }
        Method m = SparkParser.class.getDeclaredMethod("buildVerdict", JsonObject.class, Map.class, LimitResolver.class);
        m.setAccessible(true);
        JsonObject out = (JsonObject) m.invoke(null, JsonParser.parseString(profileJson).getAsJsonObject(), rollups,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        return out.get("grade").getAsString() + " | " + out.get("headline").getAsString() + " | " + out.get("summary").getAsString();
    }

    @Test
    void pinSparkVerdictSentences() throws Exception {
        assertEquals("healthy | create used the most sampled memory allocation | "
                        + "TPS 19.5 · typical tick 12 ms · slow ticks (p95) 40 ms · 3 players · 1500 entities",
                verdict("{\"mode\":\"allocation\",\"context\":{\"tps_1m\":19.5,\"mspt_mean_1m\":12.4,\"mspt_p95_1m\":40,"
                        + "\"mspt_max_5m\":100,\"players\":3,\"world_entities\":1500}}", "create", 10));
        assertEquals("degraded | create used a large share of server time — check findings below | "
                        + "TPS 15.0 · slow ticks (p95) 70 ms · worst tick 300 ms in the last 5 minutes (may have happened before this capture started)",
                verdict("{\"mode\":\"execution\",\"context\":{\"tps_1m\":15,\"mspt_p95_1m\":70,\"mspt_max_5m\":300}}", "create", 10));
        assertEquals("healthy | Tick speed looked okay — still review findings below | TPS 20.0 · slow ticks (p95) 0 ms",
                verdict("{\"mode\":\"execution\"}", null, 0));
        assertEquals("healthy | No single mod dominated memory allocation in this capture | TPS 20.0 · slow ticks (p95) 0 ms",
                verdict("{\"mode\":\"allocation\"}", null, 0));
        assertEquals("degraded | Heavy memory allocation — review the findings below | TPS 16.0 · slow ticks (p95) 0 ms",
                verdict("{\"mode\":\"allocation\",\"context\":{\"tps_1m\":16}}", null, 0));
        assertEquals("critical | Your server was lagging — start with the findings below | "
                        + "TPS 20.0 · slow ticks (p95) 0 ms · worst hitch 1.2 s in the last 5 minutes (may have happened before this capture started)",
                verdict("{\"mode\":\"execution\",\"timeline\":[{\"mspt_max\":1200}],\"context\":{\"mspt_max_5m\":1200}}", null, 0));
        assertEquals("critical | This game client was stuttering. Start with the findings below. | "
                        + "TPS 20.0 · slow ticks (p95) 0 ms · worst hitch 1.2 s in the last 5 minutes (may have happened before this capture started)",
                verdict("{\"mode\":\"execution\",\"platform\":{\"type\":\"client\"},\"timeline\":[{\"mspt_max\":1200}],\"context\":{\"mspt_max_5m\":1200}}", null, 0));
    }
}
