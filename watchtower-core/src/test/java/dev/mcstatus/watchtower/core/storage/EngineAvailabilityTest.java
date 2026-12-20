package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T5e-3 (D28): the report-engine check that replaces the mod layer's EngineProbe. */
class EngineAvailabilityTest {

    @Test
    void theEngineLoadsInTheTestRuntime() {
        EngineAvailability.verify();
        assertTrue(EngineAvailability.isAvailable());
        assertEquals("OK", EngineAvailability.getFailureReason());
        assertNull(EngineAvailability.failure());
        assertEquals(ReportEngine.ENGINE_VERSION, EngineAvailability.engineVersion());
    }

    @Test
    void askingWithoutVerifyingVerifiesFirst() {
        assertTrue(EngineAvailability.isAvailable());
    }

    @Test
    void aMissingClassNamesTheJarAndSaysToReinstallIt() {
        assertEquals("Report engine missing from mod jar (boom). Reinstall the WatchTower mod jar.",
                EngineAvailability.linkageMessage(new NoClassDefFoundError("boom")));
        assertEquals("Report engine missing from mod jar. Reinstall the WatchTower mod jar.",
                EngineAvailability.linkageMessage(new NoClassDefFoundError()));
        assertEquals("Report engine missing from mod jar. Reinstall the WatchTower mod jar.",
                EngineAvailability.linkageMessage(new NoClassDefFoundError(" ")));
    }
}
