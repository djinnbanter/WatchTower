package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigLaunchAdvisorTest {

    @TempDir
    Path temp;

    @Test
    void defaultFixtureIsMostlyFine() throws Exception {
        copyFixture("server-properties-default.properties");
        ServerPropertiesReader.Result props = ServerPropertiesReader.read(temp);
        JsonObject audit = ConfigLaunchAdvisor.build(props, null);
        assertEquals("ok", audit.get("status").getAsString());
        assertTrue(audit.get("read_only").getAsBoolean());
        JsonObject summary = audit.getAsJsonObject("summary");
        assertTrue(summary.get("consider").getAsInt() <= 1, "summary=" + summary);
        assertTrue(summary.get("fine").getAsInt() >= 4);
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, verdictFor(audit, "view-distance"));
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, verdictFor(audit, "max-tick-time"));
        assertEquals("6–10", recommendedFor(audit, "view-distance"));
        assertEquals("60000 or -1", recommendedFor(audit, "max-tick-time"));
    }

    @Test
    void fixedClockStampsUpdatedAtAndMatchesOldMethod() throws Exception {
        copyFixture("server-properties-default.properties");
        ServerPropertiesReader.Result props = ServerPropertiesReader.read(temp);
        java.time.Instant fixed = java.time.Instant.parse("2026-07-28T15:00:00Z");
        JsonObject withClock = ConfigLaunchAdvisor.build(props, null, fixed);
        JsonObject old = ConfigLaunchAdvisor.build(props, null);
        assertEquals("2026-07-28T15:00:00Z", withClock.get("updated_at").getAsString());
        withClock.remove("updated_at");
        old.remove("updated_at");
        assertEquals(withClock, old);
    }

    @Test
    void hotFixtureRaisesConsiderVerdicts() throws Exception {
        copyFixture("server-properties-hot.properties");
        ServerPropertiesReader.Result props = ServerPropertiesReader.read(temp);
        JsonObject jvm = new JsonObject();
        jvm.addProperty("flags_profile", "g1_basic");
        jvm.addProperty("advice", "Worth adding missing flags.");
        JsonObject audit = ConfigLaunchAdvisor.build(props, jvm);
        assertEquals(ConfigLaunchAdvisor.VERDICT_CONSIDER_LOWERING, verdictFor(audit, "view-distance"));
        assertEquals(ConfigLaunchAdvisor.VERDICT_CONSIDER_LOWERING, verdictFor(audit, "simulation-distance"));
        assertEquals(ConfigLaunchAdvisor.VERDICT_CONSIDER_RAISING, verdictFor(audit, "max-tick-time"));
        assertEquals(ConfigLaunchAdvisor.VERDICT_CONSIDER_RAISING, verdictFor(audit, "network-compression-threshold"));
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, verdictFor(audit, "sync-chunk-writes"));
        assertTrue(audit.getAsJsonObject("summary").get("consider").getAsInt() >= 4);
        assertEquals("g1_basic", audit.getAsJsonObject("jvm").get("flags_profile").getAsString());
    }

    @Test
    void missingFileUnavailable() {
        JsonObject audit = ConfigLaunchAdvisor.build(ServerPropertiesReader.read(temp), null);
        assertEquals("unavailable", audit.get("status").getAsString());
        assertEquals(0, audit.getAsJsonArray("properties").size());
    }

    private static JsonObject auditOf(java.util.Map<String, String> values) {
        ServerPropertiesReader.Result props = new ServerPropertiesReader.Result(true, null, values, null);
        return ConfigLaunchAdvisor.build(props, null, java.time.Instant.parse("2026-07-28T15:00:00Z"));
    }

    private static JsonObject rowOf(JsonObject audit, String key) {
        JsonArray rows = audit.getAsJsonArray("properties");
        for (int i = 0; i < rows.size(); i++) {
            if (key.equals(rows.get(i).getAsJsonObject().get("key").getAsString())) {
                return rows.get(i).getAsJsonObject();
            }
        }
        fail("missing key " + key);
        return null;
    }

    /** F1: ConfigLaunchAdvisor simulation-distance 9 and 10. */
    @Test
    void simulationNineIsFine() {
        JsonObject row = rowOf(auditOf(java.util.Map.of("simulation-distance", "9")), "simulation-distance");
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, row.get("verdict").getAsString());
        assertTrue(row.get("detail").getAsString().contains("4–8"), row.get("detail").getAsString());
        assertFalse(row.get("detail").getAsString().contains("6–10"), row.get("detail").getAsString());
    }

    @Test
    void simulationTenIsFine() {
        JsonObject row = rowOf(auditOf(java.util.Map.of("simulation-distance", "10")), "simulation-distance");
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, row.get("verdict").getAsString());
        assertTrue(row.get("detail").getAsString().contains("4–8"), row.get("detail").getAsString());
        assertFalse(row.get("detail").getAsString().contains("6–10"), row.get("detail").getAsString());
    }

    @Test
    void viewFiveStillSaysBelowSixToTen() {
        JsonObject row = rowOf(auditOf(java.util.Map.of("view-distance", "5")), "view-distance");
        assertEquals(ConfigLaunchAdvisor.VERDICT_FINE, row.get("verdict").getAsString());
        assertEquals("View distance 5 is a bit below the common 6–10 band but fine for many packs.",
                row.get("detail").getAsString());
    }

    private void copyFixture(String name) throws Exception {
        Path src = Path.of("..", "samples", "fixtures", "config-audit", name);
        if (!Files.isRegularFile(src)) {
            src = Path.of("samples", "fixtures", "config-audit", name);
        }
        Files.copy(src.toAbsolutePath().normalize(), temp.resolve("server.properties"));
    }

    private static String verdictFor(JsonObject audit, String key) {
        return propertyField(audit, key, "verdict");
    }

    private static String recommendedFor(JsonObject audit, String key) {
        return propertyField(audit, key, "recommended");
    }

    private static String propertyField(JsonObject audit, String key, String field) {
        JsonArray rows = audit.getAsJsonArray("properties");
        for (int i = 0; i < rows.size(); i++) {
            JsonObject row = rows.get(i).getAsJsonObject();
            if (key.equals(row.get("key").getAsString())) {
                assertTrue(row.has(field), "missing " + field + " for " + key);
                return row.get(field).getAsString();
            }
        }
        fail("missing key " + key);
        return null;
    }
}
