package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mod routes read fields from a body that may carry a wrong type. A bad body is a 400 (BadBody), never a 500.
 * The route handlers call exactly these parsers and the answer builder, so these tests cover what they do with a body.
 */
class ModRoutesBodyGuardTest {

    private static JsonObject body(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void includeNestedDefaultsToTrueAndSurvivesWrongTypes() {
        assertTrue(ModRoutes.includeNested(body("{}")));
        assertTrue(ModRoutes.includeNested(body("{\"include_nested\":null}")));
        assertTrue(ModRoutes.includeNested(body("{\"include_nested\":{}}")));
        assertFalse(ModRoutes.includeNested(body("{\"include_nested\":false}")));
    }

    @Test
    void ignoredDefaultsToTrueAndSurvivesWrongTypes() {
        assertTrue(ModRoutes.ignoredFlag(body("{}")));
        assertTrue(ModRoutes.ignoredFlag(body("{\"ignored\":null}")));
        assertTrue(ModRoutes.ignoredFlag(body("{\"ignored\":{}}")));
        assertFalse(ModRoutes.ignoredFlag(body("{\"ignored\":false}")));
    }

    @Test
    void findClassRejectsBadBodiesWith400NotAnException() throws Exception {
        for (String bad : new String[] {"{}", "{\"class\":null}", "{\"class\":{}}", "{\"class\":5}",
                "{\"class\":[\"a\"]}", "{\"class\":\"  \"}", "{\"class\":true}"}) {
            assertThrows(ModRoutes.BadBody.class, () -> ModRoutes.parseFindClass(body(bad)), bad);
        }
        ModRoutes.FindClassQuery ok = ModRoutes.parseFindClass(body("{\"class\":\"a.b.C\",\"include_nested\":{}}"));
        assertEquals("a.b.C", ok.className());
        assertTrue(ok.includeNested(), "a wrong-typed include_nested means true");
        assertFalse(ModRoutes.parseFindClass(body("{\"class\":\"a.b.C\",\"include_nested\":false}")).includeNested());
    }

    @Test
    void findPackageRejectsBadBodiesWith400() throws Exception {
        for (String bad : new String[] {"{}", "{\"package\":null}", "{\"package\":{}}", "{\"package\":7}",
                "{\"package\":\"a.b\",\"mode\":{}}", "{\"package\":\"a.b\",\"mode\":3}"}) {
            assertThrows(ModRoutes.BadBody.class, () -> ModRoutes.parseFindPackage(body(bad)), bad);
        }
        assertEquals("prefix", ModRoutes.parseFindPackage(body("{\"package\":\"a.b\"}")).mode());
        assertEquals("exact", ModRoutes.parseFindPackage(body("{\"package\":\"a.b\",\"mode\":\"exact\"}")).mode());
    }

    @Test
    void clientModIgnoreRejectsBadBodiesWith400() throws Exception {
        for (String bad : new String[] {"{}", "{\"mod_id\":null}", "{\"mod_id\":{}}", "{\"mod_id\":12}",
                "{\"mod_id\":\"x\",\"note\":{}}", "{\"mod_id\":\"x\",\"note\":4}"}) {
            assertThrows(ModRoutes.BadBody.class, () -> ModRoutes.parseClientModIgnore(body(bad)), bad);
        }
        ModRoutes.ClientModIgnoreQuery ok =
                ModRoutes.parseClientModIgnore(body("{\"mod_id\":\"x\",\"ignored\":{},\"note\":null}"));
        assertEquals("x", ok.modId());
        assertTrue(ok.ignored());
        assertEquals(null, ok.note());
        assertEquals("why", ModRoutes.parseClientModIgnore(body("{\"mod_id\":\"x\",\"note\":\"why\"}")).note());
        assertFalse(ModRoutes.parseClientModIgnore(body("{\"mod_id\":\"x\",\"ignored\":false}")).ignored());
    }

    @Test
    void findClassAnswerAlwaysCarriesMessageAndRefreshing() {
        JsonObject lookup = new JsonObject();
        lookup.add("matches", new JsonArray());
        lookup.addProperty("jar_count", 3);
        JsonObject answer = ModRoutes.findClassAnswer(lookup, true);
        assertEquals("Not found in 3 jars.", answer.get("message").getAsString());
        assertFalse(answer.get("refreshing").getAsBoolean());
        assertTrue(answer.get("from_cache").getAsBoolean());
        assertFalse(ModRoutes.findClassAnswer(new JsonObject(), false).has("from_cache"));
    }
}
