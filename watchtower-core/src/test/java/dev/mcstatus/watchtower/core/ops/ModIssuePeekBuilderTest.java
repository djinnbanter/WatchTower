package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModIssuePeekBuilderTest {

    @Test
    void excludesClientNoiseAndSortsBySeverity() {
        JsonArray errors = new JsonArray();
        JsonObject noise = new JsonObject();
        noise.addProperty("mod_id", "client_noise");
        noise.addProperty("total", 50);
        errors.add(noise);

        JsonObject critical = new JsonObject();
        critical.addProperty("mod_id", "broken_mod");
        critical.addProperty("total", 2);
        critical.addProperty("top_category", "mod_load_failed");
        errors.add(critical);

        JsonObject minor = new JsonObject();
        minor.addProperty("mod_id", "noisy_mod");
        minor.addProperty("total", 20);
        minor.addProperty("top_category", "logger_error");
        errors.add(minor);

        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(errors, limits());
        assertEquals(2, peek.size());
        assertEquals("broken_mod", peek.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertFalse(peek.get(0).getAsJsonObject().get("id").getAsString().contains("client_noise"));
    }

    /** R11 T10: the peek entry id stays MOD-<mod>. The Desk and the old-key migration read it. */
    @Test
    void modPeekEventIdStays() {
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "create");
        row.addProperty("total", 2);
        JsonObject entry = ModIssuePeekBuilder.buildPeekEntry(row, limits());
        assertEquals("MOD-create", entry.get("id").getAsString());
        assertFalse(entry.has("issue_id"));
    }

    @Test
    void populatesInstallHintForSevereCategoriesOnly() {
        JsonObject engineRow = new JsonObject();
        engineRow.addProperty("mod_id", "watchtower");
        engineRow.addProperty("total", 1);
        engineRow.addProperty("top_category", "engine_packaging");
        JsonObject byCat = new JsonObject();
        byCat.addProperty("engine_packaging", 1);
        engineRow.add("by_category", byCat);

        JsonObject engineEntry = ModIssuePeekBuilder.buildPeekEntry(engineRow, 0, limits(), Set.of(), null);
        assertTrue(engineEntry.has("install_hint"));
        assertFalse(engineEntry.get("install_hint").getAsString().isBlank());

        JsonObject minorRow = new JsonObject();
        minorRow.addProperty("mod_id", "somemod");
        minorRow.addProperty("total", 2);
        minorRow.addProperty("top_category", "recipe_missing_item");
        JsonObject minorCats = new JsonObject();
        minorCats.addProperty("recipe_missing_item", 2);
        minorRow.add("by_category", minorCats);

        JsonObject minorEntry = ModIssuePeekBuilder.buildPeekEntry(minorRow, 0, limits(), Set.of("somemod"), null);
        assertFalse(minorEntry.has("install_hint"));
    }

    @Test
    void populatesParentModAndParentNoteForNonQuietVersionMismatch() {
        JsonArray installed = new JsonArray();
        JsonObject parent = new JsonObject();
        parent.addProperty("id", "thirst");
        parent.addProperty("display_name", "Thirst Was Taken");
        parent.addProperty("version", "1.3.0");
        installed.add(parent);

        JsonObject quietRow = new JsonObject();
        quietRow.addProperty("mod_id", "thirstcanteen");
        quietRow.addProperty("total", 1);
        quietRow.addProperty("top_category", "mod_version_mismatch");
        JsonObject quietCats = new JsonObject();
        quietCats.addProperty("mod_version_mismatch", 1);
        quietRow.add("by_category", quietCats);

        JsonObject quietEntry = ModIssuePeekBuilder.buildPeekEntry(quietRow, 0, limits(), Set.of(), installed);
        assertFalse(quietEntry.has("parent_mod"));
        assertFalse(quietEntry.has("parent_note"));

        JsonObject severeRow = new JsonObject();
        severeRow.addProperty("mod_id", "thirstcanteen");
        severeRow.addProperty("total", 2);
        severeRow.addProperty("top_category", "mod_version_mismatch");
        JsonObject severeCats = new JsonObject();
        severeCats.addProperty("mod_version_mismatch", 1);
        severeCats.addProperty("logger_error", 1);
        severeRow.add("by_category", severeCats);

        JsonArray entries = ModIssuePeekBuilder.buildPeekEntries(
                arr(severeRow), 0, limits(), Set.of("thirst", "thirstcanteen"), installed);
        assertEquals(1, entries.size());
        JsonObject severeEntry = entries.get(0).getAsJsonObject();
        assertEquals("Thirst Was Taken", severeEntry.get("parent_mod").getAsString());
        assertTrue(severeEntry.get("parent_note").getAsString().contains("Thirst Was Taken"));
        assertTrue(severeEntry.get("parent_note").getAsString().contains("1.3.0"));
    }

    @Test
    void modLogCauseMergePreservesRecipesSamplesMetadataAndClearsBootOnly() {
        JsonObject kept = new JsonObject();
        kept.addProperty("mod_id", "create");
        kept.addProperty("top_category", "recipe_format");
        kept.addProperty("boot_only", true);
        kept.add("top_recipes", strings("a:r1", "a:r2", "a:r3", "a:r4"));
        kept.add("sample_lines", strings("line1", "line2", "line3", "line4", "line5", "line6", "line7"));

        JsonObject incoming = new JsonObject();
        incoming.addProperty("mod_id", "create");
        incoming.addProperty("top_category", "recipe_format");
        incoming.add("top_recipes", strings("a:r2", "a:r5", "a:r6"));
        incoming.add("sample_lines", strings("line3", "line8", "line9", "line10", "line11", "line12"));
        incoming.addProperty("explanation", "Bad recipe format");
        incoming.addProperty("worry_level", "monitor");
        incoming.addProperty("action_needed", false);

        ModLogCause.merge(kept, incoming, true);

        assertFalse(kept.has("boot_only"), "runtime row clears boot_only");
        assertEquals(5, kept.getAsJsonArray("top_recipes").size());
        assertEquals("a:r5", kept.getAsJsonArray("top_recipes").get(4).getAsString());
        assertEquals(10, kept.getAsJsonArray("sample_lines").size());
        assertEquals("line10", kept.getAsJsonArray("sample_lines").get(9).getAsString());
        assertEquals("Bad recipe format", kept.get("explanation").getAsString());
        assertEquals("monitor", kept.get("worry_level").getAsString());
        assertFalse(kept.get("action_needed").getAsBoolean());
    }

    private static JsonArray arr(JsonObject... objs) {
        JsonArray a = new JsonArray();
        for (JsonObject o : objs) {
            a.add(o);
        }
        return a;
    }

    private static JsonArray strings(String... values) {
        JsonArray a = new JsonArray();
        for (String v : values) {
            a.add(v);
        }
        return a;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
