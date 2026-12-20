package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** A crash group offers a copyable /tp from the newest member that has a ticking position. Never a player name. */
class CrashGroupCopyCommandsTest {

    private static JsonArray arr(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    @Test
    void groupGetsATeleportFromItsNewestMemberWithAPosition() {
        // 1793000000 is newer than 1792000000
        JsonArray entries = arr("[{\"file\":\"crash-old.txt\",\"mtime\":1792000000,\"failure_kind\":\"ticking_entity\","
                + "\"ticking\":{\"kind\":\"entity\",\"type\":\"minecraft:player\",\"pos\":\"1, 2, 3\",\"player\":true,\"player_name\":\"Steve\"}},"
                + "{\"file\":\"crash-new.txt\",\"mtime\":1793000000,\"failure_kind\":\"ticking_entity\","
                + "\"ticking\":{\"kind\":\"block_entity\",\"type\":\"create:belt\",\"pos\":\"812, 64, -2210\",\"player\":false}}]");
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        JsonObject group = out.getAsJsonArray("groups").get(0).getAsJsonObject();
        JsonArray cmds = group.getAsJsonArray("copy_commands");
        assertEquals(1, cmds.size());
        assertEquals("/tp @s 812 64 -2210", cmds.get(0).getAsJsonObject().get("text").getAsString());
        assertEquals("teleport", cmds.get(0).getAsJsonObject().get("kind").getAsString());
        assertFalse(group.toString().contains("\"/tp @s 1 2 3\""));
    }

    @Test
    void groupWithoutAPositionHasNoCommands() {
        JsonArray entries = arr("[{\"file\":\"crash-a.txt\",\"mtime\":1793000000,\"failure_kind\":\"mod_load_dependency\"}]");
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        assertFalse(out.getAsJsonArray("groups").get(0).getAsJsonObject().has("copy_commands"));
    }
}
