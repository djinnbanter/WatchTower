package dev.mcstatus.watchtower.neoforge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** R53 T4f: before the first tick there is no MSPT. It is not 50. */
class TickMetricsUnknownTest {

    @Test
    void tickMetricsUnknownBeforeInit() {
        TickMetrics.reset();
        assertTrue(Double.isNaN(TickMetrics.smoothedMspt()), "no tick measured yet means no value");
    }
}
