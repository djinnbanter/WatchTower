package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssuesLiveEvaluatorsPackTest {

    private static void install(String type, String enabledKey) {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", enabledKey, type,
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
    }

    @Test
    void diskFillPackNoLongerReplacesMessage() {
        install("DISK_FILL_PROJECTED", "NOT_A_SWITCH");
        try {
            JsonObject cache = new JsonObject();
            JsonObject proj = new JsonObject();
            proj.addProperty("verdict", "filling");
            proj.addProperty("confidence", "ok");
            proj.addProperty("days_until_full", 10.0);
            proj.addProperty("message", "≈10 days until full at current growth");
            cache.add(OpsCacheSchema.DISK_PROJECTION, proj);

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertEquals("issue.disk.fill-projected", r.id());
            assertEquals("DISK_FILL_PROJECTED", r.legacyKey());
            // F-diskfill: ten days out is not near, so the row is info now (warning only inside three days).
            assertEquals("info", r.severity());
            assertEquals("≈10 days until full at current growth", r.message());
            assertFalse(r.fixSteps().contains("Pack step."));
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void diskJumpPackNoLongerReplacesMessage() {
        install("DISK_HIGH", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject jump = new JsonObject();
            jump.addProperty("active", true);
            jump.addProperty("message", "dropped");
            cache.add(OpsCacheSchema.DISK_JUMP, jump);

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertEquals("issue.disk.jump", r.id());
            assertEquals("DISK_HIGH", r.legacyKey());
            assertEquals("warning", r.severity());
            assertEquals("dropped", r.message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void backupNotFoundPackNoLongerReplacesMessage() {
        install("BACKUP_NOT_FOUND", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject backups = new JsonObject();
            JsonObject last = new JsonObject();
            last.addProperty("status", "not_found");
            backups.add("last_backup", last);
            cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

            assertTrue(LiveRuleSupport.raise(cache, false, RulebookService.builtin()).isEmpty());

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache, true, RulebookService.builtin());
            assertEquals(1, out.size());
            assertEquals("issue.backup.not-found", out.getFirst().id());
            assertEquals("BACKUP_NOT_FOUND", out.getFirst().legacyKey());
            assertEquals("No backup archive found.", out.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void logStalePackNoLongerReplacesMessage() {
        install("LOG_STALE", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject stale = new JsonObject();
            stale.addProperty("active", true);
            stale.addProperty("message", "quiet");
            cache.add(OpsCacheSchema.LOG_STALE, stale);

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            assertEquals("issue.log.stale", out.getFirst().id());
            assertEquals("LOG_STALE", out.getFirst().legacyKey());
            assertEquals("quiet", out.getFirst().message());

            JsonObject inactive = new JsonObject();
            inactive.addProperty("active", false);
            cache.add(OpsCacheSchema.LOG_STALE, inactive);
            assertTrue(LiveRuleSupport.raise(cache).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void externalKillPackNoLongerReplacesMessage() {
        install("oom", "EXTERNAL_KILL_DETECT_ENABLED");
        try {
            JsonObject cache = new JsonObject();
            JsonObject ek = new JsonObject();
            ek.addProperty(OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, "oom");
            cache.add(OpsCacheSchema.EXTERNAL_KILL, ek);

            assertTrue(LiveRuleSupport.raise(cache, List.of(), new DetectorSettings(true, false, true, true, true, true)).isEmpty());

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertEquals("issue.external.oom", r.key());
            assertEquals("EXTERNAL_KILL:oom", r.legacyKey());
            assertEquals("warning", r.severity());
            assertEquals("Killed by the OS out-of-memory killer", r.message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void modIssuesPackNoLongerReplacesMessage() {
        install("MOD_ISSUES", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject block = new JsonObject();
            JsonArray entries = new JsonArray();
            JsonObject entry = new JsonObject();
            entry.addProperty("id", "MOD-example");
            entry.addProperty("mod_id", "example");
            entry.addProperty("message", "old");
            entry.addProperty("severity", "warning");
            entries.add(entry);
            block.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, entries);
            cache.add(OpsCacheSchema.MOD_ISSUES, block);

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            assertEquals("issue.mod.log.example", out.getFirst().key());
            assertEquals("warning", out.getFirst().severity());
            assertEquals("old", out.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void worldRiskDisabledPackNoLongerReplacesMessage() {
        install("WORLD_RISK_DISABLED", "WORLD_RISK_ENABLED");
        try {
            JsonObject cache = new JsonObject();
            JsonObject light = new JsonObject();
            JsonArray mods = new JsonArray();
            JsonObject mod = new JsonObject();
            mod.addProperty("id", "dimmod");
            mod.addProperty("jar_file", "dimmod-1.0.jar.disabled");
            mod.addProperty("disabled", true);
            JsonObject risk = new JsonObject();
            risk.addProperty("level", "high");
            JsonArray reasons = new JsonArray();
            reasons.add("world_dimension_folders:dimmod");
            risk.add("reasons", reasons);
            mod.add("world_risk", risk);
            mods.add(mod);
            light.add("mods", mods);
            cache.add("mods_light", light);

            assertTrue(LiveRuleSupport.raise(cache, List.of(), new DetectorSettings(true, true, true, true, true, false)).isEmpty());

            List<IssuesLiveRecord> found = LiveRuleSupport.raise(cache);
            assertEquals(1, found.size());
            assertEquals("issue.world.risk-disabled.dimmod", found.getFirst().key());
            assertEquals("WORLD_RISK_DISABLED:dimmod", found.getFirst().legacyKey());
            assertEquals("Disabled mod dimmod still looks tied to the world (dimmod-1.0.jar.disabled)", found.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    /** A29 extended: a lag row keeps the rule's own words even when a pack declares a TICK_LAG rule. */
    @Test
    void lagPackNoLongerReplacesMessage() {
        install("TICK_LAG", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject lag = new JsonObject();
            JsonArray entries = new JsonArray();
            JsonObject entry = new JsonObject();
            entry.addProperty("id", "LAG-1");
            entry.addProperty("severity", "critical");
            entries.add(entry);
            lag.add("entries", entries);
            cache.add(OpsCacheSchema.LAG_ISSUES, lag);

            List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
            assertEquals(1, out.size());
            assertEquals("issue.lag.tick", out.getFirst().id());
            assertEquals("Tick lag detected", out.getFirst().message());
            assertFalse(out.getFirst().fixSteps().contains("Pack step."));
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }
}
