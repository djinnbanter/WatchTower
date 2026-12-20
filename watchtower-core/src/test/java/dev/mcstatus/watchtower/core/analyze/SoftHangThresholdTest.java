package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SoftHangThresholdTest {

    @Test
    void disabledWatchdogUsesConfSeconds() {
        assertEquals(90, SoftHangThreshold.effectiveSeconds(-1, 90, limits()));
    }

    @Test
    void defaultWatchdogIsFortyFive() {
        assertEquals(45, SoftHangThreshold.effectiveSeconds(60_000, 90, limits()));
    }

    @Test
    void shortWatchdogFloorsAtThirty() {
        assertEquals(30, SoftHangThreshold.effectiveSeconds(20_000, 90, limits()));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
