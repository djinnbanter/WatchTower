package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The served Issues list gives the heap-out-of-memory row an -Xmx copy command when RAM advice exists. */
class OpsCacheHeapCopyCommandsTest {

    private static final StatusLimits LIMITS = new StatusLimits(50.0, 30);
    private static final Instant NOW = Instant.parse("2026-12-08T12:00:00Z");

    private static JsonObject doc() {
        return JsonParser.parseString("{\"schema_version\":3,\"issues_live\":["
                + "{\"id\":\"issue.memory.oom-heap\",\"status\":\"open\",\"severity\":\"critical\",\"message\":\"Out of heap\"},"
                + "{\"id\":\"issue.disk.high\",\"status\":\"open\",\"severity\":\"warning\",\"message\":\"Disk\"}],"
                + "\"crashes\":{\"entries\":[],\"unreviewed\":0}}").getAsJsonObject();
    }

    private static JsonObject row(JsonObject body, String key) {
        for (var el : body.getAsJsonArray("issues_list")) {
            if (key.equals(el.getAsJsonObject().get("key").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("no row " + key);
    }

    @Test
    void servedHeapRowCarriesTheXmxCommand() {
        JsonObject advice = JsonParser.parseString(
                "{\"verdict\":\"under_provisioned\",\"suggested_xmx_gb_min\":14,\"suggested_xmx_gb_max\":16}")
                .getAsJsonObject();
        JsonObject body = ModRoutes.opsCacheBody(doc(), LIMITS, NOW, false, List.of(), advice);
        JsonArray cmds = row(body, "issue:issue.memory.oom-heap").getAsJsonArray("copy_commands");
        assertEquals("-Xmx14G", cmds.get(0).getAsJsonObject().get("text").getAsString());
        assertEquals("jvm_flag", cmds.get(0).getAsJsonObject().get("kind").getAsString());
        assertFalse(row(body, "issue:issue.disk.high").has("copy_commands"));
    }

    @Test
    void noAdviceMeansNoCommand() {
        JsonObject body = ModRoutes.opsCacheBody(doc(), LIMITS, NOW, false, List.of(), null);
        assertFalse(row(body, "issue:issue.memory.oom-heap").has("copy_commands"));
    }

    @Test
    void adviceFromRowsNeedsAWeekOfHeapReadings() {
        // No rollups at all: the advice says insufficient data and gives no flag.
        JsonObject advice = ModRoutes.ramAdviceFrom(List.of(), Double.NaN, Double.NaN, null);
        assertTrue(advice == null || !advice.has("suggested_xmx_gb_min"));
    }
}
