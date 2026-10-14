package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerSelfCostTest {

    private WatchtowerSelfCost cost;

    @BeforeEach
    void setUp() {
        cost = WatchtowerSelfCost.get();
        cost.reset();
    }

    @Test
    void emptyMeterReportsZeroAndIsNotOverBudget() {
        assertEquals(0.0, cost.avgMs());
        assertEquals(0.0, cost.maxMs());
        assertFalse(cost.isOverBudget(), "an unsampled meter must never claim to be over budget");
    }

    @Test
    void recordsMillisecondsFromNanos() {
        cost.record(2_000_000L);
        assertEquals(2.0, cost.lastMs(), 0.0001);
        assertEquals(2.0, cost.maxMs(), 0.0001);
        assertEquals(2.0, cost.avgMs(), 0.0001);
    }

    @Test
    void averagesOverTheWindowAndTracksMax() {
        for (int i = 0; i < 10; i++) {
            cost.record(1_000_000L);
        }
        cost.record(21_000_000L);
        assertEquals(21.0, cost.maxMs(), 0.0001);
        assertEquals(21.0, cost.lastMs(), 0.0001);
        assertEquals((10 * 1.0 + 21.0) / 11.0, cost.avgMs(), 0.0001);
    }

    @Test
    void overBudgetOnlyOnceTheWindowIsFull() {
        cost.setBudgetMsPerTick(1.0);
        cost.record(50_000_000L);
        assertFalse(cost.isOverBudget(), "one spike must not trip the budget");
        for (int i = 0; i < WatchtowerSelfCost.WINDOW; i++) {
            cost.record(5_000_000L);
        }
        assertTrue(cost.isOverBudget(), "a sustained 5ms per tick average must be over a 1ms budget");
    }

    @Test
    void windowForgetsOldSamples() {
        cost.setBudgetMsPerTick(1.0);
        for (int i = 0; i < WatchtowerSelfCost.WINDOW; i++) {
            cost.record(9_000_000L);
        }
        assertTrue(cost.isOverBudget());
        for (int i = 0; i < WatchtowerSelfCost.WINDOW; i++) {
            cost.record(100_000L);
        }
        assertFalse(cost.isOverBudget(), "the rolling window must forget the old expensive samples");
    }

    @Test
    void p95IgnoresTheSingleWorstOutlier() {
        for (int i = 0; i < 100; i++) {
            cost.record(1_000_000L);
        }
        cost.record(500_000_000L);
        assertTrue(cost.p95Ms() < 10.0, "p95 must not be dragged up by one outlier, got " + cost.p95Ms());
        assertEquals(500.0, cost.maxMs(), 0.0001);
    }

    @Test
    void jsonCarriesEveryFieldTheDashboardNeeds() {
        cost.setBudgetMsPerTick(1.0);
        cost.record(3_000_000L);
        JsonObject json = cost.toJson();
        for (String key : new String[]{"last_ms", "avg_ms", "p95_ms", "max_ms", "budget_ms", "over_budget", "samples"}) {
            assertTrue(json.has(key), "missing key: " + key);
        }
        assertEquals(3.0, json.get("last_ms").getAsDouble(), 0.0001);
        assertEquals(1.0, json.get("budget_ms").getAsDouble(), 0.0001);
        assertEquals(1, json.get("samples").getAsInt());
        assertFalse(json.get("over_budget").getAsBoolean());
    }
}
