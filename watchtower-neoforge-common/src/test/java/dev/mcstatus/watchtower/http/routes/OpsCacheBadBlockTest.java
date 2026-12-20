package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** R64 final review Minor 4: a malformed peek block is skipped, the rest of /api/ops-cache is still served. */
class OpsCacheBadBlockTest {

    private static final StatusLimits LIMITS = new StatusLimits(50.0, 30);
    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");

    private static JsonObject cacheWith(String blockName, String blockJson) {
        return JsonParser.parseString("{\"schema_version\":3,\"keep_me\":{\"x\":1},"
                + "\"issues_live\":[{\"id\":\"a\",\"status\":\"open\",\"severity\":\"warning\"}],"
                + "\"crashes\":{\"entries\":[],\"unreviewed\":0}," + "\"" + blockName + "\":" + blockJson + "}")
                .getAsJsonObject();
    }

    private static void assertServed(String blockName, String blockJson) {
        JsonObject doc = cacheWith(blockName, blockJson);
        JsonObject body = ModRoutes.opsCacheBody(doc, LIMITS, NOW, false, List.of());
        assertEquals(1, body.getAsJsonObject("keep_me").get("x").getAsInt(), blockName + " " + blockJson);
        assertTrue(body.has("status"), blockName + " " + blockJson);
        assertTrue(body.get("issues_list").isJsonArray(), blockName + " " + blockJson);
        JsonObject peek = IssueRoutes.issuesPeekBody(doc, false, LIMITS, NOW);
        assertEquals("ops_cache", peek.get("source").getAsString());
        assertTrue(peek.has("status"));
    }

    @Test
    void badLagIssuesBlock() {
        for (String bad : new String[] {"\"oops\"", "[1,2]", "7", "{\"entries\":\"x\"}", "{\"entries\":{}}"}) {
            assertServed("lag_issues", bad);
        }
    }

    @Test
    void badModIssuesBlock() {
        for (String bad : new String[] {"\"oops\"", "[1,2]", "7", "{\"entries\":\"x\"}", "{\"entries\":{}}"}) {
            assertServed("mod_issues", bad);
        }
    }

    @Test
    void badLogStaleBlock() {
        for (String bad : new String[] {"\"oops\"", "[1,2]", "7", "{\"active\":\"yes\"}", "{\"active\":[]}",
                "{\"active\":true,\"gap_minutes\":\"long\"}"}) {
            assertServed("log_stale", bad);
        }
    }

    @Test
    void goodBlocksStillCome() {
        JsonObject doc = cacheWith("lag_issues", "{\"entries\":[{\"id\":\"TICK_LAG\",\"severity\":\"warning\"}]}");
        JsonObject peek = IssueRoutes.issuesPeekBody(doc, false, LIMITS, NOW);
        assertEquals(1, peek.getAsJsonArray("lag_issues").size());
    }
}
