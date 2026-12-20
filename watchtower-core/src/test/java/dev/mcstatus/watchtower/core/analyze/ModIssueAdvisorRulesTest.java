package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15b task 18: mod log advice comes from the {@code advice.mod.*} rules. The frozen recommendation builder stays as
 * the fallback and is the reference the rules are compared with. The shared case table
 * {@code samples/fixtures/mod-intelligence/advisor-cases.json} is recorded from the advisor by {@link #recordCases}
 * (set {@code MODCASES_WRITE=1}); it is never typed by hand.
 */
class ModIssueAdvisorRulesTest {

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Category id to the rule id that must answer it. */
    private static final Map<String, String> RULE_IDS = new LinkedHashMap<>();

    static {
        RULE_IDS.put("recipe_missing_item", "advice.mod.recipe-missing-item");
        RULE_IDS.put("recipe_compat", "advice.mod.recipe-compat");
        RULE_IDS.put("recipe_format", "advice.mod.recipe-format");
        RULE_IDS.put("registry_missing", "advice.mod.registry-missing");
        RULE_IDS.put("loot_parse", "advice.mod.loot-parse");
        RULE_IDS.put("mod_corrupt", "advice.mod.corrupt");
        RULE_IDS.put("mod_version_mismatch", "advice.mod.version-mismatch");
        RULE_IDS.put("mod_load_failed", "advice.mod.load-failed");
        RULE_IDS.put("engine_packaging", "advice.mod.engine-packaging");
        RULE_IDS.put("kubejs_script", "advice.mod.kubejs-script");
        RULE_IDS.put("create_contraption", "advice.mod.create-contraption");
        RULE_IDS.put("ae2_grid", "advice.mod.ae2-grid");
        RULE_IDS.put("mod_missing_migration", "advice.mod.missing-migration");
        RULE_IDS.put("server_config_corrupt", "advice.mod.server-config-corrupt");
        RULE_IDS.put("logger_error", "advice.mod.logger-error");
    }

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    // ------------------------------------------------------------------ inputs

    private static JsonObject row(String modId, String category, int total, boolean bootOnly) {
        JsonObject cats = new JsonObject();
        cats.addProperty(category, total);
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", modId);
        row.addProperty("total", total);
        row.add("by_category", cats);
        row.addProperty("sample_line", "[Server thread/ERROR] sample line for " + modId);
        if (bootOnly) {
            row.addProperty("boot_only", true);
        }
        return row;
    }

    private static JsonObject optionalWith(JsonObject... rows) {
        JsonArray errors = new JsonArray();
        for (JsonObject r : rows) {
            errors.add(r);
        }
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", errors);
        return optional;
    }

    private static JsonObject crash(String kind, String exception) {
        JsonObject c = new JsonObject();
        c.addProperty("failure_kind", kind);
        c.addProperty("exception", exception);
        return c;
    }

    private static JsonObject withCrashes(JsonObject optional, JsonObject... crashes) {
        JsonArray arr = new JsonArray();
        for (JsonObject c : crashes) {
            arr.add(c);
        }
        optional.add("crash_summaries", arr);
        return optional;
    }

    private record Case(String name, JsonObject optional, JsonObject meta) {
    }

    private static List<Case> cases() {
        java.util.ArrayList<Case> out = new java.util.ArrayList<>();
        for (String cat : RULE_IDS.keySet()) {
            out.add(new Case("category-" + cat, optionalWith(row("examplemod", cat, 7, false)), null));
        }
        out.add(new Case("boot-only-corrupt", optionalWith(row("bootmod", "mod_corrupt", 3, true)), null));
        out.add(new Case("boot-only-with-priority-crash",
                withCrashes(optionalWith(row("bootmod", "recipe_missing_item", 3, true),
                                row("livemod", "mod_load_failed", 9, false)),
                        crash("mod_runtime", "java.lang.IllegalStateException: boom")), null));
        out.add(new Case("two-mods-ranked",
                optionalWith(row("quietmod", "logger_error", 2, false), row("loudmod", "ae2_grid", 40, false)), null));
        out.add(new Case("big-count", optionalWith(row("noisymod", "kubejs_script", 1234, false)), null));
        out.add(new Case("engine-missing-from-crash",
                withCrashes(new JsonObject(), crash("startup", "java.lang.NoClassDefFoundError: "
                        + "dev.mcstatus.watchtower.core.report.ReportEngine")), null));
        JsonObject mismatch = new JsonObject();
        mismatch.addProperty("engine_version", "4.0.1");
        out.add(new Case("engine-missing-old-engine",
                withCrashes(new JsonObject(), crash("startup", "java.lang.NoClassDefFoundError: "
                        + "dev.mcstatus.watchtower.core.report.ReportEngine")), mismatch));
        return out;
    }

    private static JsonObject answer(Case c) {
        ModIssueAdvisor.AdvisorResult r = ModIssueAdvisor.analyze(c.optional().deepCopy(),
                c.meta() == null ? null : c.meta().deepCopy(), limits());
        JsonObject o = new JsonObject();
        o.add("recommendations", r.recommendations());
        JsonArray severe = new JsonArray();
        for (ModIssueAdvisor.SevereModIssue s : r.severeIssues()) {
            JsonObject so = new JsonObject();
            so.addProperty("mod_id", s.modId());
            so.addProperty("message", s.message());
            so.addProperty("category", s.category().id());
            severe.add(so);
        }
        o.add("severe", severe);
        return o;
    }

    private static Path fixture() {
        Path cwd = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (Path p : new Path[] {
                cwd.resolve("samples/fixtures/mod-intelligence/advisor-cases.json"),
                cwd.resolve("../samples/fixtures/mod-intelligence/advisor-cases.json")}) {
            if (Files.isDirectory(p.getParent())) {
                return p.normalize();
            }
        }
        throw new IllegalStateException("samples/fixtures/mod-intelligence not found from " + cwd);
    }

    // ------------------------------------------------------------------ recording

    /** Writes the shared case table from today's advisor. Only with MODCASES_WRITE=1, never in a normal run. */
    @Test
    void recordCases() throws IOException {
        Assumptions.assumeTrue("1".equals(System.getenv("MODCASES_WRITE")), "set MODCASES_WRITE=1 to record");
        JsonArray all = new JsonArray();
        for (Case c : cases()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", c.name());
            entry.add("optional", c.optional());
            if (c.meta() != null) {
                entry.add("meta", c.meta());
            }
            entry.add("expected", answer(c));
            all.add(entry);
        }
        JsonObject root = new JsonObject();
        root.addProperty("note", "Recorded from ModIssueAdvisor by ModIssueAdvisorRulesTest.recordCases. "
                + "Do not edit by hand.");
        root.add("cases", all);
        Files.writeString(fixture(), PRETTY.toJson(root) + "\n", StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void noRelatedModsOnModIssues() {
        JsonObject cats = new JsonObject();
        cats.addProperty("recipe_compat", 5);
        cats.addProperty("recipe_missing_item", 4);
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "examplemod");
        row.addProperty("total", 9);
        row.add("by_category", cats);
        row.addProperty("sample_line", "[Server thread/ERROR] sample line for examplemod");
        JsonObject byRule = ModIssueAdvisor.recommendation(
                "examplemod", ModErrorCategory.RECIPE_COMPAT, 9, cats, row, limits());
        JsonObject frozen = ModIssueAdvisor.frozenRecommendation(
                "examplemod", ModErrorCategory.RECIPE_COMPAT, 9, cats, row, limits());
        assertFalse(byRule.has("related_mods"));
        assertFalse(frozen.has("related_mods"));
    }

    @Test
    void sharedCases() throws IOException {
        JsonObject root = JsonParser.parseString(Files.readString(fixture(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray all = root.getAsJsonArray("cases");
        assertEquals(cases().size(), all.size(), "the table holds every case");
        int i = 0;
        for (var el : all) {
            JsonObject entry = el.getAsJsonObject();
            Case c = new Case(entry.get("name").getAsString(), entry.getAsJsonObject("optional"),
                    entry.has("meta") ? entry.getAsJsonObject("meta") : null);
            assertEquals(cases().get(i++).name(), c.name());
            assertEquals(entry.getAsJsonObject("expected").toString(), answer(c).toString(), c.name());
        }
    }

    @Test
    void matchesFrozenOnEveryCategory() {
        for (ModErrorCategory cat : ModErrorCategory.values()) {
            for (boolean boot : new boolean[] {false, true}) {
                for (int total : new int[] {1, 7, 1234}) {
                    JsonObject row = row("examplemod", cat.id(), total, boot);
                    JsonObject cats = row.getAsJsonObject("by_category");
                    JsonObject byRule = ModIssueAdvisor.recommendation("examplemod", cat, total, cats, row, limits());
                    JsonObject frozen = ModIssueAdvisor.frozenRecommendation("examplemod", cat, total, cats, row,
                            limits());
                    assertEquals(frozen.toString(), byRule.toString(), cat.id() + " boot=" + boot + " total=" + total);
                }
            }
        }
    }

    @Test
    void notFromFallback() {
        for (ModErrorCategory cat : ModErrorCategory.values()) {
            if (cat == ModErrorCategory.CLIENT_ON_SERVER) {
                continue; // advice.mod.client-on-server is retired; issue.known.client-on-server replaces it
            }
            AdviceDecision d = ModIssueAdvisor.decisionFor("examplemod", cat, 7, false, false, limits());
            assertFalse(d.fromFallback(), cat.id() + " was answered by the frozen fallback");
            assertEquals(RULE_IDS.get(cat.id()), d.ruleId(), cat.id());
        }
        AdviceDecision engine = ModIssueAdvisor.engineMissingDecision(limits());
        assertFalse(engine.fromFallback(), "engine-missing was answered by the frozen fallback");
        assertEquals("advice.mod.engine-missing", engine.ruleId());
    }

    @Test
    void sixteenRulesShip() {
        Rulebook book = RulebookService.builtinBook();
        long mod = book.rules().stream().filter(r -> r.id().startsWith("advice.mod.")).count();
        assertEquals(16, mod);
    }

    @Test
    void lowStaysLow() {
        JsonObject row = row("noisemod", "logger_error", 4, false);
        JsonObject rec = ModIssueAdvisor.recommendation("noisemod", ModErrorCategory.LOGGER_ERROR, 4,
                row.getAsJsonObject("by_category"), row, limits());
        assertEquals("low", rec.get("severity").getAsString());
        assertEquals("low", rec.get("worry_level").getAsString());
        assertFalse(ModIssueAdvisor.decisionFor("noisemod", ModErrorCategory.LOGGER_ERROR, 4, false, false,
                limits()).fromFallback());
    }

    @Test
    void warnMapsBackToWarning() {
        AdviceDecision d = ModIssueAdvisor.decisionFor("badmod", ModErrorCategory.MOD_CORRUPT, 3, false, false,
                limits());
        assertFalse(d.fromFallback());
        assertEquals("warn", d.data().get("severity"), "the advice seam writes the advice word");
        JsonObject row = row("badmod", "mod_corrupt", 3, false);
        JsonObject rec = ModIssueAdvisor.recommendation("badmod", ModErrorCategory.MOD_CORRUPT, 3,
                row.getAsJsonObject("by_category"), row, limits());
        assertEquals("warning", rec.get("severity").getAsString());
    }

    @Test
    void aLocalRuleChangesTheAnswer() throws IOException {
        Path root = Files.createTempDirectory(temp, "book");
        Path p = root.resolve("rules/advice/mod/corrupt-update.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, String.join("\n",
                "id: advice.mod.corrupt-update",
                "shows_on: advice",
                "priority: 1000",
                "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }",
                "when: { fact: mod.error_category, equals: mod_corrupt }",
                "result:",
                "  verdict: needs_attention",
                "  severity: warning",
                "  data: { family: mod, action: update, action_detail: text.dradvice.action_format,"
                        + " why: text.dradvice.log_why_corrupt, fix: text.dradvice.log_step_match, worry_level: action,"
                        + " action_needed: true }",
                "text: { title: Local, summary: Local }",
                "") , StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead())));
        JsonObject row = row("badmod", "mod_corrupt", 3, false);
        JsonObject rec = ModIssueAdvisor.recommendation("badmod", ModErrorCategory.MOD_CORRUPT, 3,
                row.getAsJsonObject("by_category"), row, limits());
        assertEquals("update", rec.get("action").getAsString(), "the rule says update, today's Java says remove");
        assertEquals("Update badmod to a build for your Minecraft/NeoForge version. If the file comes from a datapack or a KubeJS script, fix that file instead. Back up the file before you change it.",
                rec.get("action_detail").getAsString());
    }

    @Test
    void sentencesByteIdentical() {
        // the D22 twins keep their words: the viewer reads them
        assertEquals("Recipes or tags reference items from {mod} that are not registered.",
                RulebookText.template("text.dradvice.why_missing_item"));
        assertEquals("Install or update mod '{mod}', or remove datapacks referencing {mod}:*.",
                RulebookText.template("text.dradvice.fix_missing_item"));
        assertEquals("Integration recipes involve {mod} and {partner}.",
                RulebookText.template("text.dradvice.why_compat"));
        assertEquals("Update both mods to versions tested together.",
                RulebookText.template("text.dradvice.fix_compat"));
        assertEquals("Check mod issue trackers for compat fixes.",
                RulebookText.template("text.dradvice.hint_compat"));
        assertEquals("another mod", RulebookText.template("text.dradvice.partner_other"));
        assertEquals("Review sample lines in latest.log.", RulebookText.template("text.dradvice.fix_default"));
        // the game words, from the Java the rules replace
        assertNotNull(RulebookText.template("text.dradvice.mod_why_missing_item"));
        assertEquals("Read the sample lines under the error in latest.log to see which mod failed.",
                RulebookText.say("text.dradvice.mod_fix_default", RulebookText.values()));
        assertTrue(RulebookText.template("text.dradvice.mod_partner_default").contains("integration mod"));
    }

    @Test
    void factNamesAreExactlyWhatTheBagCarries() {
        Set<String> real = ModIssueAdvisor.bagFor("mod_corrupt", 4, 7, true, true).own();
        assertEquals(real, ModIssueAdvisor.factNames(), "factNames() must list every fact the bag sets, and no other");
        assertFalse(ModIssueAdvisor.factNames().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> ModIssueAdvisor.factNames().add("x.y"));
    }

    // RFC E4: a missing mod's recipes and registry entries are often optional content, and the words say so.
    @Test
    void recipeAndRegistryWordsAreSoft() {
        assertTrue(RulebookText.template("text.dradvice.action_install").contains("Only if you want"));
        assertTrue(RulebookText.template("text.dradvice.mod_fix_registry").contains("ignore this"));
    }
}
