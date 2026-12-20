package dev.mcstatus.watchtower.core;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.collect.ClientModDetector;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.CrashDetails;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModHealthTest {

    @Test
    void crashLabelPrefersExceptionOverWatchingServer() {
        String label = CrashDetails.formatLabel(
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 6000",
                "java.lang.Error",
                "Watching Server");
        assertTrue(label.contains("ServerHangWatchdog"));
        assertFalse(label.endsWith("(java.lang.Error)"));
    }

    @Test
    void modCorruptFromProvidedByMod() {
        // A missing file other than the access transformer is a damaged jar.
        String line = "[main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: "
                + "Mod file META-INF/neoforge.mods.toml provided by mod pride does not exist!";
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line);
        assertNotNull(hit);
        assertEquals(ModErrorCategory.MOD_CORRUPT, hit.category());
        assertEquals("pride", hit.primaryMod());
    }

    @Test
    void recipeParseAttributesOwnerMod() {
        String line = "[main/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe "
                + "farmersdelight:cutting/echo_trapdoor: com.google.gson.JsonParseException: Unknown item 'deeperdarker:echo_planks'";
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine(line);
        JsonArray arr = analyzer.toJsonArray();
        assertFalse(arr.isEmpty());
        boolean found = false;
        for (var el : arr) {
            String modId = el.getAsJsonObject().get("mod_id").getAsString();
            if ("farmersdelight".equals(modId) || "deeperdarker".equals(modId)) {
                found = true;
            }
        }
        assertTrue(found);
    }

    @Test
    void unknownItemRecipeMissingItem() {
        String line = "com.google.gson.JsonSyntaxException: Unknown item 'biomesoplenty:cherry_log'";
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line);
        assertNotNull(hit);
        assertEquals(ModErrorCategory.RECIPE_MISSING_ITEM, hit.category());
        assertEquals("biomesoplenty", hit.primaryMod());
    }

    @Test
    void recipeCompatRecommendationHasActionFields() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("Parsing error loading recipe connector:recipes/integration/emi/test_recipe");
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", analyzer.toJsonArray());
        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, limits());
        assertFalse(result.recommendations().isEmpty());
        JsonObject rec = result.recommendations().get(0).getAsJsonObject();
        assertEquals("recipe_compat", rec.get("category").getAsString());
        // LL4 task 14: the line does not say that an update is the fix.
        assertFalse(rec.has("action"), rec.toString());
        assertEquals(3, rec.getAsJsonArray("fix_steps").size());
    }

    @Test
    void modCorruptRecommendationHasWorryMetadata() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("[main/ERROR] provided by mod pride does not exist");
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", analyzer.toJsonArray());
        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, limits());
        assertFalse(result.recommendations().isEmpty());
        JsonObject rec = result.recommendations().get(0).getAsJsonObject();
        assertEquals("action", rec.get("worry_level").getAsString());
        assertTrue(rec.get("action_needed").getAsBoolean());
        assertTrue(rec.has("should_worry"));
        assertTrue(rec.has("explanation"));
        assertTrue(rec.has("fix_steps"));
        JsonArray steps = rec.getAsJsonArray("fix_steps");
        assertEquals(3, steps.size());
        assertTrue(steps.get(0).getAsString().startsWith("Back up the server first."));
        assertFalse(rec.has("install_hint"));
    }

    @Test
    void modLogErrorRowHasCategoryLabel() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("[main/ERROR] provided by mod pride does not exist");
        JsonObject row = analyzer.toJsonArray().get(0).getAsJsonObject();
        assertEquals("mod_corrupt", row.get("top_category").getAsString());
        assertEquals("missing file", row.get("category_label").getAsString());
    }

    @Test
    void modRecommendationsFromLogErrors() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("provided by mod pride does not exist");
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", analyzer.toJsonArray());
        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, limits());
        assertEquals(1, result.recommendations().size());
        JsonObject rec = result.recommendations().get(0).getAsJsonObject();
        assertEquals("pride", rec.get("mod_id").getAsString());
        assertEquals("mod_corrupt", rec.get("category").getAsString());
        assertEquals("warning", rec.get("severity").getAsString());
        assertFalse(rec.has("action"), rec.toString());
        assertEquals(1, result.severeIssues().size());
        assertEquals("pride", result.severeIssues().get(0).modId());
        assertEquals(ModErrorCategory.MOD_CORRUPT, result.severeIssues().get(0).category());
    }

    @Test
    void bootOnlyModErrorsDemotedWhenRuntimeCrashPresent() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("[main/ERROR] provided by mod pride does not exist", true);
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", analyzer.toJsonArray());
        assertTrue(optional.getAsJsonArray("mod_log_errors").get(0).getAsJsonObject()
                .get("boot_only").getAsBoolean());

        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("failure_kind", "mod_runtime");
        crash.addProperty("historical", false);
        crash.addProperty("acknowledged", false);
        crashes.add(crash);
        optional.add("crash_summaries", crashes);

        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, limits());
        assertFalse(result.recommendations().isEmpty());
        JsonObject rec = result.recommendations().get(0).getAsJsonObject();
        assertEquals("info", rec.get("severity").getAsString());
        assertTrue(rec.get("demoted").getAsBoolean());
        assertEquals("boot_hygiene", rec.get("demotion_reason").getAsString());
        assertFalse(rec.get("blocking").getAsBoolean());
    }

    @Test
    void fmlRankTwoDoesNotStealWatchdogFix() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("[main/ERROR] provided by mod pride does not exist", true);
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", analyzer.toJsonArray());

        JsonArray hits = new JsonArray();
        JsonObject hit = new JsonObject();
        hit.addProperty("id", "fml_unsupported_optional_dependencies");
        hit.addProperty("priority", 40);
        hit.addProperty("message_key", "fml.unsupported_optional_dependencies");
        JsonArray mods = new JsonArray();
        mods.add("optionalmod");
        hit.add("mod_ids", mods);
        hits.add(hit);
        optional.add("known_pattern_hits", hits);

        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("failure_kind", "watchdog");
        crash.addProperty("stall_mod_id", "squaremap");
        crash.addProperty("historical", false);
        crash.addProperty("acknowledged", false);
        crashes.add(crash);
        optional.add("crash_summaries", crashes);

        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, limits());
        assertFalse(result.recommendations().isEmpty());
        JsonObject rec = result.recommendations().get(0).getAsJsonObject();
        // G-05: FML/boot hygiene stays demoted when an active watchdog crash exists
        assertTrue(rec.get("demoted").getAsBoolean());
        assertEquals("boot_hygiene", rec.get("demotion_reason").getAsString());
        assertEquals("info", rec.get("severity").getAsString());
        assertEquals(40, optional.getAsJsonArray("known_pattern_hits").get(0).getAsJsonObject()
                .get("priority").getAsInt());
    }

    @Test
    void historicalWatchtowerCrashSkippedWhenVersionSufficient() {
        JsonObject optional = new JsonObject();
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("historical", true);
        crash.addProperty("exception", "dev.mcstatus.watchtower.core.report.ReportEngine");
        crashes.add(crash);
        optional.add("crash_summaries", crashes);
        JsonArray mods = new JsonArray();
        JsonObject wt = new JsonObject();
        wt.addProperty("id", "watchtower");
        wt.addProperty("version", "2.0.6");
        mods.add(wt);
        optional.add("mods", mods);
        JsonObject meta = new JsonObject();
        meta.addProperty("engine_version", "4.0.6");

        ModIssueAdvisor.AdvisorResult result = ModIssueAdvisor.analyze(optional, meta, limits());
        assertTrue(result.recommendations().isEmpty());
        assertTrue(result.severeIssues().isEmpty());
    }

    @Test
    void modRecommendationActionsIncludeSampleLine() {
        JsonObject optional = new JsonObject();
        JsonArray recs = new JsonArray();
        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", "pride");
        rec.addProperty("severity", "warning");
        rec.addProperty("count", 7);
        rec.addProperty("fix", "Reinstall pride from the official source or remove the jar from mods/.");
        rec.addProperty("sample_line", "[main/ERROR] provided by mod pride does not exist!");
        JsonObject cats = new JsonObject();
        cats.addProperty("mod_corrupt", 7);
        rec.add("by_category", cats);
        rec.addProperty("category", "mod_corrupt");
        recs.add(rec);
        optional.add("mod_recommendations", recs);

        var lines = BriefFormatters.fmtModRecommendationActions(optional, 8);
        assertFalse(lines.isEmpty());
        assertTrue(lines.get(0).contains("[pride]"));
        assertTrue(lines.get(0).contains("7 error"));
        assertTrue(lines.stream().anyMatch(l -> l.contains(">") && l.contains("pride")));
        assertTrue(BriefFormatters.hasWarningModRecommendations(optional));
    }

    @Test
    void clientModDetectorFlagsLikelyRemovable() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        for (String id : new String[]{"modmenu", "appleskin", "xaerominimap", "fabric_api"}) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            m.addProperty("version", "1.0");
            mods.add(m);
        }
        optional.add("mods", mods);
        ClientModDetector.apply(optional, limits());

        assertTrue(optional.has("client_only_mods"));
        String json = optional.getAsJsonArray("client_only_mods").toString();
        assertTrue(json.contains("modmenu"));
        assertFalse(json.contains("appleskin"), "AppleSkin is no longer on the client-only list (C4)");
        assertFalse(json.contains("fabric_api"));
    }

    @Test
    void clientNoiseUsesDisplayName() {
        // The client-class line is now a known issue (client-on-server): a silent-fail row of kind
        // known.client-on-server carrying mod_id. The brief names that mod by display name when one is known.
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan();
        List<LogKnownIssues.Hit> hits = new ArrayList<>(scan.line(
                "[main/ERROR] Attempted to load class net/minecraft/client/Options for invalid dist DEDICATED_SERVER"));
        // LL2 final I3: the known-issue entry reads the TRANSFORMER/<id>@ module id, not a bare package segment.
        hits.addAll(scan.line(
                "\tat TRANSFORMER/smithingtemplateviewer@1.0.0/com.example.smithingtemplateviewer.client.Viewer.<clinit>(Viewer.java:12)"));
        hits.addAll(scan.finish());
        assertEquals(1, hits.size());
        assertEquals("client-on-server", hits.get(0).id());
        JsonObject row = new JsonObject();
        row.addProperty("kind", "known." + hits.get(0).id());
        row.addProperty("mod_id", hits.get(0).mod());
        assertEquals("smithingtemplateviewer", row.get("mod_id").getAsString());

        JsonObject error = new JsonObject();
        error.addProperty("mod_id", row.get("mod_id").getAsString());
        error.addProperty("display_name", "Smithing Template Viewer");
        error.addProperty("total", 1);
        JsonArray errors = new JsonArray();
        errors.add(error);
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", errors);
        assertTrue(BriefFormatters.fmtModLogErrorsGlance(optional).contains("Smithing Template Viewer"));
    }

    // LL3 task 7: a client-class load line is a known issue, so ModErrorCategory.classify skips it. The analyzer turns
    // the known-issue hit back into the client_noise entry it gave before LL3.
    @Test
    void clientNoiseFromKnownRow() {
        String msg = "[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                + " for invalid dist DEDICATED_SERVER";
        String frame = "\tat TRANSFORMER/smithingtemplateviewer@1.0/com.example.smithingtemplateviewer.client"
                + ".Viewer.<clinit>(Viewer.java:12)";
        assertNull(ModErrorCategory.classify(msg));
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine(msg);
        analyzer.processLine("\tat net.neoforged.fml.loading.Something.load(Something.java:1)");
        analyzer.processLine(frame);
        analyzer.processLine(frame);
        JsonArray rows = analyzer.toJsonArray();
        assertEquals(1, rows.size());
        JsonObject row = rows.get(0).getAsJsonObject();
        assertEquals("client_noise", row.get("mod_id").getAsString());
        assertEquals(1, row.get("total").getAsInt());
        assertEquals(1, row.getAsJsonObject("by_category").get("client_on_server").getAsInt());
        assertEquals(msg, row.get("sample_line").getAsString());
        assertEquals("informational", row.get("worry_level").getAsString());
        // One count per line the item takes: a line with no mod frame still counts once.
        ModLogAnalyzer bare = new ModLogAnalyzer();
        bare.processLine(msg);
        JsonArray bareRows = bare.toJsonArray();
        assertEquals(1, bareRows.size());
        assertEquals(1, bareRows.get(0).getAsJsonObject().get("total").getAsInt());
        assertEquals(msg, bareRows.get(0).getAsJsonObject().get("sample_line").getAsString());
        // Three client-class lines of one mod give 3, not 1.
        ModLogAnalyzer three = new ModLogAnalyzer();
        for (int i = 0; i < 3; i++) {
            three.processLine(msg);
            three.processLine(frame);
        }
        assertEquals(3, three.toJsonArray().get(0).getAsJsonObject().get("total").getAsInt());
    }

    // The client_noise count takes the boot flag and time of the line it counts, not of the last line read.
    @Test
    void clientNoiseKeepsItsOwnBootFlagAndTime() {
        String msg = "[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                + " for invalid dist DEDICATED_SERVER";
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine(msg, true, 1_000L);
        analyzer.processLine("[12:30:00] [Server thread/INFO]: Done", false, 9_000L);
        JsonObject row = analyzer.toJsonArray().get(0).getAsJsonObject();
        assertEquals("client_noise", row.get("mod_id").getAsString());
        assertEquals(1_000L, row.get("last_seen_epoch").getAsLong());
        assertTrue(row.get("boot_only").getAsBoolean());
    }

    @Test
    void fullModsInBrief() {
        JsonObject staging = ValidatePocTest.baseStagingPublic();
        JsonObject optional = staging.getAsJsonObject("optional");
        JsonArray mods = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", "create");
        a.addProperty("version", "6.0.8");
        JsonObject b = new JsonObject();
        b.addProperty("id", "ae2");
        b.addProperty("version", "19.2.0");
        mods.add(a);
        mods.add(b);
        optional.add("mods", mods);
        String brief = ReportPipeline.writeBrief(ReportPipeline.buildFacts(staging, limits()));
        assertTrue(brief.contains("MODS"));
        assertTrue(brief.contains("create  6.0.8"));
        assertTrue(brief.contains("ae2  19.2.0"));
    }

    @Test
    void reportsDirAbsolute() throws Exception {
        Path tmp = Files.createTempDirectory("wt-reports");
        Path serverDir = tmp.resolve("server");
        Files.createDirectories(serverDir);
        JsonObject sp = ReportEngine.buildSourcePaths(
                ReportConfig.builder().serverDir(serverDir.toString()).lookbackHours(24).build(),
                tmp.resolve("reports"));
        assertTrue(sp.get("reports_dir").getAsString().contains("watchtower"));
        assertTrue(sp.get("reports_dir").getAsString().contains("server"));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
    @Test
    void lineEpochBecomesTheRowsLastSeenAndKeepsTheNewest() {
        String line = "[main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file "
                + "META-INF/accesstransformer.cfg provided by mod pride does not exist!";
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine(line, false, 2_000L);
        analyzer.processLine(line, false, 1_000L);
        JsonArray arr = analyzer.toJsonArray();
        assertEquals(1, arr.size());
        assertEquals(2_000L, arr.get(0).getAsJsonObject().get("last_seen_epoch").getAsLong());
    }

    @Test
    void noEpochMeansNoLastSeenField() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer();
        analyzer.processLine("[main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access "
                + "transformer file META-INF/accesstransformer.cfg provided by mod pride does not exist!");
        assertFalse(analyzer.toJsonArray().get(0).getAsJsonObject().has("last_seen_epoch"));
    }
}
