package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** One entity bag per world dimension, join group, mod issue, jar, client mod, silent fail, kill and world risk. */
class EntityFactsTest {

    private static final ServerScope SCOPE = new ServerScope("1.21.1", "neoforge");

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    /** The entity bags only: the server bag (first) is dropped. */
    private static List<Facts> entities(String ops) {
        JsonObject root = json(ops);
        FactSet set = FactSupply.build(new FactInputs(SCOPE, root, null, null, List.of(),
                EntityFacts.forOpsCache(root)));
        return set.issueBags().subList(1, set.issueBags().size());
    }

    private static Object fact(Facts f, String name) {
        return f.get(name).orElseThrow(() -> new AssertionError(name + " is absent"));
    }

    private static final String WORLD = "{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":true,"
            + "\"dimensions\":["
            + "{\"id\":\"minecraft:overworld\",\"entities\":1000,\"items\":600,\"living\":300,\"players\":4,"
            + "\"baseline\":{\"entities_p95\":500,\"entities_p50\":300}},"
            + "{\"id\":\"minecraft:the_nether\",\"entities\":0,\"items\":0,\"living\":0,\"players\":0,"
            + "\"baseline\":{\"entities_p95\":0}}],"
            + "\"streaks\":{\"item_storm:minecraft:overworld\":3}}}";

    @Test
    void worldBagPerDimension() {
        List<Facts> bags = entities(WORLD);
        assertEquals(2, bags.size());
        Facts over = bags.get(0);
        assertEquals("minecraft:overworld", fact(over, "world_pressure.dimension"));
        assertEquals(600, ((Number) fact(over, "world_pressure.items")).intValue());
        assertEquals(300, ((Number) fact(over, "world_pressure.living")).intValue());
        assertEquals(false, fact(over, "world_pressure.learning"));
        assertEquals(2.0, ((Number) fact(over, "world.entities_over_p95_ratio")).doubleValue(), 1e-9);
        assertEquals(0.6, ((Number) fact(over, "world.item_share")).doubleValue(), 1e-9);
        assertEquals(true, fact(over, "world.mspt_correlated"));
        assertEquals(3, ((Number) fact(over, "world.item_streak")).intValue());
        assertEquals(0, ((Number) fact(over, "world.mob_streak")).intValue(), "no streak key means 0");
        assertEquals(4, ((Number) fact(over, "world.players")).intValue());
        assertEquals("minecraft:the_nether", fact(bags.get(1), "world_pressure.dimension"));
    }

    @Test
    void dimensionBagHasItems() {
        Facts nether = entities(WORLD).get(1);
        assertEquals(0, ((Number) fact(nether, "world_pressure.items")).intValue(),
                "a dimension with no items still has the fact, as a zero");
        assertEquals(0, ((Number) fact(nether, "world.item_streak")).intValue());
    }

    @Test
    void p95ZeroOmitsRatio() {
        Facts nether = entities(WORLD).get(1);
        assertTrue(nether.get("world.entities_over_p95_ratio").isEmpty(), "p95 of 0 must not divide");
        assertTrue(nether.get("world.item_share").isEmpty(), "no entities means no share");
        assertTrue(entities(WORLD).get(0).get("world.entities_over_p95_ratio").isPresent());
    }

    @Test
    void noWorldBlockMakesNoBags() {
        assertEquals(0, entities("{}").size());
        assertEquals(0, entities("{\"world_pressure\":{\"dimensions\":[]}}").size());
    }

    private static final String JOIN = "{\"join_clinic\":{\"entries\":["
            + "{\"key\":\"missing_mod|alex|create,jei\",\"kind\":\"missing_mod\",\"player\":\"alex\","
            + "\"missing\":[{\"mod_id\":\"create\"},{\"mod_id\":\"jei\"}],\"extra\":[],\"wrong_version\":[]},"
            + "{\"key\":\"missing_mod|sam|create,jei\",\"kind\":\"missing_mod\",\"player\":\"sam\","
            + "\"missing\":[{\"mod_id\":\"create\"}],\"extra\":[{\"mod_id\":\"x\"}],\"wrong_version\":[]},"
            + "{\"key\":\"mismatched_channel|kim|fancy\",\"kind\":\"mismatched_channel\",\"player\":\"kim\","
            + "\"missing\":[],\"extra\":[{\"mod_id\":\"fancy\"}],\"wrong_version\":[]},"
            + "{\"key\":\"wrong_version|zed|a\",\"kind\":\"wrong_version\",\"player\":\"zed\","
            + "\"missing\":[],\"extra\":[],\"wrong_version\":[]}]}}";

