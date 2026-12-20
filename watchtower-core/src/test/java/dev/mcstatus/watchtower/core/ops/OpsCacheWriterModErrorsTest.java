package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsCacheWriterModErrorsTest {

    private static JsonObject row(String mod, int total, Long epoch) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", mod);
        r.addProperty("top_category", "logger_error");
        r.addProperty("total", total);
        if (epoch != null) {
            r.addProperty("last_seen_epoch", epoch);
        }
        return r;
    }

    private static JsonArray arr(JsonObject... rows) {
        JsonArray a = new JsonArray();
        for (JsonObject r : rows) {
            a.add(r);
        }
        return a;
    }

    private static JsonObject cacheWith(JsonObject... rows) {
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.MOD_LOG_ENTRIES, arr(rows));
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.MOD_LOG_ERRORS, block);
        return cache;
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    @Test
    void liveTailKeepsLineTime() {
        long lineTime = now() - 3600;
        JsonArray out = OpsCacheWriter.mergeModLogErrors(new JsonObject(), arr(row("a", 1, lineTime)));
        assertEquals(lineTime, out.get(0).getAsJsonObject().get("last_seen_epoch").getAsLong());
    }

    @Test
    void liveTailNewLineMovesTime() {
        long older = now() - 7200;
        long newer = now() - 60;
        JsonArray out = OpsCacheWriter.mergeModLogErrors(cacheWith(row("a", 2, older)), arr(row("a", 1, newer)));
        JsonObject r = out.get(0).getAsJsonObject();
        assertEquals(newer, r.get("last_seen_epoch").getAsLong());
        assertEquals(3, r.get("total").getAsInt());
    }

    @Test
    void existingRowNeverMovesBack() {
        long newer = now() - 60;
        long older = now() - 7200;
        JsonArray out = OpsCacheWriter.mergeModLogErrors(cacheWith(row("a", 2, newer)), arr(row("a", 1, older)));
        assertEquals(newer, out.get(0).getAsJsonObject().get("last_seen_epoch").getAsLong());
    }

    @Test
    void totalsAddOncePerLine() {
        JsonArray out = OpsCacheWriter.mergeModLogErrors(cacheWith(row("a", 4, now() - 100)),
                arr(row("a", 2, now() - 50)));
        assertEquals(6, out.get(0).getAsJsonObject().get("total").getAsInt());
    }

    @Test
    void liveRowOlderThanWindowSkipped() {
        long old = now() - (long) OpsCacheSchema.MOD_ERROR_RETENTION_DAYS * 86400L - 3600;
        JsonArray out = OpsCacheWriter.mergeModLogErrors(new JsonObject(), arr(row("a", 1, old)));
        assertEquals(0, out.size());
    }

    @Test
    void futureRowTimeClampedToNow() {
        long before = now();
        JsonArray out = OpsCacheWriter.mergeModLogErrors(new JsonObject(), arr(row("a", 1, before + 86_400L)));
        long got = out.get(0).getAsJsonObject().get("last_seen_epoch").getAsLong();
        assertTrue(got <= now(), "stored " + got);
    }
}
