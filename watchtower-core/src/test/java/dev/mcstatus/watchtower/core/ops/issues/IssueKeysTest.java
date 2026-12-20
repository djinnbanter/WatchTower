package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.ops.LiveRuleSupport;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Text;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The key table: every key the code raises is declared once, with its writers, window and resolve rule. */
class IssueKeysTest {

    private static final String NOW = "2026-11-08T12:00:00Z";

    @AfterEach
    void clearStorageNotice() {
        StorageNotices.clear();
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static Path root(String rel) {
        Path p = Path.of(rel);
        if (!Files.exists(p)) {
            p = Path.of("..", rel);
        }
        assertTrue(Files.exists(p), "missing: " + p.toAbsolutePath());
        return p;
    }

    private static JsonObject json(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject parse(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** One cache with a block for every live detector that needs no sample file. */
    private static JsonObject everyDetectorCache() {
        JsonObject modLogError = parse("{\"mod_id\":\"create\",\"total\":4,\"top_category\":\"logger_error\"}");
        JsonArray errors = new JsonArray();
        errors.add(modLogError);
        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(errors, 0, limits());
        // An entry with no id still raises, keyed by its mod_id.
        JsonObject fallback = parse("{\"mod_id\":\"fallbackmod\",\"message\":\"bad\"}");
        peek.add(fallback);
        JsonObject cache = parse("""
                {
                  "lag_issues": {"entries": [{"severity": "critical", "message": "MSPT spike"}]},
                  "log_stale": {"active": true, "message": "quiet"},
                  "disk_projection": {"verdict": "filling", "confidence": "ok", "days_until_full": 5.0},
                  "disk_jump": {"active": true, "message": "jump"},
                  "backups_live": {"last_backup": {"status": "stale", "message": "old"},
                      "inventory": [{"filename": "a.zip", "verify": {"status": "broken"}}]},
                  "external_kill": {"subtype": "oom", "killed_at": "2026-11-08T10:00:00Z"},
                  "world_pressure": {"learning": true, "correlated_with_mspt": false, "classifiers": [],
                      "dimensions": [{"id": "minecraft:overworld", "entities": 3000, "items": 1840, "living": 900,
                          "players": 2, "baseline": {"entities_p95": 0}}],
                      "streaks": {"item_storm:minecraft:overworld": 3}},
                  "mods_light": {"mods": [
                      {"id": "bigmod", "disabled": true, "world_risk": {"level": "high"}}],
                      "client_only_mods": [{"mod_id": "iris", "confidence": "high"}]},
                  "soft_hang": {"active": true, "phase": "ticking", "stall_seconds": 60,
                      "started_at": "2026-11-08T11:00:00Z"}
                }
                """);
        JsonObject modIssues = new JsonObject();
        modIssues.add("entries", peek);
        cache.add("mod_issues", modIssues);
        return cache;
    }

    private static JsonObject notFoundBackupCache() {
        return parse("{\"backups_live\": {\"last_backup\": {\"status\": \"not_found\"}}}");
    }

    /** Rows each live run raised, from a cache with nothing in the ledger yet. */
    private static List<IssuesLiveRecord> liveRows(JsonObject cache) {
        return IssuesLiveEvaluators.evaluateAndMerge(cache, List.of(), true, NOW, limits());
    }

    private static List<JsonObject> sampleCaches() throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (String dir : List.of("samples/fixtures/issues-live", "samples/fixtures/ops-cache")) {
            try (Stream<Path> files = Files.list(root(dir))) {
                for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json")).sorted()::iterator) {
                    out.add(json(f));
                }
            }
        }
        out.add(json(root("samples/fixtures/soft-hang/active.json")));
        return out;
    }

    private static List<IssuesLiveRecord> ruleAndNoticeRows() {
        List<Finding> findings = new ArrayList<>();
        for (int i = 0; i < 22; i++) {
            findings.add(new Finding("issue.example.demo" + i, "issues", 50, Map.of("severity", "warning"),
                    new Text("Title", "A rule found something.", "", List.of("Fix it.")),
                    Map.of(), Source.LOCAL, "7", Map.of()));
        }
        Facts facts = Facts.builder(FactCatalogue.builtin()).build();
        List<IssuesLiveRecord> rows = new RuleFindingsSink().toIssues(
                findings, facts, new JsonObject(), List.of(), NOW);
        List<IssuesLiveRecord> all = new ArrayList<>(rows);
        all.add(IssuesLiveRecord.builder().id(RulebookUpdate.NOTICE_ID).key(RulebookUpdate.NOTICE_ID)
                .severity("info").status(IssuesLiveSchema.STATUS_OPEN).source(IssuesLiveSchema.SOURCE_OPS)
                .message("update failed").build());
        return all;
    }

    private static Set<String> reportIds() throws IOException {
        Set<String> ids = new TreeSet<>();
        try (Stream<Path> files = Files.list(root("samples/fixtures/rulebook-golden/inputs/staging"))) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json")).sorted()::iterator) {
                JsonObject facts = ReportPipeline.buildFacts(json(f), Instant.parse("2026-07-28T15:00:00Z"), limits());
                if (facts.has("issues") && facts.get("issues").isJsonArray()) {
                    facts.getAsJsonArray("issues").forEach(e -> {
                        if (e.isJsonObject() && e.getAsJsonObject().has("id")) {
                            ids.add(e.getAsJsonObject().get("id").getAsString());
                        }
                    });
                }
            }
        }
        return ids;
    }

    private static void assertDeclared(String writer, String key, Set<String> hit) {
        List<IssueKeyDef> defs = IssueKeys.defsFor(key);
        assertFalse(defs.isEmpty(), "key raised by " + writer + " but not declared: " + key);
        assertTrue(defs.stream().anyMatch(d -> d.allows(writer)),
                "key " + key + " raised by " + writer + " but no def lists that writer: " + defs);
        defs.stream().filter(d -> d.allows(writer)).forEach(d -> hit.add(d.key()));
    }

    @Test
    void everyRaisedKeyDeclared() throws IOException {
        Set<String> hit = new HashSet<>();
        Set<String> live = new TreeSet<>();

        List<JsonObject> caches = new ArrayList<>(sampleCaches());
        caches.add(everyDetectorCache());
        caches.add(notFoundBackupCache());
        StorageNotices.set("storage fell back");
        caches.add(new JsonObject());
        for (JsonObject cache : caches) {
            for (IssuesLiveRecord r : liveRows(cache)) {
                live.add(r.normalizedKey());
                assertDeclared("live", r.key(), hit);
            }
            // The six migrated raisers are rules now: the row is a rule row, and the old key rides in legacy_key.
            for (IssuesLiveRecord r : LiveRuleSupport.raise(cache, List.of(), NOW)) {
                IssueKeyDef def = IssueKeys.find(r).orElseThrow(() -> new AssertionError("rule row: " + r.key()));
                assertTrue(def.allows("rule"), "rule row not declared as rule: " + r.key());
                live.add(r.legacyKey().toUpperCase(java.util.Locale.ROOT));
            }
        }
        StorageNotices.clear();

        Set<String> report = reportIds();
        for (String id : report) {
            assertDeclared("report", id, hit);
        }

        Set<String> ruleDefsHit = new HashSet<>();
        Set<String> noticeKeys = new TreeSet<>();
        for (IssuesLiveRecord r : ruleAndNoticeRows()) {
            Optional<IssueKeyDef> def = IssueKeys.find(r);
            assertTrue(def.isPresent(), "rule or notice row not declared: " + r.key());
            if (r.ruleId().isBlank()) {
                noticeKeys.add(r.key());
                assertTrue(def.get().allows("notice"), "notice not declared as notice: " + r.key());
            } else {
                ruleDefsHit.add(def.get().key());
                assertTrue(def.get().allows("rule"), "rule row not declared as rule: " + r.key());
            }
        }

        // Guard: the run must reach each family the stage1 re-check named, or it proves nothing.
        for (String prefix : List.of("CLIENT_ON_SERVER:", "EXTERNAL_KILL:", "SILENT_FAIL:", "WORLD_PRESSURE:",
                "JOIN_SYNC:", "WORLD_RISK_DISABLED:", "MOD-", "MOD_JAR_DRIFT:")) {
            assertTrue(live.stream().anyMatch(k -> k.startsWith(prefix)), "live run never raised " + prefix + "*: " + live);
        }
        for (String k : List.of("TICK_LAG", "LOG_STALE", "DISK_FILL_PROJECTED", "DISK_HIGH", "BACKUP_STALE",
                "BACKUP_VERIFY_FAILED", "BACKUP_NOT_FOUND", "SOFT_HANG", "STORAGE_FALLBACK")) {
            assertTrue(live.contains(k), "live run never raised " + k + ": " + live);
        }
        assertTrue(report.size() >= 15, "report run raised too few keys: " + report);
        assertEquals(Set.of(IssueKeys.RULE_ROW_KEY), ruleDefsHit);
        assertEquals(Set.of(RulebookUpdate.NOTICE_ID, RuleFindingsSink.HELD_BACK_ID), noticeKeys);
    }

    /**
     * The staging inputs cannot reach the DR command line and the forensics collector, so the literal ids in
     * those sources are read straight from the code.
     */
    @Test
    void everyReportIdInSourceDeclared() throws IOException {
        Path src = root("watchtower-core/src/main/java/dev/mcstatus/watchtower/core");
        Pattern addIssue = Pattern.compile("addIssue\\(\\s*\"([A-Z][A-Z0-9_]+)\"");
        Pattern idProp = Pattern.compile("reportId\\(\"([A-Z][A-Z0-9_]+)\"\\)"); // R11 T12: raisers name ids via IssueIdMoves.reportId("OLD")
        Pattern drIssue = Pattern.compile("addDrIssue\\(\\s*\\w+,\\s*\"([A-Z][A-Z0-9_]+)\"");
        // R15b D35: raisers that ask the report seam name their rule id as a literal ("issue.<group>.<name>").
        Pattern ruleId = Pattern.compile("\"(issue\\.[a-z0-9-]+\\.[a-z0-9-]+)\"");
        Set<String> ids = new TreeSet<>();
        ids.addAll(scan(src.resolve("analyze/FactsBuilder.java"), addIssue));
        ids.addAll(scan(src.resolve("analyze/FactsBuilder.java"), idProp));
        ids.addAll(scan(src.resolve("analyze/FactsBuilder.java"), ruleId));
        // R15b task 7: addRebootIssue names its rule id as a literal, so the rule-id scan sees it (checked below).
        ids.addAll(scan(src.resolve("collect/ModForensicsCollector.java"), idProp));
        ids.addAll(scan(src.resolve("collect/ModForensicsCollector.java"), ruleId));
        ids.addAll(scan(src.resolve("report/dr/DrCrashLoopAnalyzer.java"), drIssue));
        ids.addAll(scan(src.resolve("report/dr/DrCrashLoopAnalyzer.java"), ruleId));
        ids.addAll(scan(src.resolve("report/dr/DrModListDiffAnalyzer.java"), drIssue));
        ids.addAll(scan(src.resolve("report/dr/DrModListDiffAnalyzer.java"), ruleId));
        assertTrue(ids.size() >= 35, "source scan found too few ids, a pattern may have rotted: " + ids);
        for (String id : ids) {
            assertDeclared("report", id, new HashSet<>());
        }
        assertTrue(ids.containsAll(Set.of("issue.crash.report-missing", "issue.server.crash-loop",
                "issue.mod.set-changed",
                "issue.mod.corrupt-jar", "issue.config.corrupt", "issue.mod.index-stale", "issue.mod.load-failed")),
                ids.toString());
        // R15b task 7: the host-number raisers, including the reboot row and the two helper methods.
        assertTrue(ids.containsAll(Set.of("issue.host.manual-reboot", "issue.lag.cant-keep-up", "issue.memory.oom-heap",
                "issue.gc.pressure")), ids.toString());
    }

    private static Set<String> scan(Path file, Pattern p) throws IOException {
        Set<String> out = new TreeSet<>();
        Matcher m = p.matcher(Files.readString(file, StandardCharsets.UTF_8));
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    void writerDeclared() {
        // BACKUP_VERIFY_FAILED and the six prefix families come from the live pass only.
        assertFalse(IssueKeys.defsFor("BACKUP_VERIFY_FAILED").stream().anyMatch(d -> d.allows("report")));
        assertFalse(IssueKeys.defsFor("JOIN_SYNC:missing_mod|abc123abc123").stream().anyMatch(d -> d.allows("report")));
        // A report-only key is not a live key.
        assertFalse(IssueKeys.defsFor("SERVER_DOWN").stream().anyMatch(d -> d.allows("live")));
        assertTrue(IssueKeys.defsFor("SERVER_DOWN").stream().anyMatch(d -> d.allows("report")));
        // Shared keys are declared for both writers.
        assertTrue(IssueKeys.defsFor("DISK_HIGH").stream().anyMatch(d -> d.allows("live")));
        assertTrue(IssueKeys.defsFor("DISK_HIGH").stream().anyMatch(d -> d.allows("report")));
        // The admin may touch any declared key.
        assertTrue(IssueKeys.defsFor("SERVER_DOWN").stream().allMatch(d -> d.allows("admin")));
    }

    @Test
    void prefixKeysMatch() {
        IssueKeyDef underscore = IssueKeys.find("MOD_FOO", null).orElseThrow();
        assertEquals("MOD_*", underscore.key());
        assertEquals(IssueKeyDef.Match.PREFIX, underscore.match());

        IssueKeyDef dash = IssueKeys.find("MOD-create", null).orElseThrow();
        assertEquals("MOD-*", dash.key());
        assertNotEquals("MOD_*", dash.key());

        // Keys are compared upper-cased, as the ledger does.
        assertEquals("MOD-*", IssueKeys.find("mod-create", null).orElseThrow().key());
        assertEquals("CLIENT_ON_SERVER:*", IssueKeys.find("client_on_server:iris", null).orElseThrow().key());

        // An exact def beats a prefix def, and the longer prefix beats the shorter.
        assertEquals("MOD_LOAD_FAILED", IssueKeys.find("MOD_LOAD_FAILED", null).orElseThrow().key());
        assertEquals("MOD_JAR_DRIFT:*", IssueKeys.find("MOD_JAR_DRIFT:swap.jar", null).orElseThrow().key());
    }

    @Test
    void sixPrefixFamiliesDeclared() {
        for (String key : List.of("CLIENT_ON_SERVER:iris", "EXTERNAL_KILL:oom", "SILENT_FAIL:kubejs|a.js:3",
                "WORLD_PRESSURE:item_storm:minecraft:overworld", "JOIN_SYNC:missing_mod|0123456789ab",
                "WORLD_RISK_DISABLED:bigmod")) {
            IssueKeyDef def = IssueKeys.find(key, "live").orElseThrow(() -> new AssertionError(key));
            assertEquals(IssueKeyDef.Match.PREFIX, def.match(), key);
            assertEquals(Set.of("live"), def.writers(), key);
            assertEquals(Resolve.AFTER_HOLD_DOWN, def.resolve(), key);
            assertTrue(def.inputBlock() != null, key + " needs an input block");
            assertTrue(def.detector() != null, key + " needs a detector switch");
        }
        // Stage1 row 2: these were resolved by the old prefix loop but missing from the spec list.
        assertEquals("clientOnServer", IssueKeys.find("CLIENT_ON_SERVER:iris", "live").orElseThrow().detector());
        assertEquals("joinClinic", IssueKeys.find("JOIN_SYNC:x", "live").orElseThrow().detector());
    }

    @Test
    void sharedKeysHaveOneDefPerWindow() {
        for (String key : List.of("TICK_LAG", "MSPT_HIGH", "TPS_LOW", "LOG_STALE", "DISK_HIGH", "DISK_FILL_PROJECTED",
                "BACKUP_NOT_FOUND", "BACKUP_STALE")) {
            IssueKeyDef live = IssueKeys.find(key, "live").orElseThrow(() -> new AssertionError(key + " live"));
            IssueKeyDef report = IssueKeys.find(key, "report").orElseThrow(() -> new AssertionError(key + " report"));
            assertEquals("live", live.window(), key);
            assertEquals("report", report.window(), key);
            assertEquals(Set.of("live"), live.writers(), key);
            assertEquals(Set.of("report"), report.writers(), key);
        }
        // A key with no def for the asked window is empty, not the other window's def.
        assertTrue(IssueKeys.find("SERVER_DOWN", "live").isEmpty());
        assertTrue(IssueKeys.find("BACKUP_VERIFY_FAILED", "report").isEmpty());
        // No (key, window) pair is declared twice.
        Set<String> seen = new HashSet<>();
        for (IssueKeyDef d : IssueKeys.ALL) {
            assertTrue(seen.add(d.key() + "@" + d.window()), "duplicate def: " + d.key() + "@" + d.window());
        }
    }

    /** The report writes TICK_LAG, MSPT_HIGH and TPS_LOW together, so only the live window is exclusive. */
    @Test
    void exclusivityIsLiveOnly() {
        for (IssueKeyDef d : IssueKeys.ALL) {
            if (d.window().equals("report")) {
                assertFalse(d.exclusiveInFamily(), "report def must not be exclusive: " + d.key());
            }
        }
        for (String key : List.of("TICK_LAG", "MSPT_HIGH", "TPS_LOW")) {
            assertTrue(IssueKeys.find(key, "live").orElseThrow().exclusiveInFamily(), key);
            assertFalse(IssueKeys.find(key, "report").orElseThrow().exclusiveInFamily(), key);
        }
    }

    @Test
    void familiesAndResolveRules() {
        for (String key : List.of("TICK_LAG", "MSPT_HIGH", "TPS_LOW")) {
            IssueKeyDef d = IssueKeys.find(key, "live").orElseThrow();
            assertEquals("lag", d.family());
            assertTrue(d.exclusiveInFamily(), key);
        }
        for (String key : List.of("BACKUP_NOT_FOUND", "BACKUP_STALE", "BACKUP_VERIFY_FAILED")) {
            IssueKeyDef d = IssueKeys.find(key, "live").orElseThrow();
            assertEquals("backup", d.family());
            assertFalse(d.exclusiveInFamily(), key);
        }
        assertEquals("disk", IssueKeys.find("DISK_HIGH", "live").orElseThrow().family());
        assertEquals("disk", IssueKeys.find("DISK_FILL_PROJECTED", "live").orElseThrow().family());

        assertEquals(Resolve.ON_NEXT_CLEAN_BOOT, IssueKeys.find("MOD_LOAD_FAILED", null).orElseThrow().resolve());
        for (String key : List.of("SERVER_DOWN", "ABNORMAL_STOP", "MANUAL_REBOOT", "OOM", "CRASH_REPORT",
                "BACKUP_NOT_CONFIGURED", "DH_PREGEN_STALL", "CHUNKY_PREGEN_STALL", "SECURITY_BACKDOOR_MOD",
                "CORRUPTED_MOD_JAR", "issue.server.crash-loop", "issue.crash.report-missing")) {
            IssueKeyDef d = IssueKeys.find(key, "report").orElseThrow(() -> new AssertionError(key));
            assertEquals(Resolve.ON_REVIEW, d.resolve(), key);
            assertEquals(Set.of("report"), d.writers(), key);
        }
        assertEquals(Resolve.NEVER_AUTO, IssueKeys.find("issue.rulebook.update-failed", null).orElseThrow().resolve());
        assertEquals(Resolve.NEVER_AUTO, IssueKeys.find("issue.rulebook.held-back", null).orElseThrow().resolve());
    }

    /** Amendment 9: a key counts as evaluated when its input block is in the ops doc. */
    @Test
    void inputBlocksDeclared() {
        assertEquals("lag_issues", IssueKeys.find("TICK_LAG", "live").orElseThrow().inputBlock());
        assertEquals("log_stale", IssueKeys.find("LOG_STALE", "live").orElseThrow().inputBlock());
        assertEquals("disk_projection", IssueKeys.find("DISK_FILL_PROJECTED", "live").orElseThrow().inputBlock());
        assertEquals("disk_jump", IssueKeys.find("DISK_HIGH", "live").orElseThrow().inputBlock());
        assertEquals("backups_live", IssueKeys.find("BACKUP_STALE", "live").orElseThrow().inputBlock());
        assertEquals("mod_issues", IssueKeys.find("MOD-create", null).orElseThrow().inputBlock());
        assertEquals("mods_inventory", IssueKeys.find("MOD_JAR_DRIFT:a.jar", null).orElseThrow().inputBlock());
        assertEquals("mods_light|modrinth_scan", IssueKeys.find("CLIENT_ON_SERVER:iris", null).orElseThrow().inputBlock());
        assertEquals("backupTracking", IssueKeys.find("BACKUP_STALE", "live").orElseThrow().detector());
        // No input block: the detector has none, so it counts as evaluated on every live pass.
        assertNull(IssueKeys.find("STORAGE_FALLBACK", "live").orElseThrow().inputBlock());
        assertNull(IssueKeys.find("SOFT_HANG", "live").orElseThrow().inputBlock());
    }

    @Test
    void ruleRowsAndNoticesAreDeclaredByPatternAndPrefix() {
        IssuesLiveRecord rule = IssuesLiveRecord.builder().id("issue.example.demo").key("issue.example.demo")
                .ruleId("issue.example.demo").source(IssuesLiveSchema.SOURCE_OPS).build();
        IssueKeyDef def = IssueKeys.find(rule).orElseThrow();
        assertEquals(IssueKeyDef.Match.PATTERN, def.match());
        assertEquals(Set.of("rule"), def.writers());
        assertEquals("live", def.window());
        assertEquals(Resolve.AFTER_HOLD_DOWN, def.resolve());

        // The same text without a rule id is not a rule row.
        IssuesLiveRecord plain = rule.toBuilder().ruleId("").build();
        assertTrue(IssueKeys.find(plain).isEmpty());

        IssuesLiveRecord notice = IssuesLiveRecord.builder().id("issue.rulebook.held-back")
                .key("issue.rulebook.held-back").build();
        assertEquals(Set.of("notice"), IssueKeys.find(notice).orElseThrow().writers());
    }

    @Test
    void builtinRuleRowsUseTheirOwnDefAndOthersKeepRuleRow() {
        IssuesLiveRecord disk = IssuesLiveRecord.builder().id("issue.disk.jump").key("issue.disk.jump")
                .ruleId("issue.disk.jump").ruleSource("builtin").build();
        IssueKeyDef def = IssueKeys.find(disk).orElseThrow();
        assertEquals("disk", def.family());
        assertEquals("disk_jump", def.inputBlock());
        assertEquals(Set.of("rule"), def.writers());
        // The same id from an official or local file keeps the pattern def.
        for (String source : List.of("official", "local", "")) {
            assertEquals(IssueKeys.RULE_ROW_KEY,
                    IssueKeys.find(disk.toBuilder().ruleSource(source).build()).orElseThrow().key(), source);
        }
        // A suffixed row key (one row per entity) still finds the rule id's def.
        IssuesLiveRecord world = IssuesLiveRecord.builder().id("issue.world.mob-spike.minecraft-overworld")
                .key("issue.world.mob-spike.minecraft-overworld").ruleId("issue.world.mob-spike")
                .ruleSource("builtin").build();
        assertEquals("worldPressure", IssueKeys.find(world).orElseThrow().detector());
        // A built-in rule id the table does not declare falls back to the pattern def.
        IssuesLiveRecord other = disk.toBuilder().ruleId("issue.example.demo").build();
        assertEquals(IssueKeys.RULE_ROW_KEY, IssueKeys.find(other).orElseThrow().key());
    }

    @Test
    void builtinRuleIdsMirrorTheOldKeys() {
        assertEquals(Resolve.ON_REVIEW, builtinDef("issue.server.abnormal-stop").resolve());
        assertEquals(Resolve.ON_NEXT_CLEAN_BOOT, builtinDef("issue.mod.load-failed").resolve());
        for (String id : List.of("issue.lag.tick", "issue.lag.mspt-high", "issue.lag.tps-low")) {
            IssueKeyDef d = builtinDef(id);
            assertEquals("lag", d.family(), id);
            assertTrue(d.exclusiveInFamily(), id);
            assertEquals("lag_issues", d.inputBlock(), id);
        }
        assertFalse(builtinDef("issue.lag.cant-keep-up").exclusiveInFamily());
        assertEquals("disk", builtinDef("issue.disk.high").family());
        assertEquals("disk_projection", builtinDef("issue.disk.fill-projected").inputBlock());
        assertEquals("backupTracking", builtinDef("issue.backup.not-found").detector());
        assertEquals("joinClinic", builtinDef("issue.join.missing-mod").detector());
        assertEquals("silentFail", builtinDef("issue.script.kubejs").detector());
        assertEquals("externalKill", builtinDef("issue.external.oom").detector());
        assertEquals("worldRisk", builtinDef("issue.world.risk-disabled").detector());
        assertEquals("mod_issues", builtinDef("issue.mod.log").inputBlock());
        assertEquals("mods_inventory", builtinDef("issue.mod.jar-drift").inputBlock());
    }

    private static IssueKeyDef builtinDef(String id) {
        return IssueKeys.find(IssuesLiveRecord.builder().id(id).key(id).ruleId(id).ruleSource("builtin").build())
                .orElseThrow(() -> new AssertionError(id));
    }

    @Test
    void unknownKeyHasNoDef() {
        assertTrue(IssueKeys.find("NOT_A_REAL_KEY", null).isEmpty());
        assertTrue(IssueKeys.defsFor("NOT_A_REAL_KEY").isEmpty());
        assertTrue(IssueKeys.find("", null).isEmpty());
        assertTrue(IssueKeys.find((String) null, null).isEmpty());
    }

    @Test
    void modIssueKeyShapeMatchesToday() {
        // The id ModIssuePeekBuilder writes is MOD-<mod> (no rank since R44); the table must cover it.
        JsonObject entry = ModIssuePeekBuilder.buildPeekEntry(
                parse("{\"mod_id\":\"create\",\"total\":2,\"top_category\":\"logger_error\"}"), 3, limits());
        String id = entry.get("id").getAsString().toUpperCase(Locale.ROOT);
        assertEquals("MOD-CREATE", id);
        assertEquals("MOD-*", IssueKeys.find(id, "live").orElseThrow().key());
    }

    @Test
    void noModLogPrefixDef() {
        // A37: nothing raises MOD_LOG:, so no def declares it.
        assertTrue(IssueKeys.ALL.stream().noneMatch(d -> d.key().startsWith("MOD_LOG")),
                "MOD_LOG:* def has no writer");
    }
}
