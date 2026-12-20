package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The two rulebook keys in POST /api/settings. {@code handleSettings} needs a running server, so it hands the
 * rulebook part to {@link RulebookSettingsKeys}; these tests drive that part and check the wiring.
 */
class RulebookSettingsKeysTest {

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void settingsWritesBothKeys() {
        JsonObject body = json("{\"rulebookUpdates\":true,\"rulebookSource\":\"official\"}");
        assertTrue(RulebookSettingsKeys.writes(body));
        String text = RulebookSettingsKeys.apply("LOOKBACK_HOURS=24\n", body);
        assertTrue(text.contains("RULEBOOK_UPDATES=on"));
        assertTrue(text.contains("RULEBOOK_SOURCE=official"));
        assertTrue(text.startsWith("LOOKBACK_HOURS=24"));
    }

    @Test
    void settingsOffWritesOneKey() {
        JsonObject body = json("{\"rulebookUpdates\":false}");
        assertTrue(RulebookSettingsKeys.writes(body));
        String before = "RULEBOOK_UPDATES=on\nRULEBOOK_SOURCE=official\n";
        String text = RulebookSettingsKeys.apply(before, body);
        assertEquals("RULEBOOK_UPDATES=off\nRULEBOOK_SOURCE=official\n", text);
    }

    @Test
    void badSourceIgnored() {
        JsonObject body = json("{\"rulebookSource\":\"other\"}");
        assertFalse(RulebookSettingsKeys.writes(body));
        assertEquals("A=1\n", RulebookSettingsKeys.apply("A=1\n", body));
        JsonObject number = json("{\"rulebookSource\":5,\"rulebookUpdates\":\"yes\"}");
        assertFalse(RulebookSettingsKeys.writes(number));
        assertEquals("A=1\n", RulebookSettingsKeys.apply("A=1\n", number));
    }

    @Test
    void builtinSourceIsAccepted() {
        JsonObject body = json("{\"rulebookSource\":\"builtin\"}");
        assertEquals("RULEBOOK_SOURCE=builtin" + System.lineSeparator(),
                RulebookSettingsKeys.apply("", body));
    }

    @Test
    void settingsGetShowsRulebookUpdates() {
        JsonObject out = new JsonObject();
        RulebookSettingsKeys.addTo(out, Map.of("RULEBOOK_UPDATES", "on"));
        assertTrue(out.get("rulebook_updates").getAsBoolean());
        JsonObject off = new JsonObject();
        RulebookSettingsKeys.addTo(off, Map.of());
        assertTrue(off.get("rulebook_updates").getAsBoolean(), "a missing key is the default, which is on");
        JsonObject other = new JsonObject();
        RulebookSettingsKeys.addTo(other, Map.of("RULEBOOK_UPDATES", "off"));
        assertFalse(other.get("rulebook_updates").getAsBoolean());
    }

    @Test
    void settingsGetShowsRulebookSourceOnlyWhenSet() {
        JsonObject unset = new JsonObject();
        RulebookSettingsKeys.addTo(unset, Map.of());
        assertFalse(unset.has("rulebook_source"), "the default builtin must not look like a chosen one");
        JsonObject blank = new JsonObject();
        RulebookSettingsKeys.addTo(blank, Map.of("RULEBOOK_SOURCE", "  "));
        assertFalse(blank.has("rulebook_source"));
        JsonObject official = new JsonObject();
        RulebookSettingsKeys.addTo(official, Map.of("RULEBOOK_SOURCE", " Official "));
        assertEquals("official", official.get("rulebook_source").getAsString());
        JsonObject builtin = new JsonObject();
        RulebookSettingsKeys.addTo(builtin, Map.of("RULEBOOK_SOURCE", "builtin"));
        assertEquals("builtin", builtin.get("rulebook_source").getAsString());
    }

    @Test
    void settingsGetSendsOnlyOfficialBuiltinOrCustom() {
        for (String odd : new String[] {"mirror", "ghp_abcdef1234567890", "custom", "Custom"}) {
            JsonObject out = new JsonObject();
            RulebookSettingsKeys.addTo(out, Map.of("RULEBOOK_SOURCE", odd));
            assertEquals("custom", out.get("rulebook_source").getAsString(), odd);
        }
    }

    @Test
    void settingsGetNeverEchoesAUrlSource() {
        JsonObject out = new JsonObject();
        RulebookSettingsKeys.addTo(out, Map.of("RULEBOOK_SOURCE", "https://user:tok3n@example.test/book.json?key=abc"));
        assertEquals("custom", out.get("rulebook_source").getAsString());
        assertFalse(out.toString().contains("tok3n"));
        assertFalse(out.toString().contains("example.test"));
    }

    @Test
    void handleSettingsUsesTheHelper() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        }
        String text = Files.readString(src, StandardCharsets.UTF_8);
        assertTrue(text.contains("RulebookSettingsKeys.apply(text, json)"));
        assertTrue(text.contains("RulebookSettingsKeys.writes(json)"));
        assertTrue(text.contains("RulebookSettingsKeys.addTo(out, map)"));
        assertTrue(text.contains("RulebookRoutes.reloadAfterSettings("),
                "a saved rulebook key must reach the live book");
    }

    @Test
    void theUpdateRouteWritesItsOwnAuditRow() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/RulebookRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/RulebookRoutes.java");
        }
        String text = Files.readString(src, StandardCharsets.UTF_8);
        int at = text.indexOf("new Route(\"/api/rulebook/update\",");
        int handler = at < 0 ? -1 : text.indexOf("RulebookRoutes::", at);
        String row = at >= 0 && handler > at ? text.substring(at, handler) : "";
        assertTrue(row.contains("true, true, true, false"),
                "the route records its own row, so the generic api_write row would double it");
    }

    @Test
    void templateHasTheRulebookLines() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerSetup.java");
        }
        String text = Files.readString(src, StandardCharsets.UTF_8);
        assertTrue(text.contains("RULEBOOK_UPDATES=on"));
        assertTrue(text.contains("RULEBOOK_PIN="));
        assertTrue(text.contains("RULEBOOK_SOURCE=official"));
        assertTrue(text.contains("# RULEBOOK_DEV_URL="));
    }
}
