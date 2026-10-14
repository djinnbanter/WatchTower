package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelPackRouteArchitectureTest {

    @Test
    void intelPackRouteIsReadOnlyAndEvaluatorsDoNotLoadIt() throws Exception {
        String http = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java"));
        String evaluators = Files.readString(resolve(
                "../watchtower-core/src/main/java/dev/mcstatus/watchtower/core/ops/IssuesLiveEvaluators.java",
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/ops/IssuesLiveEvaluators.java"));
        assertTrue(http.contains("\"/api/intel/packs\""));
        assertTrue(http.contains("\"/api/intel/packs/check\""));
        assertTrue(http.contains("IntelligencePackUpdate.attempt"));
        assertFalse(http.contains("Check for update"));
        assertTrue(evaluators.contains("IntelligencePackWords.apply"));

        String worldPressure = Files.readString(resolve(
                "../watchtower-core/src/main/java/dev/mcstatus/watchtower/core/condition/WorldPressureCondition.java",
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/condition/WorldPressureCondition.java"));
        assertTrue(worldPressure.contains("IntelligencePackCatalog.activeRules"));

        String scheduler = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java"));
        assertFalse(scheduler.contains("IntelligencePackUpdate"));
        assertFalse(scheduler.contains("INTEL_PACK_URL"));

        String bootstrap = Files.readString(resolve(
                "../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java",
                "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java"));
        assertTrue(bootstrap.contains("IntelligencePackScheduler.get().start"));
        assertTrue(bootstrap.contains("IntelligencePackScheduler.get().stop"));

        String setup = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java"));
        assertTrue(setup.contains("INTEL_PACK_URL="));

        String settings = Files.readString(resolve(
                "../web/dashboard-v2/src/components/Settings.tsx",
                "web/dashboard-v2/src/components/Settings.tsx"));
        assertTrue(settings.contains("Intelligence packs"));
        assertTrue(settings.contains("Check for update"));
        assertTrue(settings.contains("Checking…"));
        assertTrue(settings.contains("Shipped with this mod"));
        assertFalse(settings.contains("WORLD_PRESSURE_ENABLED"));

        assertTrue(http.contains("DetectorCheckCatalog.toJson"));
        assertTrue(http.contains("DetectorCheckCatalog.updates"));
    }

    private static Path resolve(String fromModule, String fromRepo) {
        Path module = Path.of(fromModule);
        if (Files.isRegularFile(module)) {
            return module;
        }
        return Path.of(fromRepo);
    }
}