    @Test
    void joinGroupsMakeOneBagEach() {
        List<Facts> bags = entities(JOIN);
        assertEquals(2, bags.size(), "two players in one group make one bag; an empty entry makes none");
        Facts missing = bags.get(0);
        assertEquals("missing_mod", fact(missing, "join.group.kind"));
        assertEquals(2, ((Number) fact(missing, "join.group.missing_count")).intValue(), "the most any player misses");
        assertEquals(0, ((Number) fact(missing, "join.group.wrong_version_count")).intValue());
        assertEquals(1, ((Number) fact(missing, "join.group.extra_count")).intValue());
        assertEquals("warning", fact(missing, "join.group.severity"));
        String key = IssueKeyMoves.joinKey("missing_mod", List.of("create", "jei"));
        assertEquals(key.substring(key.indexOf('|') + 1), fact(missing, "join.group.mods_hash"));
        Facts extra = bags.get(1);
        assertEquals("mismatched_channel", fact(extra, "join.group.kind"));
        assertEquals("info", fact(extra, "join.group.severity"), "extras alone are info");
    }

    @Test
    void idLessUnknownPackKeepsOneInfoGroupWithNames() {
        List<Facts> bags = entities("{\"join_clinic\":{\"entries\":["
                + "{\"key\":\"unknown_pack|Steve|\",\"kind\":\"unknown_pack\",\"player\":\"Steve\","
                + "\"missing\":[],\"extra\":[],\"wrong_version\":[]},"
                + "{\"key\":\"unknown_pack|Alex|\",\"kind\":\"unknown_pack\",\"player\":\"Alex\","
                + "\"missing\":[],\"extra\":[],\"wrong_version\":[]},"
                + "{\"key\":\"missing_mod|zed|\",\"kind\":\"missing_mod\",\"player\":\"zed\","
                + "\"missing\":[],\"extra\":[],\"wrong_version\":[]}]}}");
        assertEquals(1, bags.size(), "both players fold into one group; the empty missing_mod entry makes none");
        Facts g = bags.get(0);
        assertEquals("unknown_pack", fact(g, "join.group.kind"));
        assertEquals("info", fact(g, "join.group.severity"));
        String players = (String) fact(g, "join.group.players");
        assertTrue(players.contains("Steve") && players.contains("Alex"), players);
        assertEquals("Steve and 1 other can't join: their mods do not match the server", fact(g, "join.group.summary"),
                "no mod is named, so the label is not repeated in brackets");
    }

    @Test
    void modIssueBag() {
        List<Facts> bags = entities("{\"mod_issues\":{\"entries\":["
                + "{\"id\":\"MOD-create\",\"mod_id\":\"create\",\"severity\":\"warning\"},"
                + "{\"id\":\"MOD-jei\",\"severity\":\"info\"},"
                + "{\"severity\":\"info\"}]}}");
        assertEquals(2, bags.size(), "an entry with no mod at all makes no bag");
        assertEquals("create", fact(bags.get(0), "mod.id"));
        assertEquals("warning", fact(bags.get(0), "mod.issue.severity"));
        assertEquals("jei", fact(bags.get(1), "mod.id"), "the mod comes from the MOD- row id when mod_id is missing");
    }

    @Test
    void jarDriftBag() {
        List<Facts> bags = entities("{\"mods_inventory\":{\"diff\":{\"drift\":["
                + "{\"jar\":\"create-1.0.jar\"},{\"jar\":\"\"},{\"jar\":\"jei-2.jar\"}]}}}");
        assertEquals(2, bags.size());
        assertEquals("create-1.0.jar", fact(bags.get(0), "mod.jar_file"));
        assertEquals("jei-2.jar", fact(bags.get(1), "mod.jar_file"));
    }

