package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules route lists the built-in crash rules. Files in config/watchtower/rules are not read. */
class RulesRoutesTest {

    @TempDir
    Path temp;

    @Test
    void listShowsOnlyTheBuiltinPackAndIgnoresFilesInTheRulesFolder() throws Exception {
        Path rules = temp.resolve("config/watchtower/rules");
        Files.createDirectories(rules);
        Files.writeString(rules.resolve("good.yaml"), "schema_version: 1\npack: { id: op-pack, priority: 100 }\n",
                StandardCharsets.UTF_8);
        Files.writeString(rules.resolve("broken.yaml"), "id: [not valid\n", StandardCharsets.UTF_8);
        JsonObject out = RulesRoutes.listJson(temp, true);
        for (JsonElement p : out.getAsJsonArray("packs")) {
            assertTrue(p.getAsJsonObject().get("builtin").getAsBoolean(), out.toString());
        }
        assertEquals(0, out.getAsJsonArray("warnings").size(), out.toString());
    }
}
