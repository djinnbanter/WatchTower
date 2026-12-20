package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IssueCopyCommandsTest {

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void ramAdviceGivesAnXmxFlag() {
        JsonArray cmds = IssueCopyCommands.fromRamSizing(json(
                "{\"verdict\":\"under\",\"suggested_xmx_gb_min\":16,\"suggested_xmx_gb_max\":18}"));
        assertEquals(1, cmds.size());
        JsonObject c = cmds.get(0).getAsJsonObject();
        assertEquals("-Xmx16G", c.get("text").getAsString());
        assertEquals("jvm_flag", c.get("kind").getAsString());
        assertFalse(c.get("label").getAsString().isBlank());
    }

    @Test
    void noRamSuggestionGivesNoCommand() {
        assertEquals(0, IssueCopyCommands.fromRamSizing(json("{\"verdict\":\"right\"}")).size());
        assertEquals(0, IssueCopyCommands.fromRamSizing(null).size());
        assertEquals(0, IssueCopyCommands.fromRamSizing(json("{\"suggested_xmx_gb_min\":0}")).size());
    }

    @Test
    void tickingPositionGivesATeleport() {
        JsonArray cmds = IssueCopyCommands.fromTicking(json(
                "{\"kind\":\"block_entity\",\"type\":\"create:encased_fluid_pipe\",\"pos\":\"812, 64, -2210\",\"player\":false}"));
        assertEquals(1, cmds.size());
        JsonObject c = cmds.get(0).getAsJsonObject();
        assertEquals("/tp @s 812 64 -2210", c.get("text").getAsString());
        assertEquals("teleport", c.get("kind").getAsString());
    }

    @Test
    void noPositionOrOddPositionGivesNoCommand() {
        assertEquals(0, IssueCopyCommands.fromTicking(json("{\"kind\":\"entity\",\"type\":\"a:b\"}")).size());
        assertEquals(0, IssueCopyCommands.fromTicking(json("{\"type\":\"a:b\",\"pos\":\"1, 2\"}")).size());
        assertEquals(0, IssueCopyCommands.fromTicking(json("{\"type\":\"a:b\",\"pos\":\"1, 2, @a\"}")).size());
        assertEquals(0, IssueCopyCommands.fromTicking(null).size());
    }

    @Test
    void noCommandHoldsAPlayerNameAndOnlyTheAllowedKindsAppear() {
        JsonObject ticking = json("{\"kind\":\"entity\",\"type\":\"minecraft:player\",\"pos\":\"10, 70, -4\","
                + "\"player\":true,\"player_name\":\"Steve_99\"}");
        JsonArray all = IssueCopyCommands.merge(IssueCopyCommands.fromTicking(ticking),
                IssueCopyCommands.fromRamSizing(json("{\"suggested_xmx_gb_min\":12}")));
        assertEquals(2, all.size());
        Set<String> kinds = Set.of("jvm_flag", "teleport");
        for (JsonElement el : all) {
            JsonObject c = el.getAsJsonObject();
            assertFalse(c.toString().contains("Steve_99"), c.toString());
            assertTrue(kinds.contains(c.get("kind").getAsString()));
            assertFalse(c.get("text").getAsString().contains("/kill"));
        }
    }
}