    private static List<Facts> wrongLoaderBags(List<Facts> bags) {
        return bags.stream().filter(b -> b.get("mod.loader_hint").isPresent()).toList();
    }

    private static String hints(String... pairs) {
        StringBuilder sb = new StringBuilder("{\"mods_inventory\":{\"loader_hints\":[");
        for (int i = 0; i < pairs.length; i += 2) {
            sb.append(i == 0 ? "" : ",").append("{\"jar\":\"").append(pairs[i]).append("\",\"loader_hint\":\"")
                    .append(pairs[i + 1]).append("\"}");
        }
        return sb.append("]}}").toString();
    }

    @Test
    void wrongLoaderBag() {
        List<Facts> wrong = wrongLoaderBags(entities(hints("sodium-fabric.jar", "fabric_in_neoforge_jar")));
        assertEquals(1, wrong.size());
        assertEquals("sodium-fabric.jar", fact(wrong.get(0), "mod.jar_file"));
        assertEquals("fabric_in_neoforge_jar", fact(wrong.get(0), "mod.loader_hint"));
    }

    @Test
    void forgeHintIsListedAndNotSkippedByConnector() {
        List<Facts> wrong = wrongLoaderBags(entities(hints("old-forge.jar", "forge_in_neoforge_jar")));
        assertEquals(1, wrong.size());
        assertEquals("forge_in_neoforge_jar", fact(wrong.get(0), "mod.loader_hint"));
        // Sinytra Connector bridges Fabric jars only: a Forge jar still gets its row.
        String bridged = hints("old-forge.jar", "forge_in_neoforge_jar").replace("{\"loader_hints\"", "{\"fabric_bridge\":true,\"loader_hints\"");
        assertEquals(1, wrongLoaderBags(entities(bridged)).size());
        assertTrue(wrongLoaderBags(entities(hints("fab.jar", "fabric_in_neoforge_jar").replace("{\"loader_hints\"",
                "{\"fabric_bridge\":true,\"loader_hints\""))).isEmpty());
    }

    @Test
    void wrongLoaderNeedsJarFileAndSkipsRepeats() {
        assertTrue(wrongLoaderBags(entities(hints("", "fabric_in_neoforge_jar"))).isEmpty());
        assertEquals(1, wrongLoaderBags(entities(hints("a.jar", "fabric_in_neoforge_jar", "a.jar",
                "fabric_in_neoforge_jar"))).size());
    }

    @Test
    void anyOtherHintOrNoHintRaisesNothing() {
        // The reader leaves loader_hint off a jar that also ships NeoForge metadata, so such a jar is never listed.
        assertTrue(wrongLoaderBags(entities(hints("odd.jar", "something_else"))).isEmpty());
        assertTrue(wrongLoaderBags(entities("{\"mods_inventory\":{\"loader_hints\":[]}}")).isEmpty());
    }

    @Test
    void wrongLoaderRuleIsAWarningPerJar() {
        List<Facts> wrong = wrongLoaderBags(entities(hints("a-fabric.jar", "fabric_in_neoforge_jar", "b-fabric.jar",
                "fabric_in_neoforge_jar")));
        dev.mcstatus.watchtower.core.rulebook.Rule rule = dev.mcstatus.watchtower.core.rulebook.RulebookService
                .builtin().current().rules().stream().filter(r -> r.id().equals("issue.mod.wrong-loader")).findFirst()
                .orElseThrow();
        assertEquals("warning", rule.resultSpec().get("severity"));
        assertEquals(List.of("mod.jar_file"), rule.resultSpec().get("key_suffix"));
        assertEquals(2, wrong.size());
        assertNotEquals(fact(wrong.get(0), "mod.jar_file"), fact(wrong.get(1), "mod.jar_file"));
    }

