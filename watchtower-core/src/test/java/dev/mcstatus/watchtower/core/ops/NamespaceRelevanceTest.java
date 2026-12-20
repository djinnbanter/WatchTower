package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LL5 Seam 5 + Patch 9: a mod-log row's severity reads which mods are loaded, not a blanket rank cut. */
class NamespaceRelevanceTest {

    private static final Set<String> LOADED = Set.of("alphamod", "betamod");

    private static final String LOOT_BROKEN = "[01Dec2026 10:00:00.000] [Worker-Main-3/ERROR]"
            + " [net.minecraft.world.level.storage.loot.LootDataType/]: Couldn't parse element"
            + " ResourceKey[minecraft:root / minecraft:loot_table]:alphamod:blocks/ore - Unknown registry key in"
            + " ResourceKey[minecraft:root / minecraft:item]: betamod:dust";
    private static final String LOOT_OPTIONAL = LOOT_BROKEN.replace("betamod:dust", "gamma:dust");
    private static final String RECIPE_BROKEN = "[01Dec2026 10:00:00.000] [Worker-Main-3/ERROR]"
            + " [net.minecraft.world.item.crafting.RecipeManager/]: Parsing error loading recipe alphamod:gear"
            + " com.google.gson.JsonSyntaxException: Missing ingredient";

    private static JsonObject row(String mod, String category, String sample) {
        return row(mod, category, sample, null);
    }

    /** A row as ModLogAnalyzer writes it: data_files holds the game record of the file, with the id it missed. */
    private static JsonObject row(String mod, String category, String sample, String missing) {
        JsonObject r = new JsonObject();
        JsonArray files = new JsonArray();
        JsonObject file = new JsonObject();
        file.addProperty("file", mod + ":x");
        if (missing != null) {
            file.addProperty("missing", missing);
        } else {
            file.addProperty("form", true);
        }
        files.add(file);
        r.add("data_files", files);
        r.addProperty("mod_id", mod);
        r.addProperty("total", 1);
        r.addProperty("top_category", category);
        r.addProperty("sample_line", sample);
        return r;
    }

    private static String severity(JsonObject row, Set<String> loaded) {
        JsonArray rows = new JsonArray();
        rows.add(row);
        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(rows, 0, limits(), loaded);
        return peek.get(0).getAsJsonObject().get("severity").getAsString();
    }

    @Test
    void brokenDataOfAnInstalledModIsAWarning() {
        assertFalse(NamespaceRelevance.isBenignOptionalNoise(LOOT_BROKEN, LOADED));
        assertEquals("warning", severity(row("alphamod", "loot_parse", LOOT_BROKEN, "betamod:dust"), LOADED));
        assertEquals("warning", severity(row("alphamod", "recipe_format", RECIPE_BROKEN), LOADED));
    }

    @Test
    void entryOfAModThatIsNotLoadedIsOptionalNoise() {
        assertTrue(NamespaceRelevance.isBenignOptionalNoise(LOOT_OPTIONAL, LOADED));
        assertEquals("info", severity(row("alphamod", "loot_parse", LOOT_OPTIONAL, "gamma:dust"), LOADED));
    }

    @Test
    void skipPhrasesAreOptionalNoise() {
        assertTrue(NamespaceRelevance.isBenignOptionalNoise(RECIPE_BROKEN + " conditions not met", LOADED));
        assertTrue(NamespaceRelevance.isBenignOptionalNoise(
                "[x/ERROR] [RecipeManager/]: Parsing error loading recipe modid:example", LOADED));
    }

    @Test
    void noModListNeverHidesAnUnknownNamespace() {
        assertFalse(NamespaceRelevance.isBenignOptionalNoise(LOOT_OPTIONAL, null));
        assertFalse(NamespaceRelevance.isBenignOptionalNoise(LOOT_OPTIONAL, Set.of()));
        assertEquals("warning", severity(row("alphamod", "loot_parse", LOOT_OPTIONAL, "gamma:dust"), null));
        assertEquals("warning", severity(row("alphamod", "loot_parse", LOOT_OPTIONAL, "gamma:dust"), Set.of()));
    }

    @Test
    void gameAndLoaderNamespacesAreAlwaysLoaded() {
        String vanilla = LOOT_BROKEN.replace("betamod:dust", "minecraft:dust");
        assertFalse(NamespaceRelevance.isBenignOptionalNoise(vanilla, LOADED));
        assertFalse(NamespaceRelevance.isBenignOptionalNoise(vanilla.replace("minecraft:dust", "c:ingots/tin"), LOADED));
    }

    @Test
    void accessTransformerWarningStaysInfo() {
        String at = "[01Dec2026 10:00:00.000] [main/WARN] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]:"
                + " Access transformer file META-INF/accesstransformer.cfg provided by mod alphamod does not exist!";
        assertEquals("info", severity(row("alphamod", "logger_error", at), LOADED));
        assertEquals("info", severity(row("alphamod", "recipe_format", at), LOADED));
    }

    @Test
    void quoteWithNoGameRecordStaysInfo() {
        JsonObject quote = row("alphamod", "loot_parse", LOOT_BROKEN);
        quote.remove("data_files");
        assertEquals("info", severity(quote, LOADED));
    }

    @Test
    void failedLoadStaysCritical() {
        assertEquals("critical", severity(row("alphamod", "mod_load_failed", LOOT_OPTIONAL), LOADED));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
