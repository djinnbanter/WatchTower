package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScorecardCrashReviewTest {

    @Test
    void cacheZeroStaysZero() {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0);
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);
        JsonObject facts = factsWithSummary("crash-a.txt", false);
        JsonObject card = ScorecardBuilder.build(facts, ops, null, 19.5, 50, 8);
        assertEquals(0, card.getAsJsonObject("crashes").get("unreviewed").getAsInt());
    }

    @Test
    void missingCacheUsesTheProjection() {
        JsonObject facts = factsWithSummary("crash-a.txt", true);
        JsonArray summaries = facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        JsonObject second = new JsonObject();
        second.addProperty("file", "crash-b.txt");
        summaries.add(second);
        JsonObject card = ScorecardBuilder.build(facts, new JsonObject(), null, 19.5, 50, 8);
        assertEquals(1, card.getAsJsonObject("crashes").get("unreviewed").getAsInt());
    }

    private static JsonObject factsWithSummary(String file, boolean acked) {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        facts.add("health", health);
        JsonObject optional = new JsonObject();
        JsonArray summaries = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", file);
        summaries.add(row);
        optional.add("crash_summaries", summaries);
        JsonObject acks = new JsonObject();
        if (acked) {
            acks.add(file, new JsonObject());
        }
        optional.add("acknowledged_crashes", acks);
        facts.add("optional", optional);
        return facts;
    }
}