    @Test
    void twoJarsWithOneSegmentGetTwoTaggedBags() {
        // A38: create.jar and create_jar both clean up to "create-jar". Each gets a tag so the keys differ.
        List<Facts> bags = entities("{\"mods_inventory\":{\"diff\":{\"drift\":["
                + "{\"jar\":\"create.jar\"},{\"jar\":\"create_jar\"},{\"jar\":\"jei-2.jar\"}]}}}");
        assertEquals(3, bags.size());
        assertEquals(IssueIdMoves.clashHash("create.jar"), fact(bags.get(0), "mod.jar_clash"));
        assertEquals(IssueIdMoves.clashHash("create_jar"), fact(bags.get(1), "mod.jar_clash"));
        assertNotEquals(fact(bags.get(0), "mod.jar_clash"), fact(bags.get(1), "mod.jar_clash"));
        assertTrue(bags.get(2).get("mod.jar_clash").isEmpty(), "a jar with a unique segment keeps its plain key");
    }

    @Test
    void clashKeyJoinsProducerRuleAndSink() {
        // The producer's bags, the built-in jar-drift rule's key_suffix and the sink's key builder together give
        // the same row key the migration carries (IssueIdMigrationTest.twoJarRowsWithOneSegmentStayTwoRows).
        List<Facts> bags = entities("{\"mods_inventory\":{\"diff\":{\"drift\":["
                + "{\"jar\":\"create.jar\"},{\"jar\":\"create_jar\"},{\"jar\":\"jei-2.jar\"}]}}}");
        dev.mcstatus.watchtower.core.rulebook.Rule rule = dev.mcstatus.watchtower.core.rulebook.RulebookService
                .builtin().current().rules().stream().filter(r -> r.id().equals("issue.mod.jar-drift")).findFirst()
                .orElseThrow();
        java.util.function.Function<Facts, String> key = bag -> dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink
                .issueKey(new dev.mcstatus.watchtower.core.rulebook.Finding(rule.id(), "issues", 50, rule.resultSpec(),
                        new dev.mcstatus.watchtower.core.rulebook.Text("t", "s", "d", List.of()), java.util.Map.of(),
                        dev.mcstatus.watchtower.core.rulebook.Source.BUILTIN, "1", java.util.Map.of()), bag);
        assertEquals("issue.mod.jar-drift.create-jar." + IssueIdMoves.clashHash("create.jar"), key.apply(bags.get(0)));
        assertEquals("issue.mod.jar-drift.create-jar." + IssueIdMoves.clashHash("create_jar"), key.apply(bags.get(1)));
        assertEquals("issue.mod.jar-drift.jei-2-jar", key.apply(bags.get(2)));
    }

    @Test
    void kindsAndSubtypesAreCaseBlind() {
        // T11 M2: the per-kind rules compare with equals, so the producer writes lower case, like an `in` list.
        Facts silent = entities("{\"silent_fails\":{\"entries\":[{\"kind\":\"KubeJS\",\"path\":\"a.js\"}]}}").get(0);
        assertEquals("kubejs", fact(silent, "silent_fail.kind"));
        assertEquals("oom", fact(entities("{\"external_kill\":{\"subtype\":\"OOM\"}}").get(0), "external_kill.subtype"));
        Facts join = entities("{\"join_clinic\":{\"entries\":[{\"key\":\"k|a|create\",\"kind\":\"Missing_Mod\","
                + "\"player\":\"alex\",\"missing\":[{\"mod_id\":\"create\"}],\"extra\":[],\"wrong_version\":[]}]}}").get(0);
        assertEquals("missing_mod", fact(join, "join.group.kind"));
    }

    @Test
    void silentFailWithNoKindMakesNoBagAndAStringLineCounts() {
        // T11 M3: no kind means no rule can match it, so the entry is skipped on purpose. A line sent as "12" counts.
        List<Facts> bags = entities("{\"silent_fails\":{\"entries\":["
                + "{\"path\":\"a.js\",\"key\":\"orphan\"},{\"kind\":\"kubejs\",\"path\":\"a.js\",\"line\":\"12\"}]}}");
        assertEquals(1, bags.size());
        assertEquals("kubejs|a.js:12", fact(bags.get(0), "silent_fail.key"));
    }

