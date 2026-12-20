package dev.mcstatus.watchtower.core.collect.host;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one boot cut the postmortem probe and the report share. */
class KernelOomBootCutHelperTest {

    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");
    private static final Instant BOOT = Instant.parse("2026-11-16T10:00:00Z");

    @Test
    void beforeBootIsHistory() {
        assertTrue(KernelOomProbe.isBeforeBoot("2026-11-16T09:59:59+00:00 mc kernel: x", BOOT, ZoneOffset.UTC, NOW));
    }

    @Test
    void atBootSecondAndAfterAreThisBoot() {
        assertFalse(KernelOomProbe.isBeforeBoot("2026-11-16T10:00:00+00:00 mc kernel: x", BOOT, ZoneOffset.UTC, NOW));
        assertFalse(KernelOomProbe.isBeforeBoot("2026-11-16T10:00:01+00:00 mc kernel: x", BOOT, ZoneOffset.UTC, NOW));
    }

    @Test
    void rsyslogLongOffsetKeepsItsOffset() {
        assertTrue(KernelOomProbe.isBeforeBoot("2026-11-16T12:30:00.123456+05:00 mc kernel: x", BOOT, ZoneOffset.UTC, NOW));
        assertFalse(KernelOomProbe.isBeforeBoot("2026-11-16T05:30:00.123456-08:00 mc kernel: x", BOOT, ZoneOffset.UTC, NOW));
    }

    @Test
    void syslogLineUsesTheGuessedYear() {
        assertTrue(KernelOomProbe.isBeforeBoot("Nov 16 09:00:00 mc kernel: Out of memory", BOOT, ZoneOffset.UTC, NOW));
        assertFalse(KernelOomProbe.isBeforeBoot("Nov 16 11:00:00 mc kernel: Out of memory", BOOT, ZoneOffset.UTC, NOW));
    }

    @Test
    void missingBootOrTimeIsNotHistory() {
        assertFalse(KernelOomProbe.isBeforeBoot("2026-11-16T09:00:00+00:00 mc kernel: x", null, ZoneOffset.UTC, NOW));
        assertFalse(KernelOomProbe.isBeforeBoot("no time", BOOT, ZoneOffset.UTC, NOW));
        assertFalse(KernelOomProbe.isBeforeBoot(null, BOOT, ZoneOffset.UTC, NOW));
    }
}
