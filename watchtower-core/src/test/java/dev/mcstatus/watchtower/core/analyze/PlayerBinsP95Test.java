package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B10: each player bin also carries the worst-5% tick time, heap, CPU and low-TPS minutes, from the minute rows. */
class PlayerBinsP95Test {

    private static JsonObject row(int players, Double p95, Double heap, Double cpu, boolean low) {
        JsonObject r = new JsonObject();
        r.addProperty("players_max", players);
        r.addProperty("mspt_avg", 20.0);
        r.addProperty("tps_avg", 20.0);
        if (p95 != null) {
            r.addProperty("mspt_p95", p95);
        }
        if (heap != null) {
            r.addProperty("heap_used_gb_avg", heap);
        }
        if (cpu != null) {
            r.addProperty("cpu_pct_avg", cpu);
        }
        r.addProperty("low_tps_flag", low);
        return r;
    }

    private static JsonObject bin(JsonArray bins, String band) {
        for (var el : bins) {
            if (band.equals(el.getAsJsonObject().get("players_band").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("no bin " + band);
    }

    @Test
    void binsCarryTheMeanOfTheMinuteP95sAndTheOtherAverages() {
        List<JsonObject> rows = new ArrayList<>();
        // Empty server: three minutes.
        rows.add(row(0, 10.0, 4.0, 10.0, false));
        rows.add(row(0, 20.0, 4.5, 20.0, false));
        rows.add(row(0, 30.0, 5.0, 30.0, true));
        // Busy: peak 3 gives one player per band.
        rows.add(row(3, 60.0, 8.0, 50.0, true));
        rows.add(row(3, 80.0, 9.0, 70.0, true));
        JsonArray bins = PerformanceInsightEngine.buildPlayerBins(rows).bins;

        JsonObject empty = bin(bins, "0");
        assertEquals(20.0, empty.get("mspt_p95").getAsDouble(), 0.001);
        assertEquals(4.5, empty.get("heap_avg_gb").getAsDouble(), 0.001);
        assertEquals(20.0, empty.get("cpu_avg_pct").getAsDouble(), 0.001);
        assertEquals(1, empty.get("low_tps_minutes").getAsInt());

        JsonObject busy = bin(bins, "3");
        assertEquals(70.0, busy.get("mspt_p95").getAsDouble(), 0.001);
        assertEquals(8.5, busy.get("heap_avg_gb").getAsDouble(), 0.001);
        assertEquals(60.0, busy.get("cpu_avg_pct").getAsDouble(), 0.001);
        assertEquals(2, busy.get("low_tps_minutes").getAsInt());
    }

    @Test
    void minutesWithoutAValueDoNotPullTheMeanDown() {
        List<JsonObject> rows = new ArrayList<>();
        rows.add(row(0, 40.0, 6.0, 30.0, false));
        rows.add(row(0, null, null, null, false));
        rows.add(row(0, 50.0, 8.0, 50.0, false));
        JsonObject b = PerformanceInsightEngine.buildPlayerBins(rows).bins.get(0).getAsJsonObject();
        assertEquals(3, b.get("minutes").getAsInt());
        assertEquals(45.0, b.get("mspt_p95").getAsDouble(), 0.001);
        assertEquals(7.0, b.get("heap_avg_gb").getAsDouble(), 0.001);
        assertEquals(40.0, b.get("cpu_avg_pct").getAsDouble(), 0.001);
    }

    @Test
    void aBinWithNoValuesGivesNullAndZeroLowMinutes() {
        List<JsonObject> rows = new ArrayList<>();
        rows.add(row(0, null, null, null, false));
        JsonObject b = PerformanceInsightEngine.buildPlayerBins(rows).bins.get(0).getAsJsonObject();
        assertTrue(b.has("mspt_p95") && b.get("mspt_p95").isJsonNull());
        assertTrue(b.get("heap_avg_gb").isJsonNull());
        assertTrue(b.get("cpu_avg_pct").isJsonNull());
        assertEquals(0, b.get("low_tps_minutes").getAsInt());
    }
}