    @Test
    void clientOnServerBag() {
        List<Facts> bags = entities("{\"mods_light\":{\"client_only_mods\":["
                + "{\"mod_id\":\"sodium\",\"bucket\":\"likely_removable\",\"confidence\":\"high\"},"
                + "{\"mod_id\":\"jei\",\"bucket\":\"uncertain\",\"confidence\":\"high\"},"
                + "{\"mod_id\":\"iris\",\"bucket\":\"likely_removable\",\"confidence\":\"low\"},"
                + "{\"mod_id\":\"rubidium\",\"bucket\":\"likely_removable\",\"confidence\":\"high\"}],"
                + "\"ignored_client_mods\":{\"rubidium\":true}}}");
        assertEquals(1, bags.size(), "only a high-confidence removable mod that is not ignored");
        assertEquals("sodium", fact(bags.get(0), "mod.id"));
        assertEquals("likely_removable", fact(bags.get(0), "mod.side_bucket"));
        assertEquals("high", fact(bags.get(0), "mod.side_confidence"));
    }

    @Test
    void silentFailBag() {
        List<Facts> bags = entities("{\"silent_fails\":{\"entries\":["
                + "{\"kind\":\"kubejs\",\"path\":\"kubejs/server_scripts/a.js\",\"line\":12},"
                + "{\"kind\":\"datapack_json\",\"path\":\"data/x.json\",\"key\":\"custom-key\"},"
                + "{\"title\":\"no kind no path\"}]}}");
        assertEquals(2, bags.size());
        assertEquals("kubejs", fact(bags.get(0), "silent_fail.kind"));
        assertEquals("kubejs|kubejs/server_scripts/a.js:12", fact(bags.get(0), "silent_fail.key"),
                "the key is built the way the Java raiser builds it");
        assertEquals("kubejs/server_scripts/a.js", fact(bags.get(0), "silent_fail.path"));
        assertEquals("custom-key", fact(bags.get(1), "silent_fail.key"));
    }

    @Test
    void oldOrOddGroupFieldsMakeNoCountAndDoNotThrow() {
        List<Facts> bags = entities("{\"silent_fails\":{\"entries\":["
                + "{\"kind\":\"known.kubejs-recipe-load\",\"key\":\"known.kubejs-recipe-load|a:b\",\"mod_id\":\"a:b\"},"
                + "{\"kind\":\"known.kubejs-tag-load\",\"key\":\"k2\",\"count\":\"many\",\"examples\":\"a:b\"},"
                + "{\"kind\":\"known.kubejs-plugin-notice\",\"key\":\"k3\",\"count\":2,\"examples\":[\"a:b\",3,\"\"]}]}}");
        assertEquals(3, bags.size());
        assertTrue(bags.get(0).get("silent_fail.count").isEmpty());
        assertTrue(bags.get(0).get("silent_fail.examples").isEmpty());
        assertTrue(bags.get(1).get("silent_fail.count").isEmpty());
        assertTrue(bags.get(1).get("silent_fail.examples").isEmpty());
        assertEquals(2L, ((Number) fact(bags.get(2), "silent_fail.count")).longValue());
        assertEquals("a:b, 3", fact(bags.get(2), "silent_fail.examples"));
    }

    @Test
    void externalKillBag() {
        List<Facts> bags = entities("{\"external_kill\":{\"subtype\":\"oom\",\"killed_at\":\"2026-11-01T10:00:00Z\","
                + "\"confidence\":\"high\",\"kernel_log_readable\":true,\"likely_cause\":\"memory\"}}");
        assertEquals(1, bags.size());
        Facts f = bags.get(0);
        assertEquals("oom", fact(f, "external_kill.subtype"));
        assertEquals("2026-11-01T10:00:00Z", fact(f, "external_kill.killed_at"));
        assertEquals("high", fact(f, "external_kill.confidence"));
        assertEquals(true, fact(f, "external_kill.kernel_log_readable"));
        assertEquals("memory", fact(f, "external_kill.likely_cause"));
        assertEquals(0, entities("{\"external_kill\":{\"killed_at\":\"x\"}}").size(), "no subtype, no verdict");
    }

