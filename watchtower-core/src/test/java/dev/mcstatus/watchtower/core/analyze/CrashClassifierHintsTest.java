package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every crash fix hint comes from a rulebook text key. A marker book proves the Java holds no wording of its own. */
class CrashClassifierHintsTest {

    @AfterEach
    void restore() {
        RulebookText.install(RulebookService.builtin().current());
    }

    /** Installs text where every {@code text.crash.hint.*} and {@code text.crash.external_kill.*} id says "S:" plus the id. */
    static void installMarkers() {
        Map<String, String> text = new HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.crash.hint.") || id.startsWith("text.crash.external_kill.")
                    || id.startsWith("text.issue.external_kill_") || id.startsWith("text.issue.world.")) {
                text.put(id, "S:" + id);
            }
        }
        RulebookText.install(new Rulebook("t", "1", List.of(), Map.of(), Map.of(), text, Set.of()));
    }

    private static void allMarked(JsonArray hints) {
        assertTrue(hints.size() > 0);
        hints.forEach(e -> assertTrue(e.getAsString().startsWith("S:text.crash.hint."), e.getAsString()));
    }

    @Test
    void hintsComeFromTextKeys() {
        installMarkers();
        allMarked(CrashClassifier.hintsOom("native"));
        allMarked(CrashClassifier.hintsOom("heap"));
        allMarked(CrashClassifier.hintsExternalKillOom());
        allMarked(CrashClassifier.hintsExternalKillPanel(true));
        allMarked(CrashClassifier.hintsExternalKillPanel(false));
        allMarked(CrashClassifier.hintsWatchdogPregen("somemod"));
        allMarked(CrashClassifier.hintsWatchdog());
        JsonObject details = new JsonObject();
        details.addProperty("create_issue", CrashClassifier.CREATE_ISSUE_CONTRAPTION);
        allMarked(CrashClassifier.hintsMod("create", "create", details, null, ""));
        allMarked(CrashClassifier.hintsMod("othermod", "othermod", new JsonObject(), null, ""));
    }

    private static JsonArray clientMods(String... ids) {
        JsonArray mods = new JsonArray();
        for (String id : ids) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            m.addProperty("side_score", "likely_removable");
            mods.add(m);
        }
        return mods;
    }

    /** The row the report builds: classification fields with details flattened in. */
    private static JsonObject rowOf(CrashClassifier.Classification c) {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", c.failureKind());
        row.addProperty("primary_mod_id", c.primaryModId());
        c.details().entrySet().forEach(e -> row.add(e.getKey(), e.getValue()));
        row.add("fix_hints", c.fixHints());
        return row;
    }

    private static final String NEEDS = "Mod lighty requires neoforge 21.1.0 or above\n\tCurrently, neoforge is 20.4.1";

    /** The log proves one failed mod. The other client-only mods on the server did not fail, so no step removes them. */
    @Test
    void onlyTheFailedClientModIsNamed() {
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                clientMods("iris", "sodium", "lighty", "extremesoundmuffler", "euphoria_patcher"),
                dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.empty(), false);
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(NEEDS, null, ctx);
        assertFalse(c.details().has("client_only_mods"));
        JsonObject row = rowOf(c);
        assertEquals("Client-only mod on the server (lighty)", CrashFixWords.title(row));
        assertEquals("Remove lighty from the server's mods folder, then restart", CrashFixWords.fixHeadline(row));
        String words = c.fixHints() + CrashFixWords.title(row) + CrashFixWords.fixHeadline(row) + CrashFixWords.fixSteps(row);
        for (String other : new String[] {"iris", "sodium", "extremesoundmuffler", "euphoria_patcher"}) {
            assertFalse(words.contains(other), words);
        }
        assertEquals("Back up the server first.", c.fixHints().get(0).getAsString());
        assertEquals("Back up the server first", CrashFixWords.fixSteps(row).get(0));
    }

    @Test
    void clientOnlyListNotUsedWhenCrashModIsNotClientOnly() {
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                clientMods("iris", "sodium"),
                dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.empty(), false);
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod mymod requires neoforge 21.1.0 or above\n\tCurrently, neoforge is 20.4.1", null, ctx);
        assertFalse(c.details().has("client_only_mods"));
        String title = CrashFixWords.title(rowOf(c));
        assertFalse(title.contains("Client-only mod"), title);
        assertFalse(title.contains("iris"), title);
    }

    @Test
    void oneClientModWordingUnchanged() {
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                clientMods("lighty"),
                dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.empty(), false);
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(NEEDS, null, ctx);
        assertFalse(c.details().has("client_only_mods"));
        JsonObject row = rowOf(c);
        assertEquals("Client-only mod on the server (lighty)", CrashFixWords.title(row));
        assertEquals("Remove lighty from the server's mods folder, then restart", CrashFixWords.fixHeadline(row));
        assertEquals("Back up the server first.", c.fixHints().get(0).getAsString());
        assertTrue(c.fixHints().get(1).getAsString().startsWith("lighty is a client-only mod and does not belong"));
    }

    @Test
    void textChangesTheHints() {
        installMarkers();
        String first = CrashClassifier.hintsOom("heap").get(0).getAsString();
        assertEquals("S:text.crash.hint.oom_heap_1", first);
        RulebookText.install(RulebookService.builtin().current());
        assertFalse(CrashClassifier.hintsOom("heap").get(0).getAsString().startsWith("S:"));
    }
}
