package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R66 final fix 2b: only an allowlist of facts may fill a crash rule summary that reaches the crash row. */
class CrashSummarySafeFactsTest {

    @TempDir
    Path root;

    private static final String ID = "crash.example.safe";

    /** One crash rule whose summary is {@code summary}, run on facts that carry every placeholder it uses. */
    private JsonObject rowFor(String summary) throws IOException {
        return rowFor(summary, null);
    }

    private JsonObject rowFor(String summary, FactCatalogue declared) throws IOException {
        String y = "id: " + ID + "\nshows_on: crashes\npriority: 50\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "when: { fact: crash.file, present: true }\nresult: { confidence: high }\n"
                + "text: { summary: \"" + summary + "\" }\n";
        Path p = root.resolve("rules").resolve(ID.replace('.', '/') + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, y, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        Rulebook b = new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead(),
                "", "", Map.of(), Map.of(), Map.of(), Map.of(), null, declared);
        Facts facts = Facts.builder(FactCatalogue.builtin())
                .put("crash.file", "crash-x.txt").put("crash.quote", "secret words")
                .put("crash.ticking.player_name", "Hana_Sky").put("crash.primary_mod_id", "create")
                .put("crash.watchdog_tick_ms", 60000)
                .scope(new ServerScope("1.21.1", "neoforge")).build();
        RunResult run = RuleRunner.run(b, facts, new RunLimits(java.time.Duration.ofMillis(100),
                java.time.Duration.ofSeconds(5), 262_144), () -> 0L);
        JsonObject row = new JsonObject();
        row.addProperty("rule_id", ID);
        new RuleFindingsSink().toCrashes(run.findings(), new CrashRows(row, Set.of()));
        return row;
    }

    @Test
    void rawCrashQuoteGivesNoSummary() throws Exception {
        assertFalse(rowFor("It said {crash.quote}.").has("rule_summary"));
    }

    @Test
    void tickingNameAndPrimaryModAreAllowed() throws Exception {
        assertEquals("Player Hana_Sky in create.",
                rowFor("Player {crash.ticking.player_name} in {crash.primary_mod_id}.").get("rule_summary").getAsString());
    }

    @Test
    void aNumericFactIsAllowed() throws Exception {
        assertTrue(rowFor("A tick took {crash.watchdog_tick_ms} ms.").has("rule_summary"));
    }

    @Test
    void anUnlistedFactBlocksTheWholeSentence() throws Exception {
        assertFalse(rowFor("In {crash.primary_mod_id}: {crash.summary}").has("rule_summary"));
    }

    @Test
    void aBundleThatRetypesTheQuoteAsANumberStillGivesNoSummary() throws Exception {
        java.util.List<FactCatalogue.FactDef> defs = new java.util.ArrayList<>();
        for (FactCatalogue.FactDef d : FactCatalogue.builtin().all()) {
            defs.add("crash.quote".equals(d.name())
                    ? new FactCatalogue.FactDef(d.name(), FactType.NUMBER, d.unit(), d.drComputable(), d.planned())
                    : d);
        }
        assertFalse(rowFor("It said {crash.quote}.", FactCatalogue.of(defs)).has("rule_summary"));
    }

    @Test
    void noBuiltInCrashRuleLosesItsSentence() {
        Rulebook b = RulebookService.builtinBook();
        List<String> lost = b.rules().stream()
                .filter(r -> "crashes".equals(r.showsOn()) && RuleRunner.summaryReadsRawText(r, b))
                .map(Rule::id).toList();
        assertEquals(List.of(), lost);
    }
}
