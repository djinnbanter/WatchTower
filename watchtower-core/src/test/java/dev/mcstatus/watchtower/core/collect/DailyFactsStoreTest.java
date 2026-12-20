package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B13 and B22: one row per local day (world, backups and server folder size), kept 90 days in the state file. */
class DailyFactsStoreTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");

    @TempDir
    Path dir;

    private JsonObject section() throws Exception {
        return StateManager.loadStateObject(dir.resolve("state.json")).getAsJsonObject(DailyFactsStore.SECTION);
    }

    @Test
    void firstReadingOfADayWritesOneRowAndTheRestOfTheDayWritesNothing() throws Exception {
        Path state = dir.resolve("state.json");
        // 00:05 local on 12 Nov (05:05 UTC).
        assertTrue(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T05:05:00Z"), 40.5, 150.0, 90.0));
        assertFalse(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T17:00:00Z"), 41.0, 151.0, 91.0));
        List<JsonObject> rows = DailyFactsStore.rows(section());
        assertEquals(1, rows.size());
        assertEquals("2026-11-12", rows.get(0).get("date").getAsString());
        assertEquals(40.5, rows.get(0).get("world_gb").getAsDouble(), 0.001);
        assertEquals(150.0, rows.get(0).get("backups_gb").getAsDouble(), 0.001);
        assertEquals(90.0, rows.get(0).get("server_dir_gb").getAsDouble(), 0.001);
    }

    @Test
    void theDayIsTheLocalDayNotTheUtcDay() throws Exception {
        Path state = dir.resolve("state.json");
        // 23:30 local on 11 Nov is 04:30 UTC on 12 Nov: still 11 Nov here.
        assertTrue(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T04:30:00Z"), 40.0, null, null));
        assertEquals("2026-11-11", DailyFactsStore.rows(section()).get(0).get("date").getAsString());
        // 00:10 local on 12 Nov is a new day.
        assertTrue(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T05:10:00Z"), 40.2, null, null));
        assertEquals(2, DailyFactsStore.rows(section()).size());
    }

    @Test
    void aReadingWithNoWorldSizeIsSkippedSoTheNextScanTriesAgain() throws Exception {
        Path state = dir.resolve("state.json");
        assertFalse(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T05:05:00Z"), null, 150.0, null));
        assertTrue(DailyFactsStore.recordIfNewDay(state, NY, Instant.parse("2026-11-12T05:20:00Z"), 40.0, null, null));
        JsonObject row = DailyFactsStore.rows(section()).get(0);
        assertFalse(row.has("backups_gb"));
        assertFalse(row.has("server_dir_gb"));
    }

    @Test
    void rowsOlderThanNinetyDaysAreDropped() throws Exception {
        Path state = dir.resolve("state.json");
        Instant day = Instant.parse("2026-06-01T12:00:00Z");
        for (int i = 0; i < 100; i++) {
            DailyFactsStore.recordIfNewDay(state, ZoneId.of("UTC"), day.plusSeconds(86400L * i), 10.0 + i, null, null);
        }
        List<JsonObject> rows = DailyFactsStore.rows(section());
        assertEquals(DailyFactsStore.RETENTION_DAYS + 1, rows.size());
        assertEquals("2026-06-10", rows.get(0).get("date").getAsString());
        assertEquals("2026-09-08", rows.get(rows.size() - 1).get("date").getAsString());
    }

    @Test
    void backupGrowthIsTheDifferenceOfTheLastTwoDaysWithABackupSize() {
        JsonObject s = DailyFactsStore.sectionOf(List.of(
                fact("2026-11-08", 40.0, 100.0), fact("2026-11-09", 40.5, null), fact("2026-11-10", 41.0, 109.0)));
        // 9 GB over two days.
        assertEquals(4.5, DailyFactsStore.backupGrowthPerDay(s), 0.001);
        assertNull(DailyFactsStore.backupGrowthPerDay(DailyFactsStore.sectionOf(List.of(fact("2026-11-10", 41.0, 109.0)))));
        assertNull(DailyFactsStore.backupGrowthPerDay(null));
    }

    @Test
    void applyBackupGrowthAddsTheFieldOnlyWhenBackupsLiveExists() {
        JsonObject s = DailyFactsStore.sectionOf(List.of(fact("2026-11-09", 40.0, 100.0), fact("2026-11-10", 41.0, 103.0)));
        JsonObject body = new JsonObject();
        DailyFactsStore.applyBackupGrowth(body, s);
        assertFalse(body.has("backups_live"));
        body.add("backups_live", new JsonObject());
        DailyFactsStore.applyBackupGrowth(body, s);
        assertEquals(3.0, body.getAsJsonObject("backups_live").get("growth_gb_per_day").getAsDouble(), 0.001);
        assertNotNull(body);
    }

    @Test
    void worldGrowthForADayIsTheNextDaysReadingMinusThatDaysAndTodayUsesTheCurrentSize() {
        JsonObject s = DailyFactsStore.sectionOf(List.of(
                fact("2026-11-08", 40.0, null), fact("2026-11-09", 40.6, null), fact("2026-11-11", 41.0, null)));
        List<JsonObject> rows = DailyFactsStore.rows(s);
        assertEquals(0.6, DailyFactsStore.worldGrowth(rows, "2026-11-08", null, "2026-11-12"), 0.001);
        // 9 Nov has no row for 10 Nov: unknown, not a guess.
        assertNull(DailyFactsStore.worldGrowth(rows, "2026-11-09", null, "2026-11-12"));
        // Today: current size minus today's start reading.
        assertEquals(0.5, DailyFactsStore.worldGrowth(rows, "2026-11-11", 41.5, "2026-11-11"), 0.001);
        assertNull(DailyFactsStore.worldGrowth(rows, "2026-11-11", null, "2026-11-11"));
    }

    private static JsonObject fact(String date, Double world, Double backups) {
        JsonObject o = new JsonObject();
        o.addProperty("date", date);
        o.addProperty("world_gb", world);
        if (backups != null) {
            o.addProperty("backups_gb", backups);
        }
        return o;
    }
}
