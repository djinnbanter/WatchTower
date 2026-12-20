package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelPackRouteArchitectureTest {

    @Test
    void oldPackRoutesAndSchedulerAreGoneAndEvaluatorsDoNotLoadThePack() throws Exception {
        String http = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java"));
        String settingsRoutes = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java"));
        String sink = Files.readString(resolve(
                "../watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook/RuleFindingsSink.java",
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rulebook/RuleFindingsSink.java"));
        // R15 (Q2 yes): the two old pack routes are gone; the rulebook is the one update path.
        assertFalse(Files.exists(resolve(
                "src/main/java/dev/mcstatus/watchtower/http/routes/IntelRoutes.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/http/routes/IntelRoutes.java")));
        assertFalse(http.contains("IntelRoutes"));
        assertFalse(http.contains("/api/intel/packs"));
        assertFalse(http.contains("Check for update"));
        // R11 (Q6): the pack no longer rewords the rows a built-in rule raises.
        assertFalse(sink.contains("IntelligencePackWords"));

        // R11 (T13): the old world-pressure raiser is gone, so no Java class applies the pack to a world row.
        assertFalse(Files.exists(resolve(
                "../watchtower-core/src/main/java/dev/mcstatus/watchtower/core/condition/WorldPressureCondition.java",
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/condition/WorldPressureCondition.java")));

        String scheduler = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java"));
        assertFalse(scheduler.contains("IntelligencePackUpdate"));
        assertFalse(scheduler.contains("INTEL_PACK_URL"));

        String bootstrap = Files.readString(resolve(
                "../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java",
                "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java"));
        assertTrue(bootstrap.contains("RulebookScheduler.get().start"));
        assertTrue(bootstrap.contains("RulebookScheduler.get().stop"));
        // R15 (Q2 yes): the old pack scheduler is gone, so the bootstrap no longer names it.
        assertFalse(bootstrap.contains("IntelligencePackScheduler"));
        assertFalse(Files.exists(resolve(
                "src/main/java/dev/mcstatus/watchtower/IntelligencePackScheduler.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/IntelligencePackScheduler.java")));

        String setup = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java"));
        assertTrue(setup.contains("INTEL_PACK_URL="));

        // The shipping dashboard is v3: the rulebook words live in rulebookView.ts and RulebookBlock.tsx.
        String settings = Files.readString(resolve(
                "../web/dashboard-v3/src/pages/settings/rulebookView.ts",
                "web/dashboard-v3/src/pages/settings/rulebookView.ts"))
                + "\n" + Files.readString(resolve(
                "../web/dashboard-v3/src/pages/settings/RulebookBlock.tsx",
                "web/dashboard-v3/src/pages/settings/RulebookBlock.tsx"));
        // R5: the Rulebook plate replaces the Intelligence packs plate (spec 3.7).
        assertFalse(settings.contains("Intelligence packs"));
        assertTrue(settings.contains("Check for new rulebooks"));
        // beta.4: the rulebook check rides on About's one "Check for updates" button; the fold keeps the rest.
        String about = Files.readString(resolve(
                "../web/dashboard-v3/src/pages/settings/AboutPanel.tsx",
                "web/dashboard-v3/src/pages/settings/AboutPanel.tsx"));
        assertTrue(about.contains("postJson<unknown>('/api/rulebook/update', actionBody('check'))"));
        // v3 shows no "Checking..." word; while a press is running the buttons are disabled through busy.
        assertTrue(settings.contains("const busy = act.isPending || flip.isPending;"));
        assertTrue(settings.contains("disabled={!can[action] || busy}"));
        assertTrue(settings.contains("Rolling back also pins updates to that version."));
        assertTrue(settings.contains("Roll back to previous"));
        assertFalse(settings.contains("WORLD_PRESSURE_ENABLED"));

        assertTrue(settingsRoutes.contains("DetectorCheckCatalog.toJson"));
        assertTrue(settingsRoutes.contains("DetectorCheckCatalog.updates"));
    }

    private static Path resolve(String fromModule, String fromRepo) {
        Path module = Path.of(fromModule);
        if (Files.isRegularFile(module)) {
            return module;
        }
        return Path.of(fromRepo);
    }
}
