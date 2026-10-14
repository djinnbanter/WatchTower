package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SupportFactsMapperTest {

    private static final String OPS = """
            {
              "schema_version": 3,
              "disk_jump": { "active": true, "disk_use_pct": 57.0, "disk_free_gb": 364.43 },
              "issues_live": [],
              "crashes": { "entries": [], "unreviewed": 0 }
            }
            """;

    @Test
    void diskComesFromOpsCacheWhenHostMetricsAreMissing() {
        JsonObject facts = SupportFactsMapper.fromOpsCache(ops(), context(), null);
        JsonObject system = facts.getAsJsonObject("system");
        assertEquals(57.0, system.get("disk_use_pct").getAsDouble());
        assertEquals(364.43, system.get("disk_free_gb").getAsDouble());
        assertEquals("ops_cache", system.get("source").getAsString());
    }

    @Test
    void hostMetricsWinOverOpsCacheDisk() {
        JsonObject host = new JsonObject();
        host.addProperty("disk_use_pct", 91);
        JsonObject facts = SupportFactsMapper.fromOpsCache(ops(), context(), host);
        JsonObject system = facts.getAsJsonObject("system");
        assertEquals(91, system.get("disk_use_pct").getAsInt());
        assertEquals(364.43, system.get("disk_free_gb").getAsDouble());
        assertEquals("host_metrics", system.get("source").getAsString());
    }

    private static JsonObject ops() {
        return JsonParser.parseString(OPS).getAsJsonObject();
    }

    private static SupportFactsMapper.Context context() {
        return new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "crafty", true, 15, "1.2.0", "1.21.1", null);
    }
}
