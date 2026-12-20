package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportForensicsFrozen;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15b task 12: the three forensics report rows are decided by the built-in rules {@code issue.mod.corrupt-jar},
 * {@code issue.config.corrupt} and {@code issue.mod.index-stale} (spec 5.3), the same as the old Java conditions
 * ({@link ReportForensicsFrozen}) at every grid point, never from the fallback. The collector still writes one row per
 * hit (ruling D24) with the Java-built sentences, byte for byte.
 */
class ReportForensicsRulesTest {

    private static final Set<String> IDS = new LinkedHashSet<>(List.of(ModForensicsCollector.CORRUPT_JAR_ID,
            ModForensicsCollector.CONFIG_CORRUPT_ID, ModForensicsCollector.INDEX_STALE_ID));
    private static final ServerScope SCOPE = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");

    /** Records every ask and answers "no row", so a row from it can never pass for the rule's. */
    private static final class Sentinel implements ReportIssueFallback {
        final List<String> asked = new ArrayList<>();

        @Override
        public AdviceDecision answer(String ruleId, Facts bag) {
            asked.add(ruleId);
            return AdviceDecision.none();
        }
    }

    // ------------------------------------------------------------------ the grid

    /** null means the fact is absent. */
    private static final Object[] COUNTS = {null, 0, 0.99, 1, 1.01, 2, 7};
    private static final Object[] FLAGS = {null, true, false};

    private static List<Facts> grid() {
        List<Facts> out = new ArrayList<>();
        for (Object jars : COUNTS) {
            for (Object configs : COUNTS) {
                for (Object stale : FLAGS) {
                    for (Object crash : FLAGS) {
                        Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(SCOPE);
                        put(b, ModForensicsCollector.FACT_CORRUPT_JAR_COUNT, jars);
                        put(b, ModForensicsCollector.FACT_CORRUPT_CONFIG_COUNT, configs);
                        put(b, ModForensicsCollector.FACT_INDEX_STALE, stale);
                        put(b, ModForensicsCollector.FACT_RUNTIME_CRASH_ACTIVE, crash);
                        out.add(b.build());
                    }
                }
            }
        }
        return out;
    }

    private static void put(Facts.Builder b, String name, Object value) {
        if (value != null) {
            b.put(name, value);
        }
    }

    private static Map<String, AdviceDecision> builtin(Facts bag, ReportIssueFallback fallback) {
        return ReportIssueRules.decideAll(RulebookService.builtin(), bag, IDS, fallback, null);
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        for (Facts bag : grid()) {
            Map<String, AdviceDecision> got = builtin(bag, new Sentinel());
            for (String id : IDS) {
                String want = ReportForensicsFrozen.INSTANCE.answer(id, bag).severity();
                assertEquals(want, got.get(id).severity(), id + " at " + describe(bag));
                points++;
            }
        }
        assertEquals(7 * 7 * 3 * 3 * 3, points);
    }

    @Test
    void notFromFallback() {
        for (Facts bag : grid()) {
            Sentinel sentinel = new Sentinel();
            Map<String, AdviceDecision> got = builtin(bag, sentinel);
            for (String id : IDS) {
                assertFalse(got.get(id).fromFallback(), id + " came from the fallback at " + describe(bag));
            }
            assertEquals(List.of(), sentinel.asked, "the fallback was asked at " + describe(bag));
        }
    }

    private static String describe(Facts bag) {
        StringBuilder sb = new StringBuilder("{");
        for (String n : ModForensicsCollector.REPORT_FACT_NAMES) {
            sb.append(n.substring("report.forensics.".length())).append('=')
                    .append(bag.get(n).map(String::valueOf).orElse("absent")).append(' ');
        }
        return sb.append('}').toString();
    }

    /**
     * Ruling D34: {@code REPORT_FACT_NAMES} is what {@code FactSupplyTest} counts as produced, so it must be exactly
     * the facts the collector puts in its bag: every name is put on some input, and nothing else is put.
     */
    @Test
    void reportFactNamesAreWhatTheBagHolds() {
        Set<String> put = new LinkedHashSet<>();
        for (boolean flag : new boolean[] {false, true}) {
            for (int n : new int[] {0, 2}) {
                Facts bag = ModForensicsCollector.reportBag(n, n, flag, flag, SCOPE);
                put.addAll(bag.own());
                assertEquals((double) n, ((Number) bag.get(ModForensicsCollector.FACT_CORRUPT_JAR_COUNT)
                        .orElseThrow()).doubleValue());
                assertEquals(flag, bag.get(ModForensicsCollector.FACT_INDEX_STALE).orElseThrow());
                assertEquals(SCOPE, bag.scope());
            }
        }
        assertEquals(ModForensicsCollector.REPORT_FACT_NAMES, put);
        for (String name : ModForensicsCollector.REPORT_FACT_NAMES) {
            assertTrue(name.startsWith("report.forensics."), name);
            assertTrue(FactCatalogue.builtin().get(name).isPresent(), "facts.json lacks " + name);
        }
    }

