package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every startup row carries its own title and detail. The expected words are the ones the Desk catalogue held before
 * sprint R64 task 8a deleted it, copied here word for word.
 */
class StartupWarningsTest {

    @AfterEach
    void restore() {
        RulebookText.install(RulebookService.builtin().current());
    }

    private static final String[][] WARNINGS = {
            {"recipe_parse", "Parsing error loading recipe", "Recipe parse failure",
                    "A recipe failed to load during boot — often a datapack or mod recipe JSON issue."},
            {"registry_missing", "is not found from registry", "Missing registry entry",
                    "Something referenced an item, block, or entity that is not registered (missing mod or bad datapack)."},
            {"loot_parse", "Couldn't parse element ResourceKey", "Loot table parse failure",
                    "A loot table or datapack element could not be parsed while the world was loading."},
            {"postprocessing_spam", "Trying to mark a block for PostProcessing", "World post-processing spam",
                    "The server repeatedly tried to mark chunks for post-processing — usually noisy, rarely fatal."},
            {"client_on_server", "Attempted to load class net/minecraft/client", "Client class on dedicated server",
                    "A jar tried to load client-only Minecraft classes on the dedicated server."},
    };

    /** kind, title, base detail. */
    private static final String[][] ERRORS = {
            {"mod_corrupt", "Missing or unreadable file",
                    "The log says that a file of this mod does not exist or cannot be read."},
            {"mod_runtime", "Runtime mod failure", "The mod threw errors while initializing or running at startup."},
            {"mod_load_failed", "Mod failed to load", "NeoForge reported this mod failed to load."},
            {"mod_load_dependency", "Missing dependency", "A required dependency was missing or incompatible."},
            {"mod_load_script", "Script load failure", "A KubeJS/script pack failed while loading."},
            {"loot_parse", "Loot parse failure", "WatchTower classified a serious boot-time mod error from the log."},
            {"recipe_missing_item", "Recipe issue", "WatchTower classified a serious boot-time mod error from the log."},
            {"recipe_format", "Recipe issue", "WatchTower classified a serious boot-time mod error from the log."},
            {"recipe_compat", "Recipe issue", "WatchTower classified a serious boot-time mod error from the log."},
            {"something_else", "something else", "WatchTower classified a serious boot-time mod error from the log."},
    };

    private static final String BLOCKING = " Marked blocking because the server may not have reached Done! cleanly.";
    private static final String NON_BLOCKING = " Non-blocking — the server still reached Done!.";

    @Test
    void everyKindCarriesCatalogueWords() {
        for (String[] w : WARNINGS) {
            Map<String, Integer> counts = StartupWarnings.newCounter();
            List<JsonObject> samples = StartupWarnings.newSampleList();
            StartupWarnings.noteLine("[x] " + w[1] + " here", counts, samples, 5);
            assertEquals(1, samples.size(), w[0]);
            assertEquals(w[2], samples.get(0).get("title").getAsString(), w[0]);
            assertEquals(w[3], samples.get(0).get("detail").getAsString(), w[0]);
            JsonArray grouped = StartupWarnings.toJsonArray(counts);
            assertEquals(1, grouped.size(), w[0]);
            assertEquals(w[2], grouped.get(0).getAsJsonObject().get("title").getAsString(), w[0]);
            assertEquals(w[3], grouped.get(0).getAsJsonObject().get("detail").getAsString(), w[0]);
        }
        for (String[] e : ERRORS) {
            assertEquals(e[1], StartupProfileScanner.errorTitle(e[0]), e[0]);
            assertEquals(e[2] + BLOCKING, StartupProfileScanner.errorDetail(e[0], true), e[0]);
            assertEquals(e[2] + NON_BLOCKING, StartupProfileScanner.errorDetail(e[0], false), e[0]);
        }
        assertEquals("Mod load issue", StartupProfileScanner.errorTitle(null));
    }

    @Test
    void wordsComeFromTextKeys() {
        Map<String, String> text = new HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.startup.")) {
                text.put(id, "S:" + id);
            }
        }
        RulebookText.install(new Rulebook("t", "1", new ArrayList<>(), Map.of(), Map.of(), text, Set.of()));
        for (String[] w : WARNINGS) {
            assertEquals("S:text.startup.warning." + w[0] + ".title", StartupWarnings.title(w[0]));
            assertEquals("S:text.startup.warning." + w[0] + ".detail", StartupWarnings.detail(w[0]));
        }
        assertEquals("S:text.startup.error.mod_corrupt.title", StartupProfileScanner.errorTitle("mod_corrupt"));
        assertEquals("S:text.startup.error.recipe.title", StartupProfileScanner.errorTitle("recipe_format"));
        assertTrue(StartupProfileScanner.errorDetail("mod_runtime", true).startsWith("S:text.startup.error.blocking"));
    }
}
