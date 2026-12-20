package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.Test;

/** R52 T7a fix round: a value equal to the current one is not a change, so an admin can resend the Desk form. */
class OutboundSettingsChangesTest {

    private static JsonObject body(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static final WatchtowerConf CONF = WatchtowerConf.parse(
            "MODRINTH_LOOKUP=true\nUPDATE_CHECK=false\nRULEBOOK_UPDATES=off\nINTEL_PACK_URL=https://p.example/a.json\n");

    @Test
    void resendingCurrentValuesIsNoChange() {
        assertFalse(OutboundSettings.changes(body("{\"updateCheck\":false,\"modrinthLookup\":true,"
                + "\"rulebookUpdates\":false,\"lookbackHours\":24}"), CONF));
        assertFalse(OutboundSettings.changes(body("{\"internetUse\":{\"UPDATE_CHECK\":false,"
                + "\"PLAYER_AVATARS\":false}}"), CONF));
        assertFalse(OutboundSettings.changes(body("{\"updateCheck\":null}"), CONF));
    }

    @Test
    void anyDifferenceIsAChange() {
        assertTrue(OutboundSettings.changes(body("{\"rulebookUpdates\":true}"), CONF));
        assertTrue(OutboundSettings.changes(body("{\"modrinthLookup\":false}"), CONF));
        assertTrue(OutboundSettings.changes(body("{\"internetUse\":{\"INTEL_PACK_URL\":\"\"}}"), CONF));
        assertTrue(OutboundSettings.changes(body("{\"internetUse\":{\"NOT_A_KEY\":true}}"), CONF));
        assertTrue(OutboundSettings.changes(body("{\"internetUse\":[]}"), CONF));
        assertTrue(OutboundSettings.changes(body("{\"updateCheck\":\"yes\"}"), CONF));
    }
}
