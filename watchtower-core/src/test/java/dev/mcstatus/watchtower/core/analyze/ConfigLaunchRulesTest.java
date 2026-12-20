package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 T10: each startup-audit row's verdict is decided by an {@code advice.properties.*} rule. The frozen audit
 * ({@code frozenBuild}, today's code plus the F1 sentence) is the reference every rule answer is compared with.
 */
class ConfigLaunchRulesTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static ServerPropertiesReader.Result props(Map<String, String> values) {
        return new ServerPropertiesReader.Result(true, null, values, null);
    }

    private static Map<String, String> one(String key, String value) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static void expect(String ruleId, String verdict, String branch, AdviceDecision d) {
        assertEquals(ruleId, d.ruleId(), d.toString());
        assertEquals(verdict, d.verdict(), d.toString());
        assertEquals(branch, d.data().get("branch"), d.toString());
    }

    private static AdviceDecision decide(String key, String value) {
        return ConfigLaunchAdvisor.decision(props(one(key, value)), key, limits());
    }

    // ---- the ids -----------------------------------------------------------------------------------

    @Test
    void propertiesMissingRowUsesPropertiesId() {
        AdviceDecision d = decide("simulation-distance", "");
        expect("advice.properties.missing", "missing", null, d);
        assertTrue(d.ruleId().startsWith("advice.properties."), d.ruleId());
        JsonObject row = rowOf(ConfigLaunchAdvisor.build(props(one("simulation-distance", "")), null, NOW),
                "simulation-distance");
        assertEquals("missing", row.get("verdict").getAsString());
        assertEquals("Simulation distance is not set in server.properties.", row.get("detail").getAsString());
    }

    @Test
    void everyRowMeansAnAdvicePropertiesRuleAndNoLaunchRuleShips() throws Exception {
        String[][] cases = {
                {"view-distance", "8", "advice.properties.fine-in-band"},
                {"view-distance", "5", "advice.properties.fine-below-band"},
                {"view-distance", "2", "advice.properties.consider-raising"},
                {"view-distance", "16", "advice.properties.consider-lowering"},
                {"simulation-distance", "9", "advice.properties.fine-above-band"},
                {"simulation-distance", "10", "advice.properties.fine-above-band"},
                {"simulation-distance", "11", "advice.properties.consider-lowering"},
                {"max-tick-time", "-1", "advice.properties.fine-disabled"},
                {"max-tick-time", "60000", "advice.properties.fine-in-band"},
                {"max-tick-time", "5000", "advice.properties.consider-raising"},
                {"max-tick-time", "0", "advice.properties.odd-value"},
                {"network-compression-threshold", "0", "advice.properties.consider-raising"},
                {"network-compression-threshold", "256", "advice.properties.fine-in-band"},
                {"network-compression-threshold", "30", "advice.properties.fine-other"},
                {"network-compression-threshold", "2000", "advice.properties.consider-lowering"},
                {"sync-chunk-writes", "true", "advice.properties.fine-in-band"},
                {"sync-chunk-writes", "false", "advice.properties.fine-other"},
                {"sync-chunk-writes", "maybe", "advice.properties.unparsable"},
                {"entity-broadcast-range-percentage", "150", "advice.properties.consider-lowering"},
                {"entity-broadcast-range-percentage", "70", "advice.properties.fine-in-band"},
                {"entity-broadcast-range-percentage", "20", "advice.properties.fine-other"},
                {"entity-broadcast-range-percentage", "", "advice.properties.unparsable"},
                {"view-distance", "abc", "advice.properties.unparsable"},
                {"view-distance", "", "advice.properties.missing"},
        };
        Set<String> seen = new TreeSet<>();
        for (String[] c : cases) {
            AdviceDecision d = decide(c[0], c[1]);
            assertEquals(c[2], d.ruleId(), c[0] + "=" + c[1] + " " + d);
            seen.add(d.ruleId());
        }
        assertEquals(10, seen.size(), "every shipped properties rule is reached: " + seen);
        Path rules = repoFile("rulebook/rules/advice/properties");
        try (var files = Files.list(rules)) {
            assertEquals(14, files.filter(f -> f.toString().endsWith(".yaml")).count());
        }
        assertFalse(Files.exists(rules.resolveSibling("launch")), "no advice.launch.* rule ships (Q3)");
        String ids = Files.readString(repoFile("rulebook/shipped-ids.txt"), StandardCharsets.UTF_8);
        assertFalse(ids.contains("advice.launch."), "no advice.launch.* id is shipped");
    }

    @Test
    void theBandsComeFromTheLimits() {
        // A view-distance of 11 asks for lowering today. With the band and the line moved to 12 it is in the band.
        Map<String, Object> nums = new LinkedHashMap<>(RulebookService.builtinBook().limits());
        nums.put("limit.properties.view_distance.fine_max", 12);
        nums.put("limit.properties.view_distance.lower_above", 12);
        Rulebook b = RulebookService.builtinBook();
        LimitResolver moved = LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
        ServerPropertiesReader.Result p = props(one("view-distance", "11"));
        assertEquals("consider_lowering", rowOf(ConfigLaunchAdvisor.build(p, null, NOW), "view-distance")
                .get("verdict").getAsString());
        JsonObject row = rowOf(ConfigLaunchAdvisor.build(p, null, NOW, moved), "view-distance");
        assertEquals("fine", row.get("verdict").getAsString());
        assertEquals("View distance 11 is in the usual range for modded dedicated servers.",
                row.get("detail").getAsString());
        JsonObject above = rowOf(ConfigLaunchAdvisor.build(props(one("view-distance", "13")), null, NOW, moved),
                "view-distance");
        assertEquals("13 is above the usual 6–12 range for modded dedicated servers. "
                + "Higher view-distance loads more chunks per player — often the first place modded servers cut lag.",
                above.get("detail").getAsString());
    }

    // ---- facts -------------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBags() {
        Set<String> keys = new TreeSet<>();
        for (Facts bag : new Facts[]{
                ConfigLaunchAdvisor.rowBag(props(one("view-distance", "8")), "view-distance"),
                ConfigLaunchAdvisor.rowBag(props(one("sync-chunk-writes", "true")), "sync-chunk-writes")}) {
            for (String n : FactCatalogue.builtin().names()) {
                if (bag.get(n).isPresent()) {
                    keys.add(n);
                }
            }
        }
        assertEquals(new TreeSet<>(ConfigLaunchAdvisor.factNames()), keys);
    }

    @Test
    void factsAreLeftOutWhenTheyCannotBeKnown() {
        Facts blank = ConfigLaunchAdvisor.rowBag(props(one("view-distance", "")), "view-distance");
        assertEquals(true, blank.get("properties.row.blank").orElseThrow());
        assertEquals(false, blank.get("properties.row.parse_ok").orElseThrow());
        assertFalse(blank.get("properties.row.value_num").isPresent());
        Facts text = ConfigLaunchAdvisor.rowBag(props(one("view-distance", "abc")), "view-distance");
        assertEquals(false, text.get("properties.row.blank").orElseThrow());
        assertEquals(false, text.get("properties.row.parse_ok").orElseThrow());
        assertFalse(text.get("properties.row.value_num").isPresent());
        Facts ok = ConfigLaunchAdvisor.rowBag(props(one("view-distance", " 7 ")), "view-distance");
        assertEquals(7.0, ((Number) ok.get("properties.row.value_num").orElseThrow()).doubleValue());
        assertFalse(ok.get("properties.row.value_bool").isPresent());
    }

    // ---- odd answers from a winning rule fall back to the frozen answer ----------------------------

    private static Path repoFile(String rel) {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path root : new Path[]{cwd, cwd.resolve(".."), cwd.resolve("../..")}) {
            Path p = root.resolve(rel).normalize();
            if (Files.exists(p)) {
                return p;
            }
        }
        throw new IllegalStateException("not found: " + rel);
    }

    private static void installLocalRule(Path dir, String resultLine) throws Exception {
        // The startup-audit rows live in the properties.audit family; without it the local rule never takes part.
        resultLine = resultLine.contains("data: {")
                ? resultLine.replace("data: {", "data: { family: properties.audit,")
                : resultLine + ", data: { family: properties.audit }";
        Path f = dir.resolve("rules/advice/properties/odd-local.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.properties.odd-local\nshows_on: advice\npriority: 950\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: properties.row.key, present: true }\n"
                + "result: { severity: info" + resultLine + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private void oddFallsBack(Path dir, String resultLine, Map<String, String> values) throws Exception {
        installLocalRule(dir, resultLine);
        ServerPropertiesReader.Result p = props(values);
        // The only installed rule is the odd local one, so it answers every row.
        for (String key : values.keySet()) {
            assertEquals("advice.properties.odd-local", ConfigLaunchAdvisor.decision(p, key, limits()).ruleId(),
                    "the odd rule must be the one that answers " + key);
        }
        JsonObject frozen = ConfigLaunchAdvisor.frozenBuild(p, null, NOW);
        assertEquals(frozen, ConfigLaunchAdvisor.build(p, null, NOW, limits()));
    }

    private static Map<String, String> allKeys() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("view-distance", "9");
        m.put("simulation-distance", "9");
        m.put("max-tick-time", "5000");
        m.put("network-compression-threshold", "256");
        m.put("sync-chunk-writes", "true");
        m.put("entity-broadcast-range-percentage", "70");
        return m;
    }

    @Test
    void blankVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: \"\"", allKeys());
    }

    @Test
    void unknownVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: bogus", allKeys());
    }

    @Test
    void missingVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, "", allKeys());
    }

    @Test
    void fineWithAnUnknownBranchFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: fine, data: { branch: nonsense }", allKeys());
    }

    @Test
    void fineWithoutABranchFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: fine", allKeys());
    }

    @Test
    void missingOnARowThatHoldsAValueFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: missing", allKeys());
    }

    @Test
    void unparsableOnARowThatReadsFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: unknown, data: { branch: unparsable }", allKeys());
    }

    @Test
    void anAnswerForAValueThatCannotBeReadFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("view-distance", "abc");
        bad.put("simulation-distance", "");
        bad.put("max-tick-time", "x");
        bad.put("network-compression-threshold", "");
        bad.put("sync-chunk-writes", "maybe");
        bad.put("entity-broadcast-range-percentage", "");
        oddFallsBack(dir, ", verdict: fine, data: { branch: in_band }", bad);
    }

    @Test
    void missingOnTheEntityRowFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        // The entity row has no missing sentence, so a local rule that says missing cannot be shown.
        Map<String, String> m = new LinkedHashMap<>();
        m.put("entity-broadcast-range-percentage", "");
        installLocalRule(dir, ", verdict: missing");
        ServerPropertiesReader.Result p = props(m);
        assertEquals("advice.properties.odd-local",
                ConfigLaunchAdvisor.decision(p, "entity-broadcast-range-percentage", limits()).ruleId());
        assertEquals(ConfigLaunchAdvisor.frozenBuild(p, null, NOW), ConfigLaunchAdvisor.build(p, null, NOW, limits()));
    }

    // ---- the rules follow the frozen audit ---------------------------------------------------------

    private static JsonObject rowOf(JsonObject audit, String key) {
        JsonArray rows = audit.getAsJsonArray("properties");
        for (int i = 0; i < rows.size(); i++) {
            if (key.equals(rows.get(i).getAsJsonObject().get("key").getAsString())) {
                return rows.get(i).getAsJsonObject();
            }
        }
        throw new AssertionError("missing key " + key);
    }

    private static final String[] VIEW_VALUES = {null, "", "abc", " 7 ", "-1", "0", "1", "3", "4", "5", "6", "8", "10",
            "11", "16", "1.5"};
    private static final String[] SIM_VALUES = {null, "", "x", "-2", "3", "4", "8", "9", "10", "11", "30"};
    private static final String[] TICK_VALUES = {null, "", "x", "-2", "-1", "0", "1", "59999", "60000", "60001",
            "100000"};
    private static final String[] COMPRESSION_VALUES = {null, "", "x", "-1", "0", "1", "63", "64", "256", "512", "513",
            "1024", "1025", "5000"};
    private static final String[] SYNC_VALUES = {null, "", "maybe", "true", "false", "TRUE", "Yes", "no", "on", "off"};
    private static final String[] ENTITY_VALUES = {null, "", "x", "-5", "0", "49", "50", "100", "101", "400"};

    private static void put(Map<String, String> m, String key, String value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    private static void compare(Map<String, String> values, LimitResolver l, String where) {
        ServerPropertiesReader.Result p = props(values);
        JsonObject frozen = ConfigLaunchAdvisor.frozenBuild(p, null, NOW);
        JsonObject now = ConfigLaunchAdvisor.build(p, null, NOW, l);
        assertEquals(frozen.toString(), now.toString(), where);
        for (String key : values.keySet()) {
            assertFalse(ConfigLaunchAdvisor.decision(p, key, l).fromFallback(), where + " " + key);
        }
    }

    @Test
    void everyKeyAndValueFollowsTheFrozenAudit() {
        LimitResolver l = limits();
        int n = 0;
        String[] keys = {"view-distance", "simulation-distance", "max-tick-time", "network-compression-threshold",
                "sync-chunk-writes", "entity-broadcast-range-percentage"};
        String[][] values = {VIEW_VALUES, SIM_VALUES, TICK_VALUES, COMPRESSION_VALUES, SYNC_VALUES, ENTITY_VALUES};
        Map<String, String> fine = allFine();
        for (int k = 0; k < keys.length; k++) {
            for (String v : values[k]) {
                Map<String, String> m = new LinkedHashMap<>(fine);
                m.remove(keys[k]);
                put(m, keys[k], v);
                compare(m, l, keys[k] + "=" + v);
                n++;
            }
        }
        assertTrue(n > 60, "sweep ran " + n);
    }

    private static Map<String, String> allFine() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("view-distance", "8");
        m.put("simulation-distance", "6");
        m.put("max-tick-time", "60000");
        m.put("network-compression-threshold", "256");
        m.put("sync-chunk-writes", "false");
        m.put("entity-broadcast-range-percentage", "100");
        return m;
    }

    @Test
    void rowsTogetherFollowTheFrozenAudit() {
        LimitResolver l = limits();
        String[] view = {null, "", "abc", "5", "8", "16"};
        String[] sim = {null, "", "9", "10", "3", "11"};
        String[] tick = {null, "x", "-1", "0", "5000", "60000"};
        String[] comp = {null, "x", "0", "30", "256", "2000"};
        String[] sync = {null, "maybe", "true", "false"};
        String[] entity = {null, "x", "20", "70", "150"};
        int n = 0;
        for (String v : view) {
            for (String s : sim) {
                for (String t : tick) {
                    for (String c : comp) {
                        for (String y : sync) {
                            for (String e : entity) {
                                Map<String, String> m = new LinkedHashMap<>();
                                put(m, "view-distance", v);
                                put(m, "simulation-distance", s);
                                put(m, "max-tick-time", t);
                                put(m, "network-compression-threshold", c);
                                put(m, "sync-chunk-writes", y);
                                put(m, "entity-broadcast-range-percentage", e);
                                compare(m, l, m.toString());
                                n++;
                            }
                        }
                    }
                }
            }
        }
        assertTrue(n > 5000, "grid ran " + n);
    }

    @Test
    void theSamplesFollowTheFrozenAudit() throws Exception {
        for (String name : new String[]{"server-properties-default.properties", "server-properties-hot.properties"}) {
            Path dir = Files.createTempDirectory("cl-rules");
            Files.copy(repoFile("samples/fixtures/config-audit/" + name), dir.resolve("server.properties"));
            ServerPropertiesReader.Result p = ServerPropertiesReader.read(dir);
            assertEquals(ConfigLaunchAdvisor.frozenBuild(p, null, NOW).toString(),
                    ConfigLaunchAdvisor.build(p, null, NOW, limits()).toString(), name);
        }
    }
}
