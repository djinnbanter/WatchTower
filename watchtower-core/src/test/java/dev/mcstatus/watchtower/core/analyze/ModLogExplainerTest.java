package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.mods.KnownModIds;
import dev.mcstatus.watchtower.core.ops.write.ModWriters;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Beta.3: the mod error explainer, checked on the lines of the AMP server (support pack 14 Dec 2026, 123 mods). The
 * fixture is every error line of that boot that the explainer sorts; the mod list is the pack's.
 */
class ModLogExplainerTest {

    private static List<String> lines;
    private static Set<String> installed;
    private static Map<String, String> names;

    @BeforeAll
    static void load() throws Exception {
        lines = List.of(resource("amp-beta2-mod-errors.log").split("\n"));
        installed = new TreeSet<>(List.of(resource("amp-beta2-mod-ids.txt").split("\n")));
        names = new HashMap<>();
        for (String row : resource("amp-beta2-mod-names.tsv").split("\n")) {
            String[] cols = row.split("\t");
            if (cols.length == 2) {
                names.put(cols[0], cols[1]);
            }
        }
    }

    @AfterEach
    void noRegistry() {
        ModLogExplainer.setItemRegistry(null);
    }

    private static String resource(String name) throws Exception {
        try (InputStream in = ModLogExplainerTest.class.getResourceAsStream("/amp-evidence/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    private static JsonArray scan() {
        ModLogAnalyzer a = new ModLogAnalyzer(installed);
        lines.forEach(l -> a.processLine(l, true));
        a.finish();
        return a.toJsonArray();
    }

    private static JsonObject row(JsonArray rows, String mod) {
        for (JsonElement e : rows) {
            if (mod.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    private static int count(JsonObject row, String kind) {
        JsonObject c = row.getAsJsonObject("reason_counts");
        return c.has(kind) ? c.get(kind).getAsInt() : 0;
    }

    private static void assertKind(JsonArray rows, String mod, String kind, String verdict, int lines) {
        JsonObject r = row(rows, mod);
        assertNotNull(r, mod + " has a row");
        assertEquals(kind, r.get("reason_kind").getAsString(), mod + " reason");
        assertEquals(verdict, r.get("verdict").getAsString(), mod + " verdict");
        assertEquals(lines, count(r, kind), mod + " lines");
    }

    @Test
    void theAmpPackLandsInThePlannedBuckets() {
        JsonArray rows = scan();
        assertKind(rows, "railways", "extras_missing_mod", "nothing_to_do", 246);
        assertKind(rows, "create_connected", "leftover_files", "nothing_to_do", 16);
        assertKind(rows, "createcasing", "leftover_files", "nothing_to_do", 9);
        assertKind(rows, "create_enchantment_industry", "leftover_files", "nothing_to_do", 6);
        assertKind(rows, "create_things_and_misc", "broken_recipe", "tell_author", 6);
        assertKind(rows, "thirst", "broken_recipe", "tell_author", 2);
        assertKind(rows, "createdeco", "broken_recipe", "tell_author", 1);
        assertKind(rows, "unchipped", "broken_recipe", "tell_author", 1);
        assertKind(rows, "sable", "version_mismatch", "tell_author", 5);
        assertKind(rows, "powergrid", "real_problem", "fix_this", 1);
        assertKind(rows, "thirstcanteen", "jar_packaging", "nothing_to_do", 1);
        JsonObject noise = row(rows, "client_noise");
        assertNotNull(noise);
        assertEquals("client_code", noise.get("reason_kind").getAsString());
        assertEquals("nothing_to_do", noise.get("verdict").getAsString());
    }

    @Test
    void railwaysNamesTheModsItShipsExtrasFor() {
        JsonObject railways = row(scan(), "railways");
        JsonObject groups = railways.getAsJsonObject("reason_groups").getAsJsonObject("extras_missing_mod");
        assertEquals(84, groups.get("byg").getAsInt());
        assertEquals(60, groups.get("tfc").getAsInt());
        assertEquals(36, groups.get("natures_spirit").getAsInt());
        assertEquals(24, groups.get("twilightforest").getAsInt());
        assertEquals(18, groups.get("blue_skies").getAsInt());
        assertEquals(9, groups.get("quark").getAsInt());
        JsonObject lead = railways.getAsJsonArray("reasons").get(0).getAsJsonObject();
        JsonObject first = lead.getAsJsonArray("with").get(0).getAsJsonObject();
        assertEquals("byg", first.get("namespace").getAsString());
        assertEquals("Oh The Biomes You'll Go", first.get("name").getAsString());
        assertTrue(lead.get("reason").getAsString().contains("TerraFirmaCraft"), lead.get("reason").getAsString());
    }

    @Test
    void theSentenceUsesTheRealNameAndTheTrueCount() {
        JsonObject row = row(scan(), "railways");
        row.addProperty("total", 246);
        ModLogExplainer.stamp(row, KnownModIds.of(installed), names::get);
        String reason = row.get("reason").getAsString();
        assertTrue(reason.contains("ships 246 files"), reason);
        assertTrue(reason.contains("Create: Steam 'n' Rails"), reason);
        assertEquals("Create: Steam 'n' Rails", row.get("display_name").getAsString());
    }

    @Test
    void noTextSaysMoreThanFortyOrKeptTheReasons() {
        JsonArray rows = scan();
        JsonObject railways = row(rows, "railways");
        // The files kept are a sample; the sentence counts all of them.
        assertEquals(40, railways.getAsJsonArray("data_files").size());
        assertEquals(206, railways.get("data_files_over_count").getAsInt());
        String why = ModLogCause.issueWhy("railways", ModErrorCategory.LOOT_PARSE, railways, false);
        assertTrue(why.contains("246 data files"), why);
        assertFalse(why.contains("more than"), why);
        assertFalse(why.contains("kept the reasons"), why);
        for (JsonElement e : rows) {
            String all = e.toString();
            assertFalse(all.contains("more than 40"), all);
            assertFalse(all.contains("kept the reasons"), all);
        }
    }

    @Test
    void theItemRegistryTurnsAStaleLineIntoNoLine() {
        ModLogExplainer.setItemRegistry(id -> "railways:track_byg_embur".equals(id));
        JsonObject railways = row(scan(), "railways");
        assertEquals(245, count(railways, "extras_missing_mod"));
    }

    @Test
    void aRowWhoseEveryDataLineIsStaleIsNotReadAsAnOldRow() {
        // Gate-fix (review S1): stale lines add no count, so reason_counts stays empty. An empty object still means
        // "built by beta.3", so the old-row path must not turn the data lines into broken recipes.
        ModLogExplainer.setItemRegistry(id -> true);
        JsonObject railways = row(scan(), "railways");
        assertEquals(0, count(railways, "broken_recipe"), railways.toString());
        assertEquals(0, count(railways, "extras_missing_mod"), railways.toString());
        assertTrue(railways.has("reason_counts"), "an empty reason_counts marks a row built by beta.3");
        assertFalse(railways.toString().contains("broken_recipe"), railways.toString());
    }

    // Gate-fix, review S3: the overflow count is files, not lines.
    @Test
    void overflowCountsEachFileOnceHoweverOftenItErrors() {
        JsonObject row = new JsonObject();
        for (int i = 0; i < 40; i++) {
            ModLogCause.add(row, dataCause("kept_" + i));
        }
        for (int repeat = 0; repeat < 100; repeat++) {
            ModLogCause.add(row, dataCause("over_a"));
            ModLogCause.add(row, dataCause("over_b"));
        }
        assertEquals(40, row.getAsJsonArray("data_files").size());
        assertEquals(2, row.get("data_files_over_count").getAsInt());
        assertFalse(row.has("data_files_over_seen") && row.getAsJsonArray("data_files_over_seen").size() > 2);
    }

    private static JsonObject dataCause(String file) {
        JsonObject cause = new JsonObject();
        cause.addProperty("kind", "loot table");
        cause.addProperty("file", "railways:" + file);
        return cause;
    }

    @Test
    void anIdThatNamesAnInstalledModIsNotBlamedOnAMissingOne() {
        JsonObject cause = new JsonObject();
        cause.addProperty("kind", "loot table");
        cause.addProperty("file", "railways:blocks/track_quark_oak");
        cause.addProperty("missing_kind", "item");
        cause.addProperty("missing", "railways:track_quark_oak");
        cause.addProperty("missing_mod", true);
        cause.addProperty("file_mod", true);
        Set<String> withQuark = new TreeSet<>(installed);
        withQuark.add("quark");
        ModLogExplainer.Reason r = ModLogExplainer.ofLine(ModErrorCategory.LOOT_PARSE, cause, "", "railways", null,
                KnownModIds.of(withQuark));
        assertEquals(ModLogExplainer.LEFTOVER_FILES, r.kind());
        assertNull(r.group());
    }

    @Test
    void aMissingModThatNoModOwnsIsADataPackToFix() {
        JsonObject cause = new JsonObject();
        cause.addProperty("kind", "recipe");
        cause.addProperty("file", "kubejs:custom_gear");
        cause.addProperty("missing_kind", "item");
        cause.addProperty("missing", "nethers_exoticism:ramboutan_planks");
        cause.addProperty("missing_mod", false);
        cause.addProperty("file_mod", false);
        ModLogExplainer.Reason r = ModLogExplainer.ofLine(ModErrorCategory.RECIPE_MISSING_ITEM, cause, "", "kubejs", null,
                KnownModIds.of(installed));
        assertEquals(ModLogExplainer.PACK_MISSING_MOD, r.kind());
        assertEquals("nethers_exoticism", r.group());
        assertEquals("fix_this", ModLogExplainer.verdictOf(r.kind()));
    }

    @Test
    void aModThatShipsExtrasForAMissingModIsSafeToIgnore() {
        JsonObject cause = new JsonObject();
        cause.addProperty("kind", "recipe");
        cause.addProperty("file", "create_things_and_misc:jaboticaba_sail_craft");
        cause.addProperty("missing_kind", "item");
        cause.addProperty("missing", "nethers_exoticism:jaboticaba_planks");
        cause.addProperty("missing_mod", false);
        cause.addProperty("file_mod", true);
        ModLogExplainer.Reason r = ModLogExplainer.ofLine(ModErrorCategory.RECIPE_MISSING_ITEM, cause, "", "create_things_and_misc",
                null, KnownModIds.of(installed));
        assertEquals(ModLogExplainer.EXTRAS_MISSING_MOD, r.kind());
        assertEquals("nethers_exoticism", r.group());
    }

    @Test
    void aRowFromBeforeBeta3GetsItsReasonFromItsStoredFiles() {
        JsonObject old = new JsonObject();
        old.addProperty("mod_id", "railways");
        old.addProperty("total", 246);
        old.addProperty("top_category", "loot_parse");
        JsonObject cats = new JsonObject();
        cats.addProperty("loot_parse", 246);
        old.add("by_category", cats);
        JsonArray files = new JsonArray();
        for (String id : List.of("track_byg_embur", "track_tfc_oak", "track_quark_oak")) {
            JsonObject f = new JsonObject();
            f.addProperty("kind", "loot table");
            f.addProperty("file", "railways:blocks/" + id);
            f.addProperty("file_mod", true);
            f.addProperty("missing_kind", "item");
            f.addProperty("missing", "railways:" + id);
            f.addProperty("missing_mod", true);
            files.add(f);
        }
        old.add("data_files", files);
        old.addProperty("data_files_over", true);
        ModLogExplainer.stamp(old, KnownModIds.of(installed), null);
        assertEquals("extras_missing_mod", old.get("reason_kind").getAsString());
        assertEquals(246, old.getAsJsonObject("reason_counts").get("extras_missing_mod").getAsInt());
    }

    @Test
    void mergingTwoScansAddsTheCounts() {
        JsonArray a = scan();
        JsonArray b = scan();
        JsonObject cache = new JsonObject();
        JsonObject block = new JsonObject();
        block.add("entries", a);
        cache.add("mod_log_errors", block);
        JsonArray merged = ModWriters.mergeModLogErrors(cache, b);
        JsonObject railways = row(merged, "railways");
        assertEquals(492, count(railways, "extras_missing_mod"));
        assertEquals(492, railways.get("total").getAsInt());
    }

    @Test
    void theSummaryCountsModsPerVerdict() {
        JsonObject s = ModLogExplainer.summarize(scan());
        assertEquals(1, s.get("needs_action").getAsInt());
        assertTrue(s.get("worth_a_look").getAsInt() >= 5, s.toString());
        assertTrue(s.get("safe_to_ignore").getAsInt() >= 5, s.toString());
        assertEquals(s.get("mods").getAsInt(), s.get("needs_action").getAsInt() + s.get("worth_a_look").getAsInt()
                + s.get("safe_to_ignore").getAsInt());
    }

    // Beta.4 task 2.10: the steps of a many-file row point at Technical details instead of listing ids.
    @Test
    void manyFileStepsHoldNoRegistryIds() {
        JsonArray kept = new JsonArray();
        for (int i = 0; i < 40; i++) {
            JsonObject file = new JsonObject();
            file.addProperty("kind", "recipe");
            file.addProperty("file", "create_connected:recipes/r" + i + ".json");
            file.addProperty("missing", "create:thing_" + i);
            file.addProperty("missing_kind", "item");
            kept.add(file);
        }
        JsonObject row = new JsonObject();
        row.add("data_files", kept);
        row.addProperty("data_files_over", true);
        row.addProperty("data_files_over_count", 17);
        java.util.List<String> steps = ModLogCause.issueSteps("create_connected", ModErrorCategory.RECIPE_MISSING_ITEM, row, false);
        assertEquals(3, steps.size(), steps.toString());
        assertTrue(steps.get(1).startsWith("The files are listed under Technical details."), steps.get(1));
        for (String step : steps) {
            assertFalse(step.matches("(?s).*\\b[a-z0-9_]+:[a-z0-9_/.]+.*"), "registry id inline: " + step);
        }
    }

    @Test
    void severalFilesWithOneReasonAlsoPointAtTechnicalDetails() {
        JsonArray kept = new JsonArray();
        for (int i = 0; i < 3; i++) {
            JsonObject file = new JsonObject();
            file.addProperty("kind", "loot table");
            file.addProperty("file", "railways:loot/t" + i + ".json");
            kept.add(file);
        }
        JsonObject row = new JsonObject();
        row.add("data_files", kept);
        java.util.List<String> steps = ModLogCause.issueSteps("railways", ModErrorCategory.RECIPE_MISSING_ITEM, row, false);
        assertTrue(steps.get(1).startsWith("The files are listed under Technical details."), steps.toString());
        assertFalse(steps.get(1).contains("railways:"), steps.get(1));
    }
}