    @Test
    void worldRiskBag() {
        List<Facts> bags = entities("{\"mods_light\":{\"mods\":["
                + "{\"id\":\"biomes\",\"disabled\":true,\"jar_file\":\"biomes.jar.disabled\","
                + "\"world_risk\":{\"level\":\"high\"}},"
                + "{\"id\":\"calm\",\"disabled\":true,\"world_risk\":{\"level\":\"low\"}},"
                + "{\"id\":\"live\",\"disabled\":false,\"world_risk\":{\"level\":\"high\"}}]}}");
        assertEquals(1, bags.size(), "a disabled mod with a high world risk only");
        Facts f = bags.get(0);
        assertEquals("biomes", fact(f, "mod.id"));
        assertEquals("high", fact(f, "mod.world_risk"));
        assertEquals(true, fact(f, "mod.disabled"));
        assertEquals("biomes.jar.disabled", fact(f, "mod.jar_file"));
    }

    @Test
    void everyProducedNameIsInTheCatalogue() {
        FactCatalogue cat = FactCatalogue.builtin();
        assertFalse(EntityFacts.names().isEmpty());
        for (String n : EntityFacts.names()) {
            assertTrue(cat.get(n).isPresent(), n + " is not in facts.json");
            assertFalse(cat.get(n).orElseThrow().planned(), n + " is still marked planned");
        }
    }

    @Test
    void clientOnServerFallsBackToModrinthScan() {
        List<Facts> listed = entities("{\"modrinth_scan\":{\"client_only_mods\":["
                + "{\"mod_id\":\"sodium\",\"bucket\":\"likely_removable\",\"confidence\":\"high\"}]}}");
        assertEquals(1, listed.size());
        assertEquals("sodium", fact(listed.get(0), "mod.id"));
        List<Facts> scanned = entities("{\"modrinth_scan\":{\"mods\":["
                + "{\"id\":\"iris\",\"side_score\":\"likely_removable\",\"confidence\":\"high\"},"
                + "{\"id\":\"jei\",\"side_score\":\"uncertain\",\"confidence\":\"high\"}]}}");
        assertEquals(1, scanned.size(), "only the likely removable mods of the scan");
        assertEquals("iris", fact(scanned.get(0), "mod.id"));
        assertEquals(0, entities("{\"mods_light\":{\"client_only_mods\":[]},\"modrinth_scan\":{\"client_only_mods\":["
                + "{\"mod_id\":\"sodium\",\"bucket\":\"likely_removable\",\"confidence\":\"high\"}]}}").size(),
                "a mods_light list, even an empty one, is used instead of the scan");
    }

    @Test
    void entityFactNamesDisjointFromServer() {
        Set<String> overlap = new TreeSet<>(EntityFacts.names());
        overlap.retainAll(new IssueFactsProducer().produces());
        assertEquals(Set.of("external_kill.subtype"), overlap,
                "the only fact in both is the kill subtype, on purpose: the frozen server table pins it");
    }

