package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.DailyFactsStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B13: the scan writes one daily row from the live sizes and the stored backup total, once per local day. */
class DailyFactsScanTest {

    @TempDir
    Path dir;

    @AfterEach
    void reset() {
        DailyFactsScan.resetForTests();
    }

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void writesOneRowWithTheThreeSizesAndNothingMoreThatDay() throws Exception {
        Path state = dir.resolve("state.json");
        JsonObject live = obj("{\"storage\":{\"world_gb\":42.5,\"server_dir_gb\":97.25}}");
        JsonObject ops = obj("{\"backups_live\":{\"inventory_summary\":{\"file_count\":9,\"total_gb\":158.9}}}");
        ZoneId utc = ZoneId.of("UTC");
        assertTrue(DailyFactsScan.run(state, utc, Instant.parse("2026-11-12T00:03:00Z"), live, ops));
        assertFalse(DailyFactsScan.run(state, utc, Instant.parse("2026-11-12T09:00:00Z"), live, ops));
        List<JsonObject> rows = DailyFactsStore.rows(StateManager.loadStateObject(state).getAsJsonObject("daily_facts"));
        assertEquals(1, rows.size());
        assertEquals(42.5, rows.get(0).get("world_gb").getAsDouble(), 0.001);
        assertEquals(158.9, rows.get(0).get("backups_gb").getAsDouble(), 0.001);
        assertEquals(97.25, rows.get(0).get("server_dir_gb").getAsDouble(), 0.001);
    }

    @Test
    void noWorldSizeYetMeansNoRowAndATryOnTheNextScan() throws Exception {
        Path state = dir.resolve("state.json");
        ZoneId utc = ZoneId.of("UTC");
        assertFalse(DailyFactsScan.run(state, utc, Instant.parse("2026-11-12T00:03:00Z"), obj("{\"storage\":{}}"), obj("{}")));
        assertTrue(DailyFactsScan.run(state, utc, Instant.parse("2026-11-12T00:08:00Z"),
                obj("{\"storage\":{\"world_gb\":42.5}}"), obj("{}")));
        JsonObject row = DailyFactsStore.rows(StateManager.loadStateObject(state).getAsJsonObject("daily_facts")).get(0);
        assertNull(row.get("backups_gb"));
    }

    @Test
    void worldGbNowReadsTheLiveBody() {
        assertEquals(42.5, DailyFactsScan.worldGbNow(obj("{\"storage\":{\"world_gb\":42.5}}")), 0.001);
        assertNull(DailyFactsScan.worldGbNow(obj("{}")));
        assertNull(DailyFactsScan.worldGbNow(null));
    }
}
