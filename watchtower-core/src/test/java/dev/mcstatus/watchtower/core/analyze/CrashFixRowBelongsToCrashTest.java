package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * LL4 patch #3: a crash fix row belongs to the crash. A crash with a suspect mod never borrows another mod's
 * recommendation, and the fallback for a crash with no suspect needs a recommendation from the same block.
 * Also: the integration folder word is not a mod.
 */
class CrashFixRowBelongsToCrashTest {

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static JsonArray recs(String... rows) {
        JsonArray a = new JsonArray();
        for (String r : rows) {
            a.add(json(r));
        }
        return a;
    }

    private static final String PAIR_REC = "{\"mod_id\":\"examplemod\",\"category\":\"recipe_compat\","
            + "\"action\":\"pair_update\",\"action_detail\":\"Update both examplemod and otherpart.\","
            + "\"fix\":\"Update both.\",\"why\":\"w\"}";

    private static JsonObject run(String crashJson, JsonArray recs) {
        JsonObject crash = json(crashJson);
        JsonObject optional = new JsonObject();
        JsonArray summaries = new JsonArray();
        summaries.add(crash);
        optional.add("crash_summaries", summaries);
        FactsBuilder.enrichCrashModLinks(optional, recs);
        return crash;
    }

    @Test
    void crashWithASuspectDoesNotBorrowAnotherModsRow() {
        JsonObject c = run("{\"category\":\"mod\",\"suspect_mod_id\":\"realsuspect\"}", recs(PAIR_REC));
        assertFalse(c.has("mod_fix"), c.toString());
        assertFalse(c.has("linked_mod_id"));
    }

    @Test
    void crashWithAPrimaryModDoesNotBorrowEither() {
        JsonObject c = run("{\"category\":\"loader\",\"primary_mod_id\":\"realsuspect\"}", recs(PAIR_REC));
        assertFalse(c.has("mod_fix"), c.toString());
    }

    @Test
    void crashWithNoSuspectAndNoMatchingBlockGetsNoRow() {
        JsonObject c = run("{\"category\":\"mod\",\"plain_english\":\"The server stopped.\"}", recs(PAIR_REC));
        assertFalse(c.has("mod_fix"), c.toString());
    }

    @Test
    void crashWithNoSuspectGetsTheRowFromItsOwnBlock() {
        JsonObject c = run("{\"category\":\"mod\",\"stack_frames\":[\"examplemod.recipe.Gear.load\"]}",
                recs(PAIR_REC));
        assertEquals("examplemod", c.get("linked_mod_id").getAsString());
        assertEquals("pair_update", c.getAsJsonObject("mod_fix").get("action").getAsString());
    }

    @Test
    void recipeCompatPairCrashKeepsItsSteps() {
        JsonObject c = run("{\"category\":\"mod\",\"suspect_mod_id\":\"examplemod\"}", recs(PAIR_REC));
        assertEquals("pair_update", c.getAsJsonObject("mod_fix").get("action").getAsString());
        assertTrue(c.getAsJsonObject("mod_fix").get("action_detail").getAsString().contains("otherpart"));
    }

    private static final String QUIET_REC = "{\"mod_id\":\"pride\",\"category\":\"mod_version_mismatch\","
            + "\"fix\":\"If pride fails later, tell its author.\",\"why\":\"keeps loading\"}";

    @Test
    void aQuietAccessTransformerRowIsNeverACrashFixRow() {
        JsonObject withSuspect = run("{\"category\":\"mod\",\"suspect_mod_id\":\"pride\"}", recs(QUIET_REC));
        assertFalse(withSuspect.has("mod_fix"), withSuspect.toString());
        assertFalse(withSuspect.has("linked_mod_id"));
        JsonObject noSuspect = run("{\"category\":\"mod\",\"stack_frames\":[\"pride.Thing.load\"]}", recs(QUIET_REC));
        assertFalse(noSuspect.has("mod_fix"), noSuspect.toString());
    }

    private static final String CREATE_REC = "{\"mod_id\":\"create\",\"category\":\"mod_load_failed\","
            + "\"action\":\"update\",\"fix\":\"Update create.\",\"why\":\"w\"}";

