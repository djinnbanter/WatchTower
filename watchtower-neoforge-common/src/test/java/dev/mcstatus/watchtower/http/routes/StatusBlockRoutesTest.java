package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * R46 T4 (review M3): /api/ops-cache and /api/issues/peek hand out the stored status block untouched, and for an old
 * cache work one out for the answer only.
 */
class StatusBlockRoutesTest {

    private static final StatusLimits LIMITS = new StatusLimits(50.0, 30);
    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");

    private static final String STORED = """
            {"status":"warning","grade":"degraded","grade_word":"Needs attention","reasons":[],
             "open_issue_count":7,"unreviewed_crashes":0,"computed_at":"2026-11-14T11:00:00Z"}""";

    private static JsonObject oldCache() {
        return JsonParser.parseString("""
                {"schema_version":3,"issues_live":[{"id":"a","status":"open","severity":"warning"}],
                 "crashes":{"entries":[],"unreviewed":2}}""").getAsJsonObject();
    }

    private static JsonObject stampedCache() {
        JsonObject doc = oldCache();
        doc.add("status", JsonParser.parseString(STORED));
        return doc;
    }

    @Test
    void opsCacheReturnsTheStoredBlockAsItIs() {
        JsonObject doc = stampedCache();

        JsonObject body = ModRoutes.opsCacheBody(doc, LIMITS, NOW);

        assertEquals(JsonParser.parseString(STORED), body.get("status"),
                "a stored block is never recomputed, even when it disagrees with the rows");
    }

    /** LL4 task 13: the ids of caught errors are for the next scan only. */
    @Test
    void opsCacheLeavesTheErrorIdsOut() {
        JsonObject doc = stampedCache();
        doc.add("silent_fails", JsonParser.parseString(
                "{\"entries\":[{\"kind\":\"known.handler-error\",\"errors\":[[\"a\",\"b\",\"c\"]],\"errors_more\":true}]}"));
        String before = doc.toString();

        JsonObject row = ModRoutes.opsCacheBody(doc, LIMITS, NOW).getAsJsonObject("silent_fails").getAsJsonArray("entries")
                .get(0).getAsJsonObject();

        assertEquals("{\"kind\":\"known.handler-error\"}", row.toString());
        assertEquals(before, doc.toString(), "the stored document is not written back");
    }

    @Test
    void opsCacheOfAnOldCacheGetsAComputedBlockAndLeavesTheDocumentAlone() {
        JsonObject doc = oldCache();
        String before = doc.toString();

        JsonObject body = ModRoutes.opsCacheBody(doc, LIMITS, NOW);

        JsonObject block = body.getAsJsonObject("status");
        assertEquals(1, block.get("open_issue_count").getAsInt());
        assertEquals(2, block.get("unreviewed_crashes").getAsInt());
        assertEquals("critical", block.get("grade").getAsString());
        assertEquals("2026-11-14T12:00:00Z", block.get("computed_at").getAsString());
        assertEquals(before, doc.toString(), "the stored document is not written back");
        assertFalse(doc.has("status"));
    }

    @Test
    void issuesPeekReturnsTheStoredBlockAsItIs() {
        JsonObject body = IssueRoutes.issuesPeekBody(stampedCache(), true, LIMITS, NOW);

        assertEquals(JsonParser.parseString(STORED), body.get("status"));
        assertTrue(body.get("stale_report").getAsBoolean());
        assertEquals("ops_cache", body.get("source").getAsString());
    }

    @Test
    void issuesPeekOfAnOldCacheGetsAComputedBlockAndLeavesTheDocumentAlone() {
        JsonObject doc = oldCache();
        String before = doc.toString();

        JsonObject body = IssueRoutes.issuesPeekBody(doc, false, LIMITS, NOW);

        JsonObject block = body.getAsJsonObject("status");
        assertEquals(1, block.get("open_issue_count").getAsInt());
        assertEquals("2026-11-14T12:00:00Z", block.get("computed_at").getAsString());
        assertEquals(before, doc.toString(), "the stored document is not written back");
        assertFalse(body.get("stale_report").getAsBoolean());
    }
}
