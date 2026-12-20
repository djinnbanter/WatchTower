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

    @Test
    void unreadConfKeyIsNotAGroup() throws Exception {
        // These switches turn off something other than a rule group, so no rule may name them.
        for (String key : java.util.List.of("LOG_STALE_ENABLED", "BACKUP_VERIFY_ENABLED", "MOD_ISSUES_ENABLED",
                "DISK_IO_PROBE_ENABLED")) {
            assertFalse(DetectorCheckCatalog.known(key), key);
        }
        // Every group the shipped rules name is one of the six switches, and each switch has rules.
        java.util.Set<String> used = new java.util.TreeSet<>();
        for (var r : dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().rules()) {
            if (!r.group().isEmpty()) {
                assertTrue(DetectorCheckCatalog.known(r.group()), r.id() + " names " + r.group());
                assertEquals("issues", r.showsOn(), r.id());
                used.add(r.group());
            }
        }
        assertEquals(DetectorCheckCatalog.CHECKS.stream().map(DetectorCheckCatalog.Check::key)
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new)), used);
        // The check tool refuses a rule whose group is not a switch.
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("group-check");
        java.nio.file.Path f = dir.resolve("rules/issue/example/bad.yaml");
        java.nio.file.Files.createDirectories(f.getParent());
        java.nio.file.Files.writeString(f, "id: issue.example.bad\ngroup: LOG_STALE_ENABLED\nshows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\npriority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\nresult: { severity: warning }\n"
                + "text: { title: T, summary: S }\n");
        var loaded = dev.mcstatus.watchtower.core.rulebook.RulebookLoader.loadFolder(dir,
                dev.mcstatus.watchtower.core.rulebook.Source.OFFICIAL);
        var problems = dev.mcstatus.watchtower.core.tools.RulebookCheck.groupProblems(loaded.book().rules());
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("LOG_STALE_ENABLED"));
    }

    // ---- R15b task 7b (D1, D55): the world-risk name is the title of rule issue.world.risk-disabled ----

    private static final String RISK_RULE = "issue.world.risk-disabled";
    private static final String RISK_TITLE = "Disabled mod still tied to the world";

    @org.junit.jupiter.api.AfterEach
    void resetText() {
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(null);
    }

    @Test
    void worldRiskNameIsTheRuleTitle() {
        var rule = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().rules().stream()
                .filter(r -> RISK_RULE.equals(r.id())).findFirst().orElseThrow();
        assertEquals(RISK_TITLE, rule.title());
        assertEquals(RISK_TITLE, DetectorCheckCatalog.CHECKS.get(5).name());
        assertEquals(RISK_TITLE, DetectorCheckCatalog.toJson(Map.of()).get(5).getAsJsonObject().get("name").getAsString());
    }

    @Test
    void worldRiskNameFollowsADifferentRuleTitle() throws Exception {
        java.nio.file.Path repo = dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder.fixturesRoot()
                .getParent().getParent();
        String yaml = java.nio.file.Files.readString(repo.resolve("rulebook/rules/issue/world/risk-disabled.yaml"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(yaml.contains("title: " + RISK_TITLE));
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("risk-title");
        java.nio.file.Path f = dir.resolve("rules/issue/world/risk-disabled.yaml");
        java.nio.file.Files.createDirectories(f.getParent());
        java.nio.file.Files.writeString(f, yaml.replace("title: " + RISK_TITLE, "title: A changed world risk title"));
        var loaded = dev.mcstatus.watchtower.core.rulebook.RulebookLoader.loadFolder(dir,
                dev.mcstatus.watchtower.core.rulebook.Source.OFFICIAL);
        var builtin = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                "t", "1", loaded.book().rules(), Map.of(), Map.of(), builtin.text(), java.util.Set.of()));
        assertEquals("A changed world risk title", DetectorCheckCatalog.CHECKS.get(5).name());
        assertEquals("A changed world risk title",
                DetectorCheckCatalog.toJson(Map.of()).get(5).getAsJsonObject().get("name").getAsString());
        assertEquals("Overloaded world", DetectorCheckCatalog.CHECKS.get(0).name());
        // A book without the rule falls back to the built-in title.
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                "t", "1", java.util.List.of(), Map.of(), Map.of(), builtin.text(), java.util.Set.of()));
        assertEquals(RISK_TITLE, DetectorCheckCatalog.CHECKS.get(5).name());
    }

    @Test
    void sourceHasNoCopyOfTheWorldRiskTitle() throws Exception {
        java.nio.file.Path repo = dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder.fixturesRoot()
                .getParent().getParent();
        String src = java.nio.file.Files.readString(repo.resolve(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/ops/DetectorCheckCatalog.java"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(src.contains("\"" + RISK_TITLE + "\""), "the title is still a literal");
        assertTrue(src.contains("\"" + RISK_RULE + "\""), "the name reads its rule id");
    }

    @Test
    void settingsPayloadKeepsItsShape() {
        var row = DetectorCheckCatalog.toJson(Map.of()).get(0).getAsJsonObject();
        assertEquals(java.util.Set.of("key", "name", "enabled"), row.keySet());
        assertTrue(row.get("enabled").getAsJsonPrimitive().isBoolean());
        assertEquals(6, DetectorCheckCatalog.toJson(Map.of()).size());
    }

    @Test
    void everyReaderAgreesOnOddValues() {
        for (String v : new String[] {"maybe", "on", "enabled", "false", "off", "no", "0", "yes", "TRUE", "1", ""}) {
            dev.mcstatus.watchtower.core.config.WatchtowerConf c =
                    dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("WORLD_PRESSURE_ENABLED=" + v + "\n");
            boolean settings = false;
            for (var e : DetectorCheckCatalog.toJson(c.present())) {
                if ("WORLD_PRESSURE_ENABLED".equals(e.getAsJsonObject().get("key").getAsString())) {
                    settings = e.getAsJsonObject().get("enabled").getAsBoolean();
                }
            }
            assertEquals(settings, !dev.mcstatus.watchtower.core.rulebook.RulebookService.confSwitchOff(c,
                    "WORLD_PRESSURE_ENABLED"), "Settings and the rules reader agree on '" + v + "'");
        }
    }
}