    @Test
    void aShortModIdDoesNotMatchInsideAnotherWord() {
        JsonObject c = run("{\"category\":\"mod\",\"exception\":\"Created a world with the old format\"}",
                recs(CREATE_REC));
        assertFalse(c.has("mod_fix"), c.toString());
        JsonObject d = run("{\"category\":\"mod\",\"stack_frames\":[\"com.example.recreated.Foo.bar\"]}",
                recs(CREATE_REC));
        assertFalse(d.has("mod_fix"), d.toString());
    }

    @Test
    void aModIdMatchesAsAWholeWordInTheStackFrames() {
        JsonObject c = run("{\"category\":\"mod\",\"stack_frames\":[\"com.simibubi.create.Foo.bar\"]}",
                recs(CREATE_REC));
        assertEquals("create", c.get("linked_mod_id").getAsString());
    }

    @Test
    void generatedTextDoesNotCountAsTheCrashBlock() {
        JsonObject c = run("{\"category\":\"mod\",\"plain_english\":\"create failed to load\","
                + "\"fix_hints\":[\"Update create\"]}", recs(CREATE_REC));
        assertFalse(c.has("mod_fix"), c.toString());
    }

    // ---- integrationMod

    private static final String COMPAT_LINE = "[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: "
            + "Parsing error loading recipe examplemod:recipes/compat/gear";
    private static final String PAIR_LINE = "[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: "
            + "Parsing error loading recipe examplemod:recipes/otherpart/compat/gear";

    @Test
    void compatFolderWordIsNotAMod() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(COMPAT_LINE);
        assertNull(hit.relatedMod(), hit.toString());
        assertEquals(ModErrorCategory.RECIPE_FORMAT, hit.category());
    }

    @Test
    void relatedModMustBeInstalledWhenTheSetIsKnown() {
        ModErrorCategory.Hit missing = ModErrorCategory.classify(PAIR_LINE, Set.of("examplemod"), null);
        assertNull(missing.relatedMod(), missing.toString());
        ModErrorCategory.Hit present = ModErrorCategory.classify(PAIR_LINE, Set.of("examplemod", "otherpart"), null);
        assertEquals("otherpart", present.relatedMod());
        assertEquals(ModErrorCategory.RECIPE_COMPAT, present.category());
    }

    @Test
    void relatedModKeptWhenNoInstalledSetIsKnown() {
        assertEquals("otherpart", ModErrorCategory.classify(PAIR_LINE).relatedMod());
    }

    // Gson escapes a newline and '=' when a row is turned into text, so the match reads the real strings (N1).
    @Test
    void modIdRightAfterANewlineInTheExceptionStillMatches() {
        JsonObject c = run("{\"category\":\"mod\",\"exception\":\"Caused by: boom\ncreate.Foo failed\"}",
                recs(CREATE_REC));
        assertEquals("create", c.get("linked_mod_id").getAsString(), c.toString());
    }

    @Test
    void modIdRightAfterAnEqualsSignInAFrameStillMatches() {
        JsonObject c = run("{\"category\":\"mod\",\"stack_frames\":[\"mod=create.Foo.bar\"]}", recs(CREATE_REC));
        assertEquals("create", c.get("linked_mod_id").getAsString(), c.toString());
    }

    // ---- folder word followed by the mod (T6 bug): skip the folder word, take the next segment

    private static String line(String recipeId) {
        return "[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe " + recipeId;
    }

    @Test
    void integrationFolderThenModTakesTheMod() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line("connector:recipes/integration/emi/test_recipe"));
        assertEquals("emi", hit.relatedMod(), hit.toString());
        assertEquals(ModErrorCategory.RECIPE_COMPAT, hit.category());
    }

    @Test
    void compatFolderThenModTakesTheMod() {
        assertEquals("emi", ModErrorCategory.classify(line("connector:recipes/compat/emi/test_recipe")).relatedMod());
    }

    @Test
    void folderWordThenOnlyAFileNameIsNotAMod() {
        assertNull(ModErrorCategory.classify(line("connector:recipes/integration/test_recipe")).relatedMod());
        assertNull(ModErrorCategory.classify(line("connector:recipes/compat/test_recipe")).relatedMod());
    }

    @Test
    void modAfterTheFolderWordMustBeInstalledWhenTheSetIsKnown() {
        String id = "connector:recipes/integration/emi/test_recipe";
        assertNull(ModErrorCategory.classify(line(id), Set.of("connector"), null).relatedMod());
        assertEquals("emi", ModErrorCategory.classify(line(id), Set.of("connector", "emi"), null).relatedMod());
    }
}