    // ------------------------------------------------------------------ the rows

    private static final ReportConfig ON = ReportConfig.builder().modForensicsScan(true).build();

    private static ModForensicsCollector.DiskFindings disk(List<CorruptedJarScanner.Hit> jars,
                                                           List<ConfigHealthScanner.Issue> configs,
                                                           boolean indexStale) {
        JarClassIndex.BuildStats stats = new JarClassIndex.BuildStats("2026-11-12T10:00:00Z", 3, 30, false);
        return new ModForensicsCollector.DiskFindings(jars, configs, true, stats, false, indexStale, false, null);
    }

    private static final List<CorruptedJarScanner.Hit> TWO_JARS = List.of(
            new CorruptedJarScanner.Hit("broken-mod-1.0.jar", "zip_error", "zip END header not found", "broken-mod",
                    "zip_walk"),
            new CorruptedJarScanner.Hit(null, "empty", "zip file is empty", null, "log_pattern"));
    private static final List<ConfigHealthScanner.Issue> TWO_CONFIGS = List.of(
            new ConfigHealthScanner.Issue("config/a.toml", "empty", "a", "warning"),
            new ConfigHealthScanner.Issue("world/serverconfig/b-server.toml", "parse_error", "b", "warning"));

    private static List<JsonObject> rows(String id, List<JsonObject> rows) {
        return rows.stream().filter(r -> id.equals(r.get("id").getAsString())).toList();
    }

    @Test
    void sentencesByteIdentical() {
        // The bytes the collector wrote at d2f0df3, copied from its string literals.
        List<String> want = List.of(
                "Corrupt mod jar detected: broken-mod-1.0.jar (zip_error). Stop the server, download it again from the mod's page, replace the file in mods/, and keep the old copy until the server starts.",
                "Corrupt mod jar detected (empty). Stop the server, download it again from the mod's page, replace the file in mods/, and keep the old copy until the server starts.",
                "Config issue config/a.toml (empty). Stop the server and copy the file somewhere safe. Then fix it, or delete it so the mod makes a new one. WatchTower will not touch the file.",
                "Config issue world/serverconfig/b-server.toml (parse_error). Stop the server and copy the file somewhere safe. Then fix it, or delete it so the mod makes a new one. WatchTower will not touch the file.",
                "WatchTower's list of mod classes is older than your mods folder, so class-name lookups may miss new mods. Nothing is wrong with the server.");
        List<JsonObject> rows = ModForensicsCollector.apply(new JsonObject(), ON, disk(TWO_JARS, TWO_CONFIGS, true),
                null, false);
        assertEquals(want, rows.stream().map(r -> r.get("message").getAsString()).toList());
        Rulebook book = RulebookService.builtinBook();
        assertEquals("Corrupt mod jar detected: {path} ({reason}). Stop the server, download it again from the mod's page, replace the file in mods/, and keep the old copy until the server starts.",
                book.text().get("text.issue.forensics_corrupt_jar_path"));
        assertEquals("Corrupt mod jar detected ({reason}). Stop the server, download it again from the mod's page, replace the file in mods/, and keep the old copy until the server starts.",
                book.text().get("text.issue.forensics_corrupt_jar"));
        assertEquals("WatchTower's list of mod classes is older than your mods folder, so class-name lookups may miss new mods. Nothing is wrong with the server.",
                book.text().get("text.issue.forensics_index_stale"));
    }

