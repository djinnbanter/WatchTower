package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver.LimitSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RulebookServiceConfTest {

    /** A swap installs its book as the live text; give the next test the built-in text again. */
    @AfterEach
    void resetLiveText() {
        RulebookText.install(null);
    }

    @Test
    void limitsSeeConfAfterUseConf() {
        RulebookService s = RulebookService.builtin();
        assertEquals(85.0, s.limitResolver().value("limit.band.disk_pct.danger"));
        s.useConf(WatchtowerConf.parse("DISK_WARN_PCT=95\n"));
        assertEquals(95.0, s.limitResolver().value("limit.band.disk_pct.danger"));
        assertEquals(LimitSource.CONF, s.limitResolver().source("limit.band.disk_pct.danger"));
        s.swap(s.current());
        assertEquals(95.0, s.limitResolver().value("limit.band.disk_pct.danger"));
    }
}
