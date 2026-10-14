package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DetectorCheckCatalogTest {

    @Test
    void listsTheSixRealSwitchesInOrder() {
        assertEquals(6, DetectorCheckCatalog.CHECKS.size());
        assertEquals("WORLD_PRESSURE_ENABLED", DetectorCheckCatalog.CHECKS.get(0).key());
        assertEquals("Overloaded world", DetectorCheckCatalog.CHECKS.get(0).name());
        assertEquals("CLIENT_ON_SERVER_ISSUES_ENABLED", DetectorCheckCatalog.CHECKS.get(1).key());
        assertEquals("JOIN_CLINIC_ENABLED", DetectorCheckCatalog.CHECKS.get(2).key());
        assertEquals("SILENT_FAIL_DETECT_ENABLED", DetectorCheckCatalog.CHECKS.get(3).key());
        assertEquals("EXTERNAL_KILL_DETECT_ENABLED", DetectorCheckCatalog.CHECKS.get(4).key());
        assertEquals("WORLD_RISK_ENABLED", DetectorCheckCatalog.CHECKS.get(5).key());
        assertEquals("Disabled mod still tied to the world", DetectorCheckCatalog.CHECKS.get(5).name());
        assertFalse(DetectorCheckCatalog.known("LOG_STALE_ENABLED"));
        assertFalse(DetectorCheckCatalog.known("DISK_IO_PROBE_ENABLED"));
    }

    @Test
    void jsonDefaultsMissingKeysOnAndIgnoresUnknownWrites() {
        Map<String, String> map = Map.of("WORLD_PRESSURE_ENABLED", "false");
        var checks = DetectorCheckCatalog.toJson(map);
        assertEquals(false, checks.get(0).getAsJsonObject().get("enabled").getAsBoolean());
        assertEquals(true, checks.get(1).getAsJsonObject().get("enabled").getAsBoolean());

        JsonObject patch = new JsonObject();
        patch.addProperty("JOIN_CLINIC_ENABLED", false);
        patch.addProperty("LOG_STALE_ENABLED", false);
        patch.addProperty("NOT_A_KEY", true);
        Map<String, String> updates = DetectorCheckCatalog.updates(patch);
        assertEquals(Map.of("JOIN_CLINIC_ENABLED", "false"), updates);
    }
}
