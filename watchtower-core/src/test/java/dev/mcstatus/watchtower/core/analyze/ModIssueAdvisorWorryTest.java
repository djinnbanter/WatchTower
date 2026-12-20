package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

/** Pins the worry words of the two "informational" categories, so the one-chain tidy cannot move either. */
class ModIssueAdvisorWorryTest {

    private static JsonObject recFor(ModErrorCategory category, int categoryCount, int total) {
        JsonObject cats = new JsonObject();
        cats.addProperty(category.id(), categoryCount);
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "examplemod");
        row.addProperty("total", total);
        row.add("by_category", cats);
        JsonArray errors = new JsonArray();
        errors.add(row);
        JsonObject optional = new JsonObject();
        optional.add("mod_log_errors", errors);
        return ModIssueAdvisor.analyze(optional, LimitResolver.bookOnly(RulebookService.builtin().current()))
                .recommendations().get(0).getAsJsonObject();
    }

    @Test
    void versionMismatchIsInformationalAndNeedsNoAction() {
        JsonObject rec = recFor(ModErrorCategory.MOD_VERSION_MISMATCH, 1, 1);
        assertEquals("informational", rec.get("worry_level").getAsString());
        assertEquals(false, rec.get("action_needed").getAsBoolean());
    }

    @Test
    void clientOnServerIsInformationalAndNeedsNoAction() {
        JsonObject rec = recFor(ModErrorCategory.CLIENT_ON_SERVER, 1, 1);
        assertEquals("informational", rec.get("worry_level").getAsString());
        assertEquals(false, rec.get("action_needed").getAsBoolean());
        assertEquals(ModErrorCategory.CLIENT_ON_SERVER_WORRY, rec.get("should_worry").getAsString());
    }
}
