package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PerformanceRollupAccumulatorTest {

    @Test
    void finalizeRow_computesP95JitterAndLowTpsFlag() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        double tpsWarn = 19.5;
        for (int i = 0; i < 60; i++) {
            double tps = i == 10 ? 15.0 : 20.0;
            double mspt = 40.0 + (i % 5);
            acc.addSample(tps, mspt, 2, 6.0, 14.0, 50.0, tpsWarn);
        }
        JsonObject row = acc.finalizeRow(1_700_000_000L);
        assertEquals(15.0, row.get("tps_min").getAsDouble(), 0.01);
        assertTrue(row.get("world_save_pulse").getAsBoolean());
        assertFalse(row.get("low_tps_flag").getAsBoolean());
        assertTrue(row.get("mspt_p95").getAsDouble() >= row.get("mspt_avg").getAsDouble());
        assertTrue(row.get("mspt_jitter_max").getAsDouble() > 0);
        assertEquals(2, row.get("players_max").getAsInt());
        assertFalse(row.has("heap_pressure_pct_avg"));
    }

    @Test
    void finalizeRow_includesHeapPressureAndGcPause() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(20.0, 40.0, 1, 6.0, 14.0, 50.0, 19.5, 75.0, 4.5);
        acc.addSample(20.0, 41.0, 1, 7.5, 14.0, 50.0, 19.5, 85.0, 5.5);
        JsonObject row = acc.finalizeRow(1_700_000_060L);
        assertEquals(80.0, row.get("heap_pressure_pct_avg").getAsDouble(), 0.01);
        assertEquals(85.0, row.get("heap_pressure_pct_max").getAsDouble(), 0.01);
        assertEquals(6.75, row.get("heap_used_gb_avg").getAsDouble(), 0.01);
        assertEquals(7.5, row.get("heap_used_gb_max").getAsDouble(), 0.01);
        assertEquals(5.0, row.get("gc_pause_pct_avg").getAsDouble(), 0.01);
    }

    @Test
    void finalizeRow_includesEntityChunkColumns() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(20.0, 40.0, 1, 6.0, 14.0, 50.0, 19.5,
                null, null, null, null, null, null, 1000.0, 200.0, 50.0);
        acc.addSample(20.0, 41.0, 1, 6.0, 14.0, 50.0, 19.5,
                null, null, null, null, null, null, 4200.0, 1180.0, 800.0);
        JsonObject row = acc.finalizeRow(1_700_000_120L);
        assertEquals(4200, row.get("entities_max").getAsLong());
        assertEquals(1180, row.get("chunks_max").getAsLong());
        assertEquals(800, row.get("unattended_chunks_max").getAsLong());
    }

    @Test
    void finalizeRow_omitsEntityColumnsWhenNeverSupplied() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(20.0, 40.0, 1, 6.0, 14.0, 50.0, 19.5);
        JsonObject row = acc.finalizeRow(1_700_000_180L);
        assertFalse(row.has("entities_max"));
        assertFalse(row.has("chunks_max"));
        assertFalse(row.has("unattended_chunks_max"));
    }

    @Test
    void oneLongTickInAHealthyMinuteIsASavePulse() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        for (int i = 0; i < 60; i++) {
            double mspt = i == 10 ? 1000.0 : 40.0;
            acc.addSample(20.0, mspt, 2, 6.0, 14.0, 50.0, 19.5);
        }
        JsonObject row = acc.finalizeRow(1_700_000_000L);
        assertTrue(row.get("world_save_pulse").getAsBoolean());
        assertFalse(row.get("low_tps_flag").getAsBoolean());
        assertTrue(row.get("mspt_p95").getAsDouble() < 100.0);
    }

    @Test
    void twoBadSamplesAreLag() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        for (int i = 0; i < 60; i++) {
            double tps = (i == 10 || i == 11) ? 15.0 : 20.0;
            acc.addSample(tps, 40.0, 2, 6.0, 14.0, 50.0, 19.5);
        }
        JsonObject row = acc.finalizeRow(1_700_000_000L);
        assertFalse(row.get("world_save_pulse").getAsBoolean());
        assertTrue(row.get("low_tps_flag").getAsBoolean());
    }

    @Test
    void p95_and_jitter_helpers() {
        List<Double> mspt = List.of(10.0, 20.0, 30.0, 40.0, 100.0);
        assertEquals(100.0, PerformanceRollupAccumulator.p95(new ArrayList<>(mspt)), 0.01);
        assertEquals(30.0, PerformanceRollupAccumulator.p50(new ArrayList<>(mspt)), 0.01);
        assertEquals(60.0, PerformanceRollupAccumulator.maxJitter(new ArrayList<>(mspt)), 0.01);
    }
}
