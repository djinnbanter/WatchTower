package dev.mcstatus.watchtower.core.status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DerivedTpsTest {

    @Test
    void capsAtTwenty() {
        assertEquals(20.0, DerivedTps.fromMspt(25.0), 1e-9);
        assertEquals(10.0, DerivedTps.fromMspt(100.0), 1e-9);
        assertEquals(20.0, DerivedTps.fromMspt(0.0), 1e-9);
        assertTrue(Double.isNaN(DerivedTps.fromMspt(Double.NaN)));
    }
}
