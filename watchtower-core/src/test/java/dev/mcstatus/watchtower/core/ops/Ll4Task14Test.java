package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModHintEngine;
import dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.mods.KnownModIds;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/** LL4 task 14: a mod-log row says what its line proves. Shared cases with ll4Task14.test.mjs. */
class Ll4Task14Test {

    private static JsonObject shared() throws Exception {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            Path f = p.resolve("samples/rulebook-conformance/ll4-task14.json");
            if (Files.isRegularFile(f)) {
                return JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            }
        }
        throw new IllegalStateException("no ll4-task14.json");
    }

    private static List<String> strings(JsonElement a) {
        List<String> out = new ArrayList<>();
        a.getAsJsonArray().forEach(e -> out.add(e.getAsString()));
        return out;
    }

    /** The case's installed mods, as the live scan passes them (LL5 Patch 9). None: null, nothing is called optional. */
    private static java.util.Set<String> installedOf(JsonObject c) {
        List<String> ids = strings(c.get("installed"));
        return ids.isEmpty() ? null : new TreeSet<>(ids);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonArray rows(List<String> lines, List<String> installed) {
        ModLogAnalyzer a = new ModLogAnalyzer(installed.isEmpty() ? null : new TreeSet<>(installed));
        lines.forEach(a::processLine);
        a.finish();
        return a.toJsonArray();
    }

    private static JsonObject of(JsonArray rows, String mod) {
        for (JsonElement e : rows) {
            if (mod.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    private static JsonObject cacheOf(JsonArray peek) {
        JsonObject block = new JsonObject();
        block.add("entries", peek);
        JsonObject cache = new JsonObject();
        cache.add("mod_issues", block);
        return cache;
    }

    @TestFactory
    Stream<DynamicTest> sharedCases() throws Exception {
        return shared().getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
                .map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> check(c)));
    }

    private static void check(JsonObject c) {
        String mod = c.get("mod").getAsString();
        JsonArray rows = rows(strings(c.get("lines")), strings(c.get("installed")));
        JsonObject row = of(rows, mod);
        assertNotNull(row, rows.toString());
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", rows);
        JsonObject rec = of(ModIssueAdvisor.analyze(optional, limits()).recommendations(), mod);
        IssuesLiveRecord issue = one(raise(cacheOf(ModIssuePeekBuilder.buildPeekEntries(rows, 0, limits(), installedOf(c)))),
                "issue.mod.log." + mod);
        assertEquals(3, issue.fixSteps().size());
        assertEquals(c.has("sev") ? c.get("sev").getAsString() : "info", issue.severity());
        if (c.has("advice_severity")) {
            assertEquals(c.get("advice_severity").getAsString(), rec.get("severity").getAsString());
            assertFalse(rec.has("action_needed") && rec.get("action_needed").getAsBoolean(), rec.toString());
        }
        if (c.get("why").isJsonNull()) {
            assertFalse(rec.get("why").getAsString().contains("The game could not load"), rec.toString());
            assertFalse(issue.message().contains("The game could not load"), issue.message());
            return;
        }
        String why = c.get("why").getAsString();
        List<String> steps = strings(c.get("steps"));
        assertEquals(why, rec.get("why").getAsString());
        String fix = steps.get(0).startsWith("Back up the server first.") ? steps.get(0) + " " + steps.get(1) : steps.get(1);
        assertEquals(c.has("fix") ? c.get("fix").getAsString() : fix, rec.get("fix").getAsString());
        assertEquals(steps, strings(rec.get("fix_steps")));
        for (String k : List.of("install_hint", "action", "action_detail")) {
            assertFalse(rec.has(k), k);
        }
        assertEquals(why, issue.message());
        assertEquals(steps, issue.fixSteps());
        JsonObject peek = of(ModIssuePeekBuilder.buildPeekEntries(rows, limits()), mod);
        assertEquals(steps, strings(peek.get("hints")));
    }

    /** The cache keeps one row per mod and category. The owner sees one row with one set of words in all places. */
    @TestFactory
    Stream<DynamicTest> rowsOfOneMod() throws Exception {
        return shared().getAsJsonArray("row_cases").asList().stream().map(JsonElement::getAsJsonObject)
                .map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> {
                    List<JsonElement> order = new ArrayList<>(c.getAsJsonArray("rows").asList());
                    for (int turn = 0; turn < 2; turn++) {
                        JsonArray rows = new JsonArray();
                        order.forEach(e -> rows.add(e.deepCopy()));
                        JsonObject optional = new JsonObject();
                        optional.add("mod_log_errors", rows);
                        ModIssueAdvisor.AdvisorResult out = ModIssueAdvisor.analyze(optional, limits());
                        assertEquals(1, out.recommendations().size(), out.recommendations().toString());
                        JsonObject rec = of(out.recommendations(), "alphamod");
                        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(rows, limits());
                        assertEquals(1, peek.size(), peek.toString());
                        IssuesLiveRecord issue = one(raise(cacheOf(peek)), "issue.mod.log.alphamod");
                        JsonObject entry = of(peek, "alphamod");
                        assertEquals(c.get("why").getAsString(), rec.get("why").getAsString());
                        assertEquals(c.get("why").getAsString(), issue.message());
                        assertEquals(c.get("why").getAsString(), entry.get("summary").getAsString());
                        for (JsonElement steps : List.of(rec.get("fix_steps"), entry.get("issue_steps"), entry.get("hints"))) {
                            assertEquals(strings(c.get("steps")), strings(steps));
                        }
                        assertEquals(strings(c.get("steps")), issue.fixSteps());
                        assertEquals(c.get("total").getAsInt(), rec.get("count").getAsInt());
                        assertEquals(c.get("severity").getAsString(), issue.severity());
                        assertEquals(1, out.severeIssues().size());
                        java.util.Collections.reverse(order);
                    }
                }));
    }

    /** Every category gives a sentence and three steps, with no text id on screen, no update or remove without a check. */
    @Test
    void everyCategoryHasWordsAndThreeSteps() {
        for (ModErrorCategory cat : ModErrorCategory.values()) {
            JsonObject row = new JsonObject();
            row.addProperty("mod_id", "alphamod");
            row.addProperty("total", 3);
            row.addProperty("top_category", cat.id());
            row.addProperty("sample_line", "[Server thread/ERROR] <player> at <ip> in this line");
            for (boolean quiet : new boolean[] {false, true}) {
                String why = ModLogCause.issueWhy("alphamod", cat, row, quiet);
                List<String> steps = ModLogCause.issueSteps("alphamod", cat, row, quiet);
                assertEquals(3, steps.size(), cat.id());
                String all = why + " " + String.join(" ", steps);
                assertFalse(all.contains("text.dradvice"), all);
                assertFalse(all.contains("<player>"), all);
                assertFalse(all.contains("—"), all);
                assertFalse(all.contains("{"), all);
                if (all.contains("download") || all.contains("Move that file") || all.contains("change it")) {
                    assertTrue(all.contains("ack up the server first"), all);
                }
            }
        }
    }

    @Test
    void anEntryWithoutWordsGetsTheGeneralOnes() {
        IssuesLiveRecord row = one(raise(LiveRuleSupport.cache("{\"mod_issues\":{\"entries\":[{\"mod_id\":\"create\"}]}}")),
                "issue.mod.log.create");
        assertTrue(row.message().contains("WatchTower cannot tell from this line"), row.message());
        assertEquals(3, row.fixSteps().size());
        assertFalse(String.join(" ", row.fixSteps()).toLowerCase(java.util.Locale.ROOT).contains("update"));
    }

    private static JsonObject cacheWith(JsonArray rows) {
        JsonObject block = new JsonObject();
        block.add("entries", rows);
        JsonObject cache = new JsonObject();
        cache.add("mod_log_errors", block);
        return cache;
    }

    /** Files of two scans stand together, one file once; the newer line wins for its file. */
    @Test
    void filesOfTwoScansStandTogether() {
        String item = "[01Dec2026 10:00:00.000] [main/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe alphamod:%s:"
                + " com.google.gson.JsonParseException: %s";
        JsonArray first = rows(List.of(item.formatted("a", "Unknown item 'gamma:dust'")), List.of());
        JsonArray second = rows(List.of(item.formatted("b", "Unknown item 'gamma:dust'"),
                item.formatted("a", "Unknown item 'delta:dust'")), List.of());
        JsonObject cache = cacheWith(OpsCacheWriter.mergeModLogErrors(new JsonObject(), first));
        JsonObject merged = of(OpsCacheWriter.mergeModLogErrors(cache, second), "alphamod");
        assertEquals(3, merged.get("total").getAsInt());
        assertEquals(3, merged.getAsJsonObject("by_category").get("recipe_missing_item").getAsInt());
        JsonArray files = merged.getAsJsonArray("data_files");
        assertEquals(2, files.size());
        assertEquals("delta:dust", files.get(0).getAsJsonObject().get("missing").getAsString());
        JsonArray old = second.deepCopy();
        old.get(0).getAsJsonObject().addProperty("last_seen_epoch", System.currentTimeMillis() / 1000 - 86_400L);
        assertEquals("gamma:dust", of(OpsCacheWriter.mergeModLogErrors(cache, old), "alphamod")
                .getAsJsonArray("data_files").get(0).getAsJsonObject().get("missing").getAsString());
    }

    private static final String ACCESS = "[01Dec2026 10:00:00.000] [main/ERROR] [net.neoforged.fml/]: Access transformer file"
            + " META-INF/a.cfg provided by mod alphamod does not exist!";

    private static void isQuiet(JsonArray merged) {
        IssuesLiveRecord issue = one(raise(cacheOf(ModIssuePeekBuilder.buildPeekEntries(merged, limits()))), "issue.mod.log.alphamod");
        assertEquals("info", issue.severity());
        assertFalse(issue.message().contains("other errors"), issue.message());
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", merged);
        assertEquals(List.of(), ModIssueAdvisor.analyze(optional, limits()).severeIssues());
    }

    /** The same harmless line on three boots stays info. So does an entry an older version merged. */
    @Test
    void aRepeatedInfoLineStaysInfo() {
        JsonArray scan = rows(List.of(ACCESS), List.of("alphamod"));
        JsonObject cache = new JsonObject();
        for (int boot = 1; boot <= 3; boot++) {
            JsonArray merged = OpsCacheWriter.mergeModLogErrors(cache, scan);
            JsonObject row = of(merged, "alphamod");
            assertEquals(boot, row.get("total").getAsInt());
            assertEquals(boot, row.getAsJsonObject("by_category").get("mod_version_mismatch").getAsInt());
            isQuiet(merged);
            cache = cacheWith(merged);
        }
        JsonArray old = scan.deepCopy();
        old.get(0).getAsJsonObject().addProperty("total", 5);
        isQuiet(old);
        JsonArray merged = OpsCacheWriter.mergeModLogErrors(cacheWith(old), scan);
        assertEquals(6, of(merged, "alphamod").getAsJsonObject("by_category").get("mod_version_mismatch").getAsInt());
        isQuiet(merged);
        old.get(0).getAsJsonObject().remove("by_category");
        isQuiet(old);
    }

    /** The same on both stores, through the writer. */
    @Test
    void aRepeatedInfoLineStaysInfoInBothStores(@TempDir Path dir) throws Exception {
        JsonArray scan = rows(List.of(ACCESS), List.of("alphamod"));
        try (SqliteFixtureStore sqlite = new SqliteFixtureStore(dir)) {
            for (OpsStore store : List.of(new JsonOpsStore(dir.resolve("ops.json"), dir.resolve("s.json")), sqlite.store)) {
                for (int i = 0; i < 2; i++) {
                    OpsCacheWriter.applyRotatedModErrors(store, scan, limits(), false);
                }
                JsonObject doc = store.readDocument();
                JsonObject row = doc.getAsJsonObject("mod_log_errors").getAsJsonArray("entries").get(0).getAsJsonObject();
                assertEquals(2, row.get("total").getAsInt());
                assertEquals(2, row.getAsJsonObject("by_category").get("mod_version_mismatch").getAsInt());
                assertEquals("info", doc.getAsJsonObject("mod_issues").getAsJsonArray("entries").get(0).getAsJsonObject()
                        .get("severity").getAsString());
            }
        }
    }

    private static final class SqliteFixtureStore implements AutoCloseable {
        final dev.mcstatus.watchtower.core.storage.SqliteStoreFixture fixture;
        final SqliteOpsStore store;

        SqliteFixtureStore(Path dir) throws Exception {
            fixture = dev.mcstatus.watchtower.core.storage.SqliteStoreFixture.open(dir);
            store = SqliteOpsStore.open(fixture.writer(), dir.resolve("state.json"));
        }

        @Override
        public void close() throws Exception {
            store.close();
            fixture.close();
        }
    }

    /** A second category makes the row critical, in one scan and over two. */
    @Test
    void otherErrorsCountWhenTheyAreCounted() {
        JsonArray both = rows(List.of(ACCESS, ACCESS, "[01Dec2026 10:00:00.000] [main/ERROR] [alphamod/]: Something broke"), List.of("alphamod"));
        JsonObject peek = of(ModIssuePeekBuilder.buildPeekEntries(both, limits()), "alphamod");
        assertEquals("critical", peek.get("severity").getAsString());
        assertTrue(peek.get("summary").getAsString().contains("other errors"));
    }

    /** A chat line is merged into a real failed load and the other way round: the real one counts. */
    @Test
    void aRealLineBesideAChatLineIsProven() {
        String chat = "[01Dec2026 10:00:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: <player> Mod loading has failed. Mod (alphamod) x";
        String real = "[01Dec2026 10:00:00.000] [main/FATAL] [net.neoforged.fml/]: Mod loading has failed. Mod (alphamod) x";
        JsonArray chats = OpsCacheWriter.mergeModLogErrors(cacheWith(rows(List.of(chat), List.of())), rows(List.of(chat), List.of()));
        assertTrue(ModLogCause.unproven(of(chats, "alphamod"), "mod_load_failed"));
        assertFalse(ModLogCause.unproven(of(OpsCacheWriter.mergeModLogErrors(cacheWith(chats), rows(List.of(real), List.of())), "alphamod"), "mod_load_failed"));
        assertFalse(ModLogCause.unproven(of(OpsCacheWriter.mergeModLogErrors(cacheWith(rows(List.of(real), List.of())), chats), "alphamod"), "mod_load_failed"));
    }

    /** An old critical entry with no words of its own never says that nothing has to be done. */
    @Test
    void anOldCriticalEntryIsNotCalledHarmless() {
        for (String top : List.of("mod_load_failed", "mod_corrupt", "mod_version_mismatch", "server_config_corrupt", "engine_packaging", "logger_error", "x", "")) {
            IssuesLiveRecord row = one(raise(LiveRuleSupport.cache("{\"mod_issues\":{\"entries\":[{\"mod_id\":\"create\",\"severity\":\"critical\",\"top_category\":\""
                    + top + "\"}]}}")), "issue.mod.log.create");
            assertEquals(3, row.fixSteps().size());
            assertFalse(String.join(" ", row.fixSteps()).contains("do not have to do anything"), top);
        }
    }

    private static byte[] jar(String toml, java.util.Map<String, byte[]> inner) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out)) {
            if (toml != null) {
                z.putNextEntry(new java.util.zip.ZipEntry("META-INF/neoforge.mods.toml"));
                z.write(toml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            for (var e : inner.entrySet()) {
                z.putNextEntry(new java.util.zip.ZipEntry(e.getKey()));
                z.write(e.getValue());
            }
        }
        return out.toByteArray();
    }

    private static String toml(String... ids) {
        StringBuilder sb = new StringBuilder("modLoader=\"javafml\"\n");
        for (String id : ids) {
            sb.append("[[mods]]\nmodId=\"").append(id).append("\"\nversion=\"1.0\"\n");
        }
        return sb.toString();
    }

    /** A mod inside a jar counts as installed. An unreadable or a Fabric jar makes the list incomplete. */
    @Test
    void modsInsideJarsAreKnown(@TempDir Path dir) throws Exception {
        Path mods = Files.createDirectories(dir.resolve("mods"));
        java.util.Map<String, byte[]> inner = java.util.Map.of("META-INF/jarjar/gamma-1.0.jar", jar(toml("gamma"), java.util.Map.of()),
                "META-INF/jarjar/plainlib-1.0.jar", jar(null, java.util.Map.of("a.txt", new byte[] {1})));
        Files.write(mods.resolve("alpha.jar"), jar(toml("alphamod", "second"), inner));
        Files.write(mods.resolve("off.jar.disabled"), jar(toml("offmod"), java.util.Map.of()));
        InstalledModIds.clearForTests();
        KnownModIds known = LogScanner.knownMods(dir.toString());
        for (String id : List.of("alphamod", "second", "gamma", "GAMMA")) {
            assertEquals(true, known.has(id), id);
        }
        assertEquals(false, known.has("offmod"));
        assertEquals(false, known.has("delta"));
        assertEquals(null, known.has("plainlib"));
        assertEquals(null, KnownModIds.of(Set.of()).has("delta"));
        String line = "[01Dec2026 10:00:00.000] [Worker-Main-3/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: Couldn't parse element"
                + " ResourceKey[minecraft:root / minecraft:loot_table]:alphamod:a - Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: gamma:dust";
        ModLogAnalyzer a = new ModLogAnalyzer(LogScanner.installedIds(dir.toString())).knownMods(known);
        a.processLine(line);
        a.finish();
        JsonObject row = of(a.toJsonArray(), "alphamod");
        assertTrue(ModLogCause.issueSteps("alphamod", ModErrorCategory.LOOT_PARSE, row, false).get(1).startsWith("The mod gamma is installed"));
        Files.write(mods.resolve("broken.jar"), new byte[] {1, 2, 3});
        InstalledModIds.clearForTests();
        assertEquals(null, LogScanner.knownMods(dir.toString()).has("delta"));
        assertEquals(true, LogScanner.knownMods(dir.toString()).has("gamma"));
        Files.delete(mods.resolve("broken.jar"));
        Files.write(mods.resolve("fab.jar"), jar(null, java.util.Map.of("fabric.mod.json", "{\"id\":\"fab\"}".getBytes())));
        InstalledModIds.clearForTests();
        assertEquals(null, LogScanner.knownMods(dir.toString()).has("delta"));
    }

    /** The hints of a row with no card are its steps: backup first, no removal, no proof that is not there. */
    @Test
    void hintsSayNoMoreThanTheLog() {
        for (ModErrorCategory cat : ModErrorCategory.values()) {
            String all = ModHintEngine.categoryBundle("alphamod", cat.id()).toString();
            assertFalse(all.matches("(?is).*(re-download|redownload|removing|remove the|corrupt|confirm|culprit|often mean|adding the mod).*"), all);
            assertFalse(all.contains("—"), all);
        }
    }

    /** 100,000 letters in one line: the patterns stay fast. */
    @Test
    void aLongLineIsFast() {
        String line = "[main/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe alphamod:a: com.google.gson.JsonParseException: "
                + "Unknown registry key in ResourceKey[" + "a".repeat(100_000);
        long start = System.nanoTime();
        rows(List.of(line, line.replace('a', '/'), line.replace('a', ';')), List.of("alphamod"));
        assertTrue(System.nanoTime() - start < 2_000_000_000L);
    }
}
