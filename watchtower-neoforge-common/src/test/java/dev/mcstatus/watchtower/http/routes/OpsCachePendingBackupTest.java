package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** R29-T4: the /api/ops-cache answer shows a backup being checked as pending, from memory, never stored. */
class OpsCachePendingBackupTest {

    private static final StatusLimits LIMITS = new StatusLimits(50.0, 30);
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");

    private static JsonObject cache() {
        return JsonParser.parseString("""
                {"schema_version":3,"backups_live":{"inventory":[
                  {"file":"a.zip","path":"D:/b/a.zip","verify":{"status":"verified","mode":"light",
                   "checked_at":"2026-11-15T10:00:00+00:00","findings":[]}},
                  {"file":"b.zip","path":"D:/b/b.zip"}]}}""").getAsJsonObject();
    }

    @Test
    void answerShowsPendingForAPathBeingChecked() {
        JsonObject stored = cache();
        String before = stored.toString();
        JsonObject answer = ModRoutes.opsCacheAnswer(stored, LIMITS, NOW, Set.of("D:/b/a.zip"));
        var rows = answer.getAsJsonObject("backups_live").getAsJsonArray("inventory");
        assertEquals("pending", rows.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
        assertFalse(rows.get(1).getAsJsonObject().has("verify"));
        assertEquals(before, stored.toString(), "the stored document is not changed");
    }

    @Test
    void answerIsTheStoredRowsWhenNothingIsBeingChecked() {
        JsonObject answer = ModRoutes.opsCacheAnswer(cache(), LIMITS, NOW, Set.of());
        var rows = answer.getAsJsonObject("backups_live").getAsJsonArray("inventory");
        assertEquals("verified", rows.get(0).getAsJsonObject().getAsJsonObject("verify").get("status").getAsString());
    }
}