    @Test
    void oneRowPerHitKept() {
        List<JsonObject> quiet = ModForensicsCollector.apply(new JsonObject(), ON, disk(TWO_JARS, TWO_CONFIGS, true),
                null, false);
        assertEquals(2, rows(ModForensicsCollector.CORRUPT_JAR_ID, quiet).size());
        assertEquals(2, rows(ModForensicsCollector.CONFIG_CORRUPT_ID, quiet).size());
        assertEquals(1, rows(ModForensicsCollector.INDEX_STALE_ID, quiet).size());
        assertEquals(5, quiet.size());
        for (JsonObject r : quiet) {
            String want = ModForensicsCollector.INDEX_STALE_ID.equals(r.get("id").getAsString()) ? "info" : "warning";
            assertEquals(want, r.get("severity").getAsString(), r.toString());
        }
        List<JsonObject> crashing = ModForensicsCollector.apply(new JsonObject(), ON,
                disk(TWO_JARS, TWO_CONFIGS, false), null, true);
        assertEquals(4, crashing.size());
        assertTrue(crashing.stream().allMatch(r -> "info".equals(r.get("severity").getAsString())), crashing.toString());
        assertEquals(List.of(), ModForensicsCollector.apply(new JsonObject(), ON, disk(List.of(), List.of(), false),
                null, false));
    }

    @Test
    void switchedOffRuleRemovesItsRows() {
        Rulebook b = RulebookService.builtinBook();
        RulebookService off = new RulebookService(RulebookSources.merge(b, null,
                new Switches(Map.of(ModForensicsCollector.CORRUPT_JAR_ID, false))));
        List<JsonObject> rows = ModForensicsCollector.apply(new JsonObject(), ON, disk(TWO_JARS, TWO_CONFIGS, true),
                null, false, off, null, SCOPE);
        assertEquals(List.of(), rows(ModForensicsCollector.CORRUPT_JAR_ID, rows), "switched off: no jar row");
        assertEquals(2, rows(ModForensicsCollector.CONFIG_CORRUPT_ID, rows).size());
        assertEquals(1, rows(ModForensicsCollector.INDEX_STALE_ID, rows).size());
    }

    @TempDir
    Path temp;

    /** Two local forensics report rules on the stale index: one says a sentence, one has {@code summary: ""}. */
    private RulebookService localBook() throws Exception {
        String said = """
                id: issue.test.forensics-said
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.forensics.index_stale, equals: true }
                result: { severity: info, window: report }
                text: { title: Said, summary: A forensics row from the admin's own rule. }
                """;
        String blank = """
                id: issue.test.forensics-blank
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.forensics.index_stale, equals: true }
                result: { severity: info, window: report }
                text: { title: Blank, summary: "" }
                """;
        Path root = temp.resolve("local");
        Path dir = root.resolve("rules/issue/test");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("forensics-said.yaml"), said, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("forensics-blank.yaml"), blank, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        return new RulebookService(RulebookSources.merge(RulebookService.builtinBook(), local.book(),
                Switches.none()));
    }

    /**
     * A local forensics report rule whose summary is blank fires through the real {@code decideAll}, but a blank
     * sentence is no sentence, so it adds no row (as {@code DrCrashLoopAnalyzer} and {@code Rulebook.md}). The rule
     * with a sentence still adds its row.
     */
    @Test
    void localRowWithBlankSummaryIsDropped() throws Exception {
        RulebookService service = localBook();
        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(service,
                ModForensicsCollector.reportBag(0, 0, true, false, SCOPE),
                Set.of("issue.test.forensics-blank"), null, null);
        assertEquals("info", decided.get("issue.test.forensics-blank").severity(), decided.toString());
        assertEquals("", decided.get("issue.test.forensics-blank").data().get("summary"), decided.toString());
        List<JsonObject> rows = ModForensicsCollector.apply(new JsonObject(), ON, disk(List.of(), List.of(), true),
                null, false, service, null, SCOPE);
        assertEquals(1, rows("issue.test.forensics-said", rows).size(), rows.toString());
        assertEquals(List.of(), rows("issue.test.forensics-blank", rows), rows.toString());
    }

    @Test
    void forensicsGoldensEqual() throws Exception {
        Path fixtures = RulebookGoldenRecorder.fixturesRoot();
        int seen = 0;
        for (RulebookGoldenRecorder.GoldenCase c : RulebookGoldenRecorder.loadManifest(fixtures)) {
            if (!c.kind().equals("forensics_jar_log") && !c.kind().equals("forensics_config")) {
                continue;
            }
            JsonObject stored = JsonParser.parseString(Files.readString(
                    RulebookGoldenRecorder.expectedDir().resolve(c.id() + ".json"), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals(stored.getAsJsonObject("answer"), RulebookGoldenRecorder.produce(fixtures, c), c.id());
            seen++;
        }
        assertEquals(2, seen, "the two forensics goldens");
    }
}
