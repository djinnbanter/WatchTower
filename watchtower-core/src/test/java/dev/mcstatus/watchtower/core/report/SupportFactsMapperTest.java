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

    @Test
    void metaCarriesTheServerFactsForTheScope() {
        SupportFactsMapper.Context ctx = new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "crafty", true, 15, "1.2.0", "1.21.1", null, "21.1.233");
        JsonObject meta = SupportFactsMapper.fromOpsCache(ops(), ctx, null).getAsJsonObject("meta");
        assertEquals("1.21.1", meta.get("minecraft_version").getAsString());
        assertEquals("neoforge", meta.get("loader").getAsString());
        assertEquals("21.1.233", meta.get("loader_version").getAsString());
        assertEquals("1.2.0", meta.get("watchtower_version").getAsString());
        assertEquals("1.2.0", meta.get("mod_version").getAsString(), "the old key stays");
    }

    @Test
    void metaLeavesOutAnUnknownLoaderVersion() {
        JsonObject meta = SupportFactsMapper.fromOpsCache(ops(), context(), null).getAsJsonObject("meta");
        assertEquals(false, meta.has("loader_version"));
    }

    private static JsonObject firstPlayer(String rowJson) {
        JsonObject ops = JsonParser.parseString("""
                {"schema_version":3,"issues_live":[],"crashes":{"entries":[],"unreviewed":0},
                 "player_directory":{"players":[%s]}}
                """.formatted(rowJson)).getAsJsonObject();
        return SupportFactsMapper.fromOpsCache(ops, context(), null)
                .getAsJsonObject("optional").getAsJsonObject("player_directory")
                .getAsJsonArray("players").get(0).getAsJsonObject();
    }

    @Test
    void oddPlayerIdsAndIpsAreStillRedacted() {
        JsonObject p = firstPlayer("""
                {"ip":"localhost","last_ip":"mc.example.net","uuid":"not-a-uuid","last_uuid":"abc","name":"PackTester"}
                """);
        assertEquals("[IP_REDACTED]", p.get("ip").getAsString());
        assertEquals("[IP_REDACTED]", p.get("last_ip").getAsString());
        assertEquals("[UUID_REDACTED]", p.get("uuid").getAsString());
        assertEquals("[UUID_REDACTED]", p.get("last_uuid").getAsString());
        assertEquals("PackTester", p.get("name").getAsString());
    }

    @Test
    void blankIpStaysBlank() {
        JsonObject p = firstPlayer("{\"ip\":\"\",\"name\":\"PackTester\"}");
        assertEquals("", p.get("ip").getAsString());
    }

    private static JsonObject ops() {
        return JsonParser.parseString(OPS).getAsJsonObject();
    }

    private static SupportFactsMapper.Context context() {
        return new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "crafty", true, 15, "1.2.0", "1.21.1", null);
    }
}
