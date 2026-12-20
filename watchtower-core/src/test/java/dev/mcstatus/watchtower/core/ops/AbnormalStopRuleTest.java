package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * R11 T17 (Q10): the abnormal-stop rule is critical, like the report raiser in Java. The report raiser keeps
 * putting the words on its row; the live pass only reads an {@code abnormal_stop} block when the cache has one, and
 * the live scan never writes it, so the rule cannot raise a second row next to the report row.
 */
class AbnormalStopRuleTest {

    private static final String BLOCK = "{\"abnormal_stop\":{\"active\":true,"
            + "\"message\":\"Logging stopped ~12 minutes ago with no clean shutdown.\"}}";

    @Test
    void aCacheThatCarriesTheStopRaisesOneCriticalRow() {
        IssuesLiveRecord row = one(raise(cache(BLOCK)), "issue.server.abnormal-stop");
        assertEquals("critical", row.severity());
        assertEquals("Logging stopped ~12 minutes ago with no clean shutdown.", row.message());
    }

    @Test
    void aBlankMessageUsesTheStandardSentence() {
        IssuesLiveRecord row = one(raise(cache("{\"abnormal_stop\":{\"active\":true}}")), "issue.server.abnormal-stop");
        assertEquals("Logs stopped without a clean shutdown message.", row.message());
    }

    /** The live scan never writes the block, so an ordinary cache gives no row: no duplicate of the report row. */
    @Test
    void anOrdinaryLiveCacheRaisesNoAbnormalStopRow() {
        assertFalse(has(raise(cache("{\"soft_hang\":{\"active\":true,\"started_at\":\"2026-11-09T11:58:00Z\","
                + "\"stall_seconds\":42,\"phase\":\"saving\"}}")), "issue.server.abnormal-stop"));
        assertEquals(List.of(), raise(cache("{\"abnormal_stop\":{\"active\":false}}")));
    }
}
