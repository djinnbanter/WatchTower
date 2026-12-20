package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.List;
import org.junit.jupiter.api.Test;

class IssueLinksTest {

    private static final List<Rule> RULES = RulebookService.builtinBook().rules().stream()
            .filter(r -> "issues".equals(r.showsOn())).toList();

    private static JsonObject row(String id, String severity) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("severity", severity);
        return o;
    }

    private static String page(String id, String severity) {
        IssueLinks.Link l = IssueLinks.forRow(row(id, severity), RULES);
        return l == null ? null : l.page();
    }

    @Test
    void everyDeskButtonKept() {
        String[][] table = {
                {"issue.backup.stale", "warning", "backups"},
                {"issue.disk.high", "warning", "backups"},
                {"issue.mod.jar-drift", "warning", "mods.changes"},
                {"issue.mod.jar-drift.create-jar", "warning", "mods.changes"},
                {"issue.world.item-storm", "warning", "insights.world"},
                {"issue.world.item-storm-critical.overworld", "critical", "insights.world"},
                {"issue.world.risk-disabled", "warning", "none"},
                {"issue.config.corrupt", "warning", "insights.configs"},
                {"issue.server.soft-hang", "critical", "none"},
                {"issue.script.kubejs.server-scripts", "warning", "logs"},
                {"issue.join.missing-mod.abc", "warning", "session"},
                {"issue.lag.tick", "critical", "live"},
                {"issue.lag.mspt-high", "warning", "live"},
                {"issue.mod.log.sodium", "warning", "mods"},
                {"issue.mod.load-failed", "critical", "mods"},
                {"issue.security.backdoor-mod", "critical", "mods"},
                {"issue.mod.set-changed", "warning", "mods"},
                {"issue.mod.wrong-loader.fabric-thing.jar", "warning", "mods"},
                {"issue.mod.wrong-loader-forge.forge-thing.jar", "warning", "mods"},
                {"crash.create.contraption-null-axis", "warning", "mods"},
                {"MOD_JAR_DRIFT:x", "warning", "mods.changes"},
                {"TICK_LAG", "critical", "live"},
                {"MSPT_HIGH", "warning", "live"},
                {"SOFT_HANG", "critical", "none"},
                {"DISK_HIGH", "warning", "backups"},
                {"BACKUP_STALE", "warning", "backups"},
                {"SILENT_FAIL:kubejs:x", "warning", "logs"},
                {"WORLD_PRESSURE:item_storm:minecraft:overworld", "warning", "insights.world"},
                {"JOIN_SYNC:x", "warning", "session"},
                {"MOD_LOAD_FAILED", "critical", "mods"},
                {"CONFIG_CORRUPT", "warning", "insights.configs"},
        };
        for (String[] t : table) {
            assertEquals(t[2], page(t[0], t[1]), t[0]);
        }
    }

    @Test
    void clientOnServerCarriesItsMod() {
        IssueLinks.Link a = IssueLinks.forRow(row("issue.mod.client-on-server.sodium", "info"), RULES);
        assertEquals("mods.client", a.page());
        assertEquals("sodium", a.modId());
        JsonObject withMod = row("issue.mod.client-on-server.sodium", "info");
        withMod.addProperty("mod_id", "Sodium");
        assertEquals("Sodium", IssueLinks.forRow(withMod, RULES).modId());
        JsonObject legacy = row("CLIENT_ON_SERVER:iris", "info");
        IssueLinks.Link l = IssueLinks.forRow(legacy, RULES);
        assertEquals("mods.client", l.page());
        assertEquals("iris", l.modId());
        JsonObject byKey = row("issue.mod.client-on-server", "info");
        byKey.addProperty("legacy_key", "CLIENT_ON_SERVER:oculus");
        assertEquals("oculus", IssueLinks.forRow(byKey, RULES).modId());
    }

    @Test
    void modsLinkCarriesTheRowMod() {
        JsonObject r = row("issue.mod.log.sodium", "warning");
        r.addProperty("mod_id", "sodium");
        assertEquals("sodium", IssueLinks.forRow(r, RULES).modId());
        assertEquals("", IssueLinks.forRow(row("issue.mod.load-failed", "critical"), RULES).modId());
    }

    @Test
    void ruleIdFieldWinsOverTheRowId() {
        JsonObject r = row("issue.something.unrelated", "warning");
        r.addProperty("rule_id", "issue.disk.jump");
        assertEquals("backups", IssueLinks.forRow(r, RULES).page());
    }

    @Test
    void noLinkFallsBackOnSeverity() {
        assertEquals("live", page("issue.mod.index-stale", "critical"));
        assertNull(page("issue.mod.index-stale", "warning"));
        assertEquals("live", page("issue.crash.report-waiting", "critical"));
        assertNull(page("issue.host.manual-reboot", "warning"));
        assertNull(page("GC_PRESSURE", "warning"));
        assertNotNull(page("GC_PRESSURE", "critical"));
    }

    @Test
    void everyIssueRuleWithAButtonTodayHasALink() {
        for (Rule r : RULES) {
            String id = r.id();
            Object link = r.resultSpec().get("link");
            boolean button = id.startsWith("issue.disk.") || id.startsWith("issue.backup.")
                    || id.startsWith("issue.mod.jar-drift") || id.startsWith("issue.script.")
                    || id.startsWith("issue.world.") || id.startsWith("issue.join.")
                    || id.startsWith("issue.mod.client-on-server") || id.startsWith("issue.mod.log") || id.equals("issue.mod.data-files")
                    || id.startsWith("issue.known.")
                    || id.equals("issue.mod.load-failed") || id.equals("issue.mod.update-conflict")
                    || id.equals("issue.mod.corrupt-jar") || id.equals("issue.security.backdoor-mod")
                    || id.equals("issue.mod.set-changed") || id.equals("issue.config.corrupt")
                    || id.equals("issue.mod.wrong-loader") || id.equals("issue.mod.wrong-loader-forge")
                    || id.startsWith("issue.lag.") || id.equals("issue.server.soft-hang");
            assertEquals(button, link != null, id + " link " + link);
        }
        assertTrue(RULES.size() > 50);
    }

    @Test
    void errorAndDangerCountAsCriticalForTheLiveFallback() {
        assertEquals("live", page("issue.mod.index-stale", "error"));
        assertEquals("live", page("issue.mod.index-stale", "danger"));
        assertEquals("live", page("issue.mod.index-stale", "Critical"));
        assertNull(page("issue.mod.index-stale", "info"));
    }

    /** A rule id matches at a dot boundary only. issue.disk.high2 is not under issue.disk.high. */
    @Test
    void ruleIdMatchesOnlyAtADotBoundary() {
        assertEquals("backups", page("issue.disk.high.c-drive", "warning"));
        assertNull(page("issue.disk.high2", "warning"));
        assertEquals("live", page("issue.disk.high2", "critical"));
    }

    /** The page each old id showed before the move, kept as a frozen copy. Null is no button. */
    private static String oldPage(String id, String severity) {
        if (id.contains("SOFT_HANG")) return null;
        if (id.contains("DISK") || id.contains("BACKUP")) return "backups";
        if (id.contains("MOD_JAR_DRIFT")) return "mods.changes";
        if (id.contains("SILENT_FAIL")) return "logs";
        if (id.contains("WORLD_PRESSURE")) return "insights.world";
        if (id.contains("JOIN_SYNC")) return "session";
        if (id.contains("CLIENT_ON_SERVER")) return "mods.client";
        if (id.contains("MOD") || id.contains("CLIENT")) return "mods";
        if (id.contains("CONFIG")) return "insights.configs";
        if ("critical".equals(severity) || id.contains("LAG") || id.contains("TPS") || id.contains("MSPT")) return "live";
        return null;
    }

    /** Move targets nothing raises yet (see IssueWindowTest): no rule, so no button to compare. Their old ids are still checked. */
    private static final java.util.Set<String> NO_RULE_YET = java.util.Set.of("issue.disk.low", "issue.mod.connector-present");

    private static String noneAsNull(String p) {
        return "none".equals(p) ? null : p;
    }

    @Test
    void aMovedIdAndItsOldIdsShowTheSameButton() {
        for (String severity : new String[] {"info", "warning", "critical"}) {
            for (String target : dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves.fixedTargets()) {
                for (String old : dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves.legacyIds(target)) {
                    assertEquals(oldPage(old, severity), noneAsNull(page(old, severity)), "old " + old + " " + severity);
                    if (NO_RULE_YET.contains(target)) {
                        continue;
                    }
                    assertEquals(oldPage(old, severity), noneAsNull(page(target, severity)), old + " -> " + target + " " + severity);
                }
            }
        }
    }
}