    @Test
    void declaredNamesEqualObservedNames() {
        String rich = "{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":true,\"dimensions\":["
                + "{\"id\":\"minecraft:overworld\",\"entities\":1000,\"items\":600,\"living\":300,\"players\":4,"
                + "\"baseline\":{\"entities_p95\":500}}],\"streaks\":{\"item_storm:minecraft:overworld\":3},"
                + "\"chunk_write\":{\"dimension\":\"minecraft:overworld\",\"players\":4,\"growth\":50,"
                + "\"pregen_active\":true,\"pregen_label\":\"Chunky\",\"write_await_ms\":90,\"write_warn_ms\":30},"
                + "\"chunk_write_streaks\":{\"pregen_outrunning_disk:minecraft:overworld\":3}},"
                + "\"join_clinic\":{\"entries\":[{\"key\":\"missing_mod|alex|create\",\"kind\":\"missing_mod\","
                + "\"player\":\"alex\",\"missing\":[{\"mod_id\":\"create\"}],\"extra\":[],\"wrong_version\":[]}]},"
                + "\"mod_issues\":{\"entries\":[{\"id\":\"MOD-create\",\"mod_id\":\"create\",\"severity\":\"warning\"},"
                + "{\"id\":\"MOD-loot\",\"mod_id\":\"loot\",\"severity\":\"warning\"}]},"
                + "\"mod_log_errors\":{\"entries\":[{\"mod_id\":\"loot\",\"total\":4,"
                + "\"by_category\":{\"loot_parse\":4},\"data_files\":[{\"kind\":\"loot table\",\"file\":\"loot:a\"}]}]},"
                + "\"mods_inventory\":{\"diff\":{\"drift\":[{\"jar\":\"create.jar\"},{\"jar\":\"create_jar\"}]},"
                + "\"loader_hints\":[{\"jar\":\"sodium-fabric.jar\",\"loader_hint\":\"fabric_in_neoforge_jar\"}]},"
                + "\"mods_light\":{\"client_only_mods\":[{\"mod_id\":\"sodium\",\"bucket\":\"likely_removable\","
                + "\"confidence\":\"high\"}],\"mods\":[{\"id\":\"biomes\",\"disabled\":true,"
                + "\"world_risk\":{\"level\":\"high\"}}]},"
                + "\"silent_fails\":{\"entries\":[{\"kind\":\"kubejs\",\"path\":\"a.js\",\"line\":1,\"mod_id\":\"kubejs\"},"
                + "{\"kind\":\"known.kubejs-recipe-load\",\"key\":\"known.kubejs-recipe-load\",\"mod_id\":\"a:b\","
                + "\"count\":4,\"examples\":[\"a:b\",\"c:d\"]}]},"
                + "\"external_kill\":{\"subtype\":\"oom\",\"killed_at\":\"2026-11-01T10:00:00Z\",\"confidence\":\"high\","
                + "\"kernel_log_readable\":true,\"likely_cause\":\"memory\"}}";
        Set<String> observed = new TreeSet<>();
        for (Facts bag : entities(rich)) {
            observed.addAll(bag.own());
        }
        assertEquals(new TreeSet<>(EntityFacts.names()), observed,
                "every declared name is put by a producer, and no producer puts an undeclared one");
    }

    private static String ops(String block, int n, java.util.function.IntFunction<String> entry) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "" : ",").append(entry.apply(i));
        }
        return "{" + block + sb + "]}}";
    }

    @Test
    void joinGroupsCapAtThirtyInOrder() {
        List<Facts> bags = entities(ops("\"join_clinic\":{\"entries\":[", 40, i -> "{\"key\":\"missing_mod|p" + i
                + "|m" + i + "\",\"kind\":\"missing_mod\",\"player\":\"p" + i
                + "\",\"missing\":[{\"mod_id\":\"m" + i + "\"}],\"extra\":[],\"wrong_version\":[]}"));
        assertEquals(30, bags.size(), "the old raiser stops at 30 rows");
        String first = IssueKeyMoves.joinKey("missing_mod", List.of("m0"));
        assertEquals(first.substring(first.indexOf('|') + 1), fact(bags.get(0), "join.group.mods_hash"));
        String last = IssueKeyMoves.joinKey("missing_mod", List.of("m29"));
        assertEquals(last.substring(last.indexOf('|') + 1), fact(bags.get(29), "join.group.mods_hash"));
    }

    @Test
    void silentFailsCapAtThirtyInOrder() {
        List<Facts> bags = entities(ops("\"silent_fails\":{\"entries\":[", 40,
                i -> "{\"kind\":\"kubejs\",\"path\":\"p" + i + ".js\"}"));
        assertEquals(30, bags.size());
        assertEquals("kubejs|p29.js", fact(bags.get(29), "silent_fail.key"));
    }

    @Test
    void worldDimensionsCapAtThirty() {
        List<Facts> bags = entities(ops("\"world_pressure\":{\"dimensions\":[", 40,
                i -> "{\"id\":\"mod:d" + i + "\",\"entities\":1,\"items\":0}"));
        assertEquals(30, bags.size());
        assertEquals("mod:d29", fact(bags.get(29), "world_pressure.dimension"));
    }

    @Test
    void worldRiskCapsAtTwenty() {
        List<Facts> bags = entities(ops("\"mods_light\":{\"mods\":[", 30,
                i -> "{\"id\":\"m" + i + "\",\"disabled\":true,\"world_risk\":{\"level\":\"high\"}}"));
        assertEquals(20, bags.size());
        assertEquals("m19", fact(bags.get(19), "mod.id"));
    }
}
