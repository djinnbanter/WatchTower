package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.runtime.ModRuntime;
import org.junit.jupiter.api.Test;

/** An ops-cache request that lands before the runtime state exists reads as a stale report instead of throwing. */
class OpsCacheEarlyRequestTest {

    @Test
    void noStateYetIsAStaleReport() {
        ModRuntime.clear();
        assertTrue(ModRoutes.staleReportNow());
    }
}
