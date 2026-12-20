package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.DailyFactsStore;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B22: the served ops-cache carries backup growth per day from two stored daily rows, and nothing without them. */
class OpsCacheBackupGrowthTest {

    @TempDir
    Path dir;

    private static JsonObject body() {
        return JsonParser.parseString("{\"backups_live\":{\"inventory_summary\":{\"file_count\":9,\"total_gb\":158.9}}}")
                .getAsJsonObject();
    }

    @Test
    void twoDaysOfRowsGiveTheDifferencePerDay() throws Exception {
        Path state = dir.resolve("state.json");
        ZoneId utc = ZoneId.of("UTC");
        DailyFactsStore.recordIfNewDay(state, utc, Instant.parse("2026-11-10T00:05:00Z"), 40.0, 155.0, 90.0);
        DailyFactsStore.recordIfNewDay(state, utc, Instant.parse("2026-11-11T00:05:00Z"), 40.4, 158.5, 90.5);
        JsonObject b = body();
        ModRoutes.addBackupGrowth(b, state);
        assertEquals(3.5, b.getAsJsonObject("backups_live").get("growth_gb_per_day").getAsDouble(), 0.001);
    }

    @Test
    void noStateFileOrOneRowLeavesTheFieldOut() throws Exception {
        JsonObject b = body();
        ModRoutes.addBackupGrowth(b, dir.resolve("none.json"));
        assertFalse(b.getAsJsonObject("backups_live").has("growth_gb_per_day"));
        Path state = dir.resolve("state.json");
        DailyFactsStore.recordIfNewDay(state, ZoneId.of("UTC"), Instant.parse("2026-11-10T00:05:00Z"), 40.0, 155.0, 90.0);
        ModRoutes.addBackupGrowth(b, state);
        assertFalse(b.getAsJsonObject("backups_live").has("growth_gb_per_day"));
    }
}
