package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void diskFillPackReplacesMessage() {
        install("DISK_FILL_PROJECTED", "NOT_A_SWITCH");
        try {
            JsonObject cache = new JsonObject();
            JsonObject proj = new JsonObject();
            proj.addProperty("verdict", "filling");
            proj.addProperty("confidence", "ok");
            proj.addProperty("days_until_full", 10.0);
            proj.addProperty("message", "≈10 days until full at current growth");
            cache.add(OpsCacheSchema.DISK_PROJECTION, proj);

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromDisk(cache, 14.0);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertEquals("DISK_FILL_PROJECTED", r.normalizedKey());
            assertEquals("warning", r.severity());
            assertEquals("Pack summary.", r.message());
            assertEquals("Pack step.", r.fixSteps().getFirst());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void diskJumpPackReplacesMessage() {
        install("DISK_HIGH", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject jump = new JsonObject();
            jump.addProperty("active", true);
            jump.addProperty("message", "dropped");
            cache.add(OpsCacheSchema.DISK_JUMP, jump);

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromDisk(cache, 14.0);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertEquals("DISK_HIGH", r.normalizedKey());
            assertEquals("warning", r.severity());
            assertEquals("Pack summary.", r.message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void backupNotFoundPackReplacesMessage() {
        install("BACKUP_NOT_FOUND", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject backups = new JsonObject();
            JsonObject last = new JsonObject();
            last.addProperty("status", "not_found");
            backups.add("last_backup", last);
            cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

            assertTrue(IssuesLiveEvaluators.fromBackups(cache, false).isEmpty());

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromBackups(cache, true);
            assertEquals(1, out.size());
            assertEquals("BACKUP_NOT_FOUND", out.getFirst().normalizedKey());
            assertEquals("Pack summary.", out.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void logStalePackReplacesMessage() {
        install("LOG_STALE", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject stale = new JsonObject();
            stale.addProperty("active", true);
            stale.addProperty("message", "quiet");
            cache.add(OpsCacheSchema.LOG_STALE, stale);

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromLogStale(cache);
            assertEquals(1, out.size());
            assertEquals("LOG_STALE", out.getFirst().normalizedKey());
            assertEquals("Pack summary.", out.getFirst().message());

            JsonObject inactive = new JsonObject();
            inactive.addProperty("active", false);
            cache.add(OpsCacheSchema.LOG_STALE, inactive);
            assertTrue(IssuesLiveEvaluators.fromLogStale(cache).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void externalKillPackReplacesMessage() {
        install("oom", "EXTERNAL_KILL_DETECT_ENABLED");
        try {
            JsonObject cache = new JsonObject();
            JsonObject ek = new JsonObject();
            ek.addProperty(OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, "oom");
            cache.add(OpsCacheSchema.EXTERNAL_KILL, ek);

            assertTrue(IssuesLiveEvaluators.fromExternalKill(cache, false).isEmpty());

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromExternalKill(cache, true);
            assertEquals(1, out.size());
            IssuesLiveRecord r = out.getFirst();
            assertTrue(r.normalizedKey().startsWith("EXTERNAL_KILL"));
            assertEquals("warning", r.severity());
            assertEquals("Pack summary.", r.message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void modIssuesPackReplacesMessage() {
        install("MOD_ISSUES", null);
        try {
            JsonObject cache = new JsonObject();
            JsonObject block = new JsonObject();
            JsonArray entries = new JsonArray();
            JsonObject entry = new JsonObject();
            entry.addProperty("id", "MOD_LOG:example");
            entry.addProperty("message", "old");
            entry.addProperty("severity", "warning");
            entries.add(entry);
            block.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, entries);
            cache.add(OpsCacheSchema.MOD_ISSUES, block);

            List<IssuesLiveRecord> out = IssuesLiveEvaluators.fromModIssues(cache);
            assertEquals(1, out.size());
            assertEquals("MOD_LOG:example", out.getFirst().key());
            assertEquals("warning", out.getFirst().severity());
            assertEquals("Pack summary.", out.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void worldRiskDisabledPackReplacesMessage() {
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

            assertTrue(IssuesLiveEvaluators.fromWorldRiskDisabled(cache, false).isEmpty());

            List<IssuesLiveRecord> found = IssuesLiveEvaluators.fromWorldRiskDisabled(cache, true);
            assertEquals(1, found.size());
            assertTrue(found.getFirst().normalizedKey().startsWith("WORLD_RISK_DISABLED"));
            assertEquals("Pack summary.", found.getFirst().message());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }
}
