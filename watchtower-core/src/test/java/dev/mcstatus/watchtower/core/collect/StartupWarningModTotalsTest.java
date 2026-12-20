package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Beta.3 B2: the Startup page shows 24 sample lines, all of them Railways. The totals per mod are complete, so the page
 * can say "289 warnings from 12 mods". The lines are the AMP server's boot of 14 Dec 2026.
 */
class StartupWarningModTotalsTest {

    private static JsonObject profile() throws Exception {
        try (InputStream in = StartupWarningModTotalsTest.class.getResourceAsStream("/amp-evidence/amp-beta2-mod-errors.log")) {
            List<String> lines = List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).strip().split("\n"));
            return StartupProfileScanner.scan(lines, null);
        }
    }

    private static int modTotal(JsonObject p, String mod) {
        for (JsonElement e : p.getAsJsonArray("warning_mods")) {
            if (mod.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject().get("total").getAsInt();
            }
        }
        return -1;
    }

    @Test
    void theSamplesStayAtTwentyFourAndTheTotalsCoverEveryWarning() throws Exception {
        JsonObject p = profile();
        assertEquals(24, p.getAsJsonArray("warnings").size());
        assertEquals(246, modTotal(p, "railways"));
        assertEquals(16, modTotal(p, "create_connected"));
        assertEquals(9, modTotal(p, "createcasing"));
        assertEquals(6, modTotal(p, "create_enchantment_industry"));
        assertEquals(6, modTotal(p, "create_things_and_misc"));
        assertEquals(2, modTotal(p, "thirst"));
        assertEquals(1, modTotal(p, "createdeco"));
        assertEquals(1, modTotal(p, "unchipped"));
    }

    @Test
    void everyWarningIsCountedOnOneMod() throws Exception {
        JsonObject p = profile();
        int sum = 0;
        for (JsonElement e : p.getAsJsonArray("warning_mods")) {
            sum += e.getAsJsonObject().get("total").getAsInt();
        }
        assertEquals(p.get("warning_event_count").getAsInt(), sum);
        assertEquals(p.getAsJsonArray("warning_mods").size(), p.get("warning_mod_count").getAsInt());
        JsonObject lead = p.getAsJsonArray("warning_mods").get(0).getAsJsonObject();
        assertEquals("railways", lead.get("mod_id").getAsString());
        assertNotNull(lead.getAsJsonObject("by_kind").get("loot_parse"));
        assertTrue(p.getAsJsonArray("warning_mods").size() >= 9);
    }
}
