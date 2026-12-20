package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.collect.mods.ModSideScorer;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

/** MN1 task 6, fix round 1 item 3: a named client-class row is handled like the client_noise row at every site. */
class ClientOnlyRowSitesTest {

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    static final String NAMED =
            "{\"mod_id\":\"examplemod\",\"total\":4,\"by_category\":{\"client_on_server\":4},"
                    + "\"top_category\":\"client_on_server\",\"sample_line\":\"cls\"}";
    static final String MIXED =
            "{\"mod_id\":\"examplemod\",\"total\":4,\"by_category\":{\"client_on_server\":3,\"mod_load_failed\":1},"
                    + "\"top_category\":\"client_on_server\"}";

    @Test
    void predicateSeesNoiseRowAndNamedRowButNotMixedOrOrdinaryRows() {
        assertTrue(ModErrorCategory.isClientOnlyRow(json("{\"mod_id\":\"client_noise\",\"total\":2}")));
        assertTrue(ModErrorCategory.isClientOnlyRow(json(NAMED)));
        assertFalse(ModErrorCategory.isClientOnlyRow(json(MIXED)));
        assertFalse(ModErrorCategory.isClientOnlyRow(json("{\"mod_id\":\"create\",\"by_category\":{\"logger_error\":2}}")));
        assertFalse(ModErrorCategory.isClientOnlyRow(json("{\"mod_id\":\"create\"}")));
        assertFalse(ModErrorCategory.isClientOnlyRow(null));
    }

    @Test
    void peekSkipsNamedClientRow() {
        JsonArray errors = new JsonArray();
        errors.add(json(NAMED));
        errors.add(json("{\"mod_id\":\"broken_mod\",\"total\":2,\"top_category\":\"mod_load_failed\"}"));
        JsonArray peek = ModIssuePeekBuilder.buildPeekEntries(errors,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertEquals(1, peek.size());
        assertEquals("broken_mod", peek.get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void sideScorerCountsNamedClientRowAsClientWarnings() {
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        mods.add(json("{\"id\":\"modmenu\",\"version\":\"1.0\"}"));
        optional.add("mods", mods);
        JsonArray errors = new JsonArray();
        errors.add(json("{\"mod_id\":\"client_noise\",\"total\":2}"));
        errors.add(json(NAMED));
        optional.add("mod_log_errors", errors);
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "",
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertEquals(6, optional.getAsJsonObject("client_only_mods_summary").get("client_warning_count").getAsInt());
    }

    @Test
    void glanceWordsNamedClientRowAsClientOnly() {
        String line = BriefFormatters.fmtModLogErrorsGlance(json("{\"mod_log_errors\":[" + NAMED + "]}"));
        assertEquals(BriefFormatters.fmtModLogErrorsGlance(json(
                "{\"mod_log_errors\":[{\"mod_id\":\"client_noise\",\"total\":4}]}")), line);
    }
}
