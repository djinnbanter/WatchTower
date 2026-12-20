package dev.mcstatus.watchtower.core.update;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.net.OutboundTestSeam;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The update check goes through the shared door: off means no request and a plain answer, not an error page. */
class OutboundUpdateCallersTest {

    @BeforeEach
    @AfterEach
    void reset() {
        Internet.reset();
        ReleaseVersionChecker.resetCacheForTests();
    }

    @Test
    void offSwitchAnswersTurnedOffWithoutRequestOrCaching() {
        Internet.useConf(() -> WatchtowerConf.parse("UPDATE_CHECK=false"));
        JsonObject out = ReleaseVersionChecker.check("1.2.0", true);
        assertFalse(out.get("update_available").getAsBoolean());
        assertEquals(OutboundRefused.OFF_COPY, out.get("error").getAsString());
        // Not remembered as a failed lookup: a second poll asks the door again.
        JsonObject again = ReleaseVersionChecker.check("1.2.0", true);
        assertEquals(OutboundRefused.OFF_COPY, again.get("error").getAsString());
    }

    @Test
    void fetchOnADoorThatIsOffRefusesAndBuildsNoClient() {
        Outbound off = OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse("UPDATE_CHECK=false"),
                OutboundTestSeam.onLoopback(OutboundCalls.UPDATE_CHECK, java.time.Duration.ofSeconds(5)));
        var e = assertThrows(OutboundRefused.class, () -> ReleaseVersionChecker.fetchLatestRelease(off));
        assertEquals(OutboundRefused.Reason.OFF, e.reason());
        assertFalse(OutboundTestSeam.clientBuilt(off));
    }

    @Test
    void aRefusalOtherThanOffBacksOffInsteadOfRetryingEveryPoll() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ReleaseVersionChecker.setFetcherForTests(() -> {
            calls.incrementAndGet();
            throw new OutboundRefused("update-check", OutboundRefused.Reason.HOST, "elsewhere.invalid", "host not allowed");
        });
        ReleaseVersionChecker.check("1.2.0", true);
        ReleaseVersionChecker.check("1.2.0", true);
        assertEquals(1, calls.get());
    }

    @Test
    void anOffRefusalIsAskedAgainOnEveryPoll() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ReleaseVersionChecker.setFetcherForTests(() -> {
            calls.incrementAndGet();
            throw new OutboundRefused("update-check", OutboundRefused.Reason.OFF, null, "off");
        });
        ReleaseVersionChecker.check("1.2.0", true);
        ReleaseVersionChecker.check("1.2.0", true);
        assertEquals(2, calls.get());
    }
}
