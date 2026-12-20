package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternetTest {

    @AfterEach
    void reset() {
        Internet.reset();
    }

    @Test
    void unboundRefusesEverything() {
        Internet.reset();
        for (OutboundStatus s : Internet.outbound().status()) {
            assertFalse(s.on(), s.name() + " must be off while no server is bound");
        }
        // No request is built for any call: each one is refused as OFF before a client exists.
        for (OutboundCall c : OutboundCalls.ALL) {
            var e = assertThrows(OutboundRefused.class,
                    () -> Internet.outbound().get(c.name(), java.net.URI.create("https://example.invalid/x"), java.util.Map.of()));
            assertEquals(OutboundRefused.Reason.OFF, e.reason(), c.name());
        }
    }

    @Test
    void afterUseConfTheLiveConfDecides() {
        Internet.useConf(() -> WatchtowerConf.parse("UPDATE_CHECK=false"));
        var off = Internet.outbound().status().stream().filter(s -> s.name().equals("update-check")).findFirst().orElseThrow();
        assertFalse(off.on());
        Internet.useConf(() -> WatchtowerConf.parse("UPDATE_CHECK=true"));
        var on = Internet.outbound().status().stream().filter(s -> s.name().equals("update-check")).findFirst().orElseThrow();
        assertTrue(on.on());
    }
}
