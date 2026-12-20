package dev.mcstatus.watchtower.core.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/** R12 T12 fix: the minute row carries the average heap reading taken after the last cleanup. */
class RollupAfterGcTest {

    private static void sample(PerformanceRollupAccumulator acc, Double afterGc) {
        acc.addSample(20.0, 40.0, 3, 4.5, 8.0, 50.0, 15.0, 55.0, 2.0, 60.0, 120.0, 4.0, 3.0,
                900.0, 400.0, 20.0, afterGc);
    }

    @Test
    void rowCarriesTheAverageOfTheSamplesThatHaveAReading() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        sample(acc, 40.0);
        sample(acc, null);
        sample(acc, 61.0);
        JsonObject row = acc.finalizeRow(1_700_000_040L);
        assertTrue(row.has("heap_after_gc_pct_avg"));
        assertEquals(50.5, row.get("heap_after_gc_pct_avg").getAsDouble(), 1e-9);
    }

    @Test
    void nonFiniteReadingsAreNotAveraged() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        sample(acc, Double.NaN);
        sample(acc, Double.POSITIVE_INFINITY);
        sample(acc, 30.0);
        JsonObject row = acc.finalizeRow(1_700_000_040L);
        assertEquals(30.0, row.get("heap_after_gc_pct_avg").getAsDouble(), 1e-9);
    }

    @Test
    void noReadingMeansNoKeyNotZero() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        sample(acc, null);
        sample(acc, null);
        assertFalse(acc.finalizeRow(1_700_000_040L).has("heap_after_gc_pct_avg"));
        PerformanceRollupAccumulator old = new PerformanceRollupAccumulator();
        old.addSample(20.0, 40.0, 3, 4.5, 8.0, 50.0, 15.0);
        assertFalse(old.finalizeRow(1_700_000_040L).has("heap_after_gc_pct_avg"));
    }

    @Test
    void resetForgetsTheReadings() {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        sample(acc, 77.0);
        acc.reset();
        sample(acc, null);
        assertFalse(acc.finalizeRow(1_700_000_040L).has("heap_after_gc_pct_avg"));
    }
}
