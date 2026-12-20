package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
 * R12 T11: each settings-advice row's verdict is decided by an {@code advice.properties.settings-*} rule. The
 * frozen advisor ({@code frozenAdvise}, today's code) is the reference every rule answer is compared with.
 */
class SettingsAdviceRulesTest {

    private static final ServerPropertiesAdvisor.HostSignals CALM = ServerPropertiesAdvisor.HostSignals.empty();
    private static final ServerPropertiesAdvisor.HostSignals ROOMY = new ServerPropertiesAdvisor.HostSignals(
            20, 40, 35, 0, 64, 2, 25, 20);
    private static final ServerPropertiesAdvisor.HostSignals HOT = new ServerPropertiesAdvisor.HostSignals(
            85, 50, 40, 0, 64, 4, 48, 16);
    private static final ServerPropertiesAdvisor.HostSignals SWAPPY = new ServerPropertiesAdvisor.HostSignals(
            40, 60, 70, 25, 32, 8, 30, 19);
    private static final ServerPropertiesAdvisor.HostSignals CROWDED = new ServerPropertiesAdvisor.HostSignals(
            50, 92, 91, 0, 16, 20, 20, 20);
    private static final ServerPropertiesAdvisor.HostSignals[] HOSTS = {CALM, ROOMY, HOT, SWAPPY, CROWDED};

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject props(Map<String, String> m) {
        JsonObject o = new JsonObject();
        m.forEach(o::addProperty);
        return o;
    }

    private static Map<String, String> one(String key, String value) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(key, value);
        return m;
    }

    private static AdviceDecision decide(String key, String value, ServerPropertiesAdvisor.HostSignals host) {
        return ServerPropertiesAdvisor.decision(props(one(key, value)), host, key, limits());
    }

    private static JsonObject rowOf(JsonArray advice, String key) {
        for (int i = 0; i < advice.size(); i++) {
            if (key.equals(advice.get(i).getAsJsonObject().get("key").getAsString())) {
                return advice.get(i).getAsJsonObject();
            }
        }
        throw new AssertionError("missing key " + key);
    }

    // ---- the two named tests -----------------------------------------------------------------------

    @Test
    void rowOverPlanIsLowering() {
        // A calm host with room for 8 chunks plans a view distance of 8, so 12 is over the plan.
        Map<String, String> m = one("view-distance", "12");
        AdviceDecision d = ServerPropertiesAdvisor.decision(props(m), CALM, "view-distance", limits());
        assertEquals("advice.properties.settings-lowering", d.ruleId(), d.toString());
        assertEquals("consider_lowering", d.verdict());
        assertEquals(true, ServerPropertiesAdvisor.rowBag(props(m), CALM, "view-distance")
                .get("properties.row.over_plan").orElseThrow());
        JsonObject row = rowOf(ServerPropertiesAdvisor.advise(props(m), CALM, limits()), "view-distance");
        assertEquals("consider_lowering", row.get("verdict").getAsString());
        assertEquals("8", row.get("recommended").getAsString());
        // Not over the plan: fine, whatever the number.
        Map<String, String> at = one("view-distance", "8");
        assertEquals("advice.properties.settings-fine",
                ServerPropertiesAdvisor.decision(props(at), CALM, "view-distance", limits()).ruleId());
    }

    @Test
    void simBandStringStays48() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("view-distance", "9");
        m.put("simulation-distance", "9");
        JsonArray advice = ServerPropertiesAdvisor.advise(props(m), CALM, limits());
        assertEquals("4–8", rowOf(advice, "simulation-distance").get("band").getAsString());
        assertEquals("6–10", rowOf(advice, "view-distance").get("band").getAsString());
        assertEquals(ServerPropertiesAdvisor.frozenAdvise(props(m), CALM).toString(), advice.toString());
    }

    @Test
    void theRowsUseSettingsIdsAndNeverAnAuditId() {
        String[][] cases = {
                {"simulation-distance", "2", "advice.properties.settings-raising"},
                {"simulation-distance", "3", "advice.properties.settings-raising"},
                {"simulation-distance", "4", "advice.properties.settings-fine"},
                {"view-distance", "3", "advice.properties.settings-raising"},
                {"sync-chunk-writes", "true", "advice.properties.settings-fine"},
                {"sync-chunk-writes", "false", "advice.properties.settings-fine"},
                {"max-tick-time", "0", "advice.properties.settings-raising"},
                {"max-tick-time", "-1", "advice.properties.settings-fine"},
                {"network-compression-threshold", "0", "advice.properties.settings-raising"},
                {"network-compression-threshold", "2000", "advice.properties.settings-lowering"},
                {"player-idle-timeout", "0", "advice.properties.settings-raising"},
                {"max-chained-neighbor-updates", "500000", "advice.properties.settings-fine"},
                {"max-chained-neighbor-updates", "1000001", "advice.properties.settings-lowering"},
                {"max-chained-neighbor-updates", "-1", "advice.properties.settings-lowering"},
                {"use-native-transport", "false", "advice.properties.settings-raising"},
                {"spawn-protection", "33", "advice.properties.settings-lowering"},
                {"pause-when-empty-seconds", "0", "advice.properties.settings-raising"},
                {"region-file-compression", "lz4", "advice.properties.settings-fine"},
                {"rate-limit", "5", "advice.properties.rate-limit-on"},
                {"rate-limit", "0", "advice.properties.settings-fine"},
        };
        for (String[] c : cases) {
            AdviceDecision d = decide(c[0], c[1], CALM);
            assertEquals(c[2], d.ruleId(), c[0] + "=" + c[1] + " " + d);
            assertEquals("properties.settings", d.data().get("family"));
        }
    }

    // ---- facts -------------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBags() {
        Set<String> keys = new TreeSet<>();
        String[][] rows = {{"view-distance", "12"}, {"sync-chunk-writes", "true"}, {"max-tick-time", "5000"}};
        for (String[] r : rows) {
            Facts bag = ServerPropertiesAdvisor.rowBag(props(one(r[0], r[1])), CALM, r[0]);
            for (String n : FactCatalogue.builtin().names()) {
                if (bag.get(n).isPresent()) {
                    keys.add(n);
                }
            }
        }
        assertEquals(new TreeSet<>(ServerPropertiesAdvisor.factNames()), keys);
    }

    @Test
    void theBandsAreTheSharedProperties() {
        // The compression line and the tick floor are the same limits the startup audit reads.
        Map<String, Object> nums = new LinkedHashMap<>(RulebookService.builtinBook().limits());
        nums.put("limit.properties.compression.lower_above", 2048);
        Rulebook b = RulebookService.builtinBook();
        LimitResolver moved = LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
        JsonObject p = props(one("network-compression-threshold", "1500"));
        assertEquals("consider_lowering", rowOf(ServerPropertiesAdvisor.advise(p, CALM, limits()),
                "network-compression-threshold").get("verdict").getAsString());
        assertEquals("fine", rowOf(ServerPropertiesAdvisor.advise(p, CALM, moved),
                "network-compression-threshold").get("verdict").getAsString());
    }

    // ---- odd answers from a winning rule fall back to the frozen answer ----------------------------

    private static void installLocalRule(Path dir, String resultLine) throws Exception {
        Path f = dir.resolve("rules/advice/properties/odd-settings-local.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.properties.odd-settings-local\nshows_on: advice\npriority: 950\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: properties.row.key, present: true }\n"
                + "result: { severity: info" + resultLine + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private static Map<String, String> allKeys() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("view-distance", "12");
        m.put("simulation-distance", "2");
        m.put("player-idle-timeout", "0");
        m.put("sync-chunk-writes", "true");
        m.put("region-file-compression", "lz4");
        m.put("entity-broadcast-range-percentage", "150");
        m.put("max-chained-neighbor-updates", "900000");
        m.put("network-compression-threshold", "256");
        m.put("max-tick-time", "5000");
        m.put("use-native-transport", "false");
        m.put("spawn-protection", "40");
        m.put("pause-when-empty-seconds", "0");
        m.put("rate-limit", "5");
        return m;
    }

    /** The odd local rule belongs to the settings family and outranks the shipped ones, so it answers every row. */
    private void oddFallsBack(Path dir, String resultLine) throws Exception {
        oddFallsBack(dir, resultLine, allKeys());
    }

    private void oddFallsBack(Path dir, String resultLine, Map<String, String> values) throws Exception {
        installLocalRule(dir, resultLine + ", data: { family: properties.settings }");
        JsonObject p = props(values);
        String first = values.keySet().iterator().next();
        assertEquals("advice.properties.odd-settings-local",
                ServerPropertiesAdvisor.decision(p, CALM, first, limits()).ruleId(),
                "the odd rule must be the one that answers");
        assertEquals(ServerPropertiesAdvisor.frozenAdvise(p, CALM).toString(),
                ServerPropertiesAdvisor.advise(p, CALM, limits()).toString());
    }

    @Test
    void blankVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: \"\"");
    }

    @Test
    void unknownVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: bogus");
    }

    @Test
    void missingVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, "");
    }

    @Test
    void auditVerdictsFromARuleFallBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        // The settings advice has no missing or unknown word.
        oddFallsBack(dir, ", verdict: missing");
    }

    @Test
    void aVerdictThatTheKeyCannotSayFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        // These keys never say raise: a local rule that says it for them is not used.
        Map<String, String> m = new LinkedHashMap<>();
        m.put("sync-chunk-writes", "true");
        m.put("region-file-compression", "lz4");
        m.put("entity-broadcast-range-percentage", "150");
        m.put("max-chained-neighbor-updates", "900000");
        m.put("spawn-protection", "40");
        m.put("rate-limit", "5");
        oddFallsBack(dir, ", verdict: consider_raising", m);
    }

    @Test
    void loweringOnAKeyThatNeverLowersFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("player-idle-timeout", "0");
        m.put("region-file-compression", "lz4");
        m.put("max-tick-time", "5000");
        m.put("use-native-transport", "false");
        m.put("pause-when-empty-seconds", "0");
        m.put("rate-limit", "5");
        oddFallsBack(dir, ", verdict: consider_lowering", m);
    }

    // ---- the rules follow the frozen advisor -------------------------------------------------------

    private static void compare(Map<String, String> values, ServerPropertiesAdvisor.HostSignals host, String where) {
        JsonObject p = props(values);
        assertEquals(ServerPropertiesAdvisor.frozenAdvise(p, host).toString(),
                ServerPropertiesAdvisor.advise(p, host, limits()).toString(), where);
        for (String key : values.keySet()) {
            assertFalse(ServerPropertiesAdvisor.decision(p, host, key, limits()).fromFallback(), where + " " + key);
        }
    }

    private static final String[] VIEW = {"-1", "0", "3", "4", "6", "7", "8", "9", "10", "11", "12", "16", "32", "abc", ""};
    private static final String[] SIM = {"-1", "0", "2", "3", "4", "5", "8", "9", "11", "x"};
    private static final String[] SYNC = {"true", "false", "TRUE", "x", ""};
    private static final String[] ENTITY = {"0", "49", "50", "75", "100", "101", "x"};
    private static final String[] IDLE = {"-1", "0", "30", "x"};
    private static final String[] CHAINED = {"-1", "0", "100000", "500000", "1000000", "1000001", "x"};
    private static final String[] COMPRESSION = {"-5", "0", "1", "63", "64", "256", "512", "513", "1024", "1025", "x"};
    private static final String[] TICK = {"-2", "-1", "0", "1", "59999", "60000", "70000", "x"};
    private static final String[] NATIVE = {"true", "false", "x", ""};
    private static final String[] REGION = {"lz4", "deflate", "zlib", ""};
    private static final String[] SPAWN = {"0", "16", "32", "33", "x"};
    private static final String[] PAUSE = {"-1", "0", "60", "x"};
    private static final String[] RATE = {"0", "5", "x"};

    @Test
    void everyKeyAndValueFollowsTheFrozenAdvisor() {
        Object[][] sweeps = {
                {"view-distance", VIEW}, {"simulation-distance", SIM}, {"sync-chunk-writes", SYNC},
                {"entity-broadcast-range-percentage", ENTITY}, {"player-idle-timeout", IDLE},
                {"max-chained-neighbor-updates", CHAINED}, {"network-compression-threshold", COMPRESSION},
                {"max-tick-time", TICK}, {"use-native-transport", NATIVE}, {"region-file-compression", REGION},
                {"spawn-protection", SPAWN}, {"pause-when-empty-seconds", PAUSE}, {"rate-limit", RATE}};
        int n = 0;
        for (ServerPropertiesAdvisor.HostSignals host : HOSTS) {
            for (Object[] s : sweeps) {
                for (String v : (String[]) s[1]) {
                    compare(one((String) s[0], v), host, s[0] + "=" + v + " " + host);
                    n++;
                }
            }
        }
        assertTrue(n > 400, "swept " + n);
    }

    @Test
    void rowsTogetherFollowTheFrozenAdvisor() {
        int n = 0;
        for (ServerPropertiesAdvisor.HostSignals host : HOSTS) {
            for (String view : VIEW) {
                for (String sim : SIM) {
                    for (String sync : SYNC) {
                        for (String entity : ENTITY) {
                            Map<String, String> m = new LinkedHashMap<>();
                            m.put("view-distance", view);
                            m.put("simulation-distance", sim);
                            m.put("sync-chunk-writes", sync);
                            m.put("entity-broadcast-range-percentage", entity);
                            compare(m, host, m + " " + host);
                            n++;
                        }
                    }
                }
            }
        }
        assertTrue(n > 20000, "grid of " + n);
    }

    @Test
    void allThirteenKeysTogetherFollowTheFrozenAdvisor() {
        for (ServerPropertiesAdvisor.HostSignals host : HOSTS) {
            compare(allKeys(), host, "all keys " + host);
        }
    }
}
