package dev.mcstatus.watchtower.core.brief;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** Fix round 2: the brief reads a named client-class row like the client_noise row. */
class BriefClientRowSitesTest {

    private static JsonObject optional(String rows) {
        JsonObject o = new JsonObject();
        o.add("mod_log_errors", JsonParser.parseString(rows));
        return o;
    }

    @Test
    void infoActionSumsNoiseAndNamedClientRows() {
        String info = BriefFormatters.fmtClientClassInfoAction(optional(
                "[{\"mod_id\":\"client_noise\",\"total\":3},"
                        + "{\"mod_id\":\"examplemod\",\"total\":4,\"by_category\":{\"client_on_server\":4}},"
                        + "{\"mod_id\":\"othermod\",\"total\":9,\"by_category\":{\"logger_error\":9}}]"));
        assertNotNull(info);
        assertTrue(info.contains("7"), info);
    }

    @Test
    void infoActionIsAbsentWithNoClientRows() {
        assertNull(BriefFormatters.fmtClientClassInfoAction(optional(
                "[{\"mod_id\":\"othermod\",\"total\":9,\"by_category\":{\"logger_error\":9}}]")));
    }
}
