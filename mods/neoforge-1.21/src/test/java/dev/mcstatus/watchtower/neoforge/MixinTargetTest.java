package dev.mcstatus.watchtower.neoforge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Minecraft classes are not on this module's test classpath (moddev unitTest clashes with the slf4j pin and
 * breaks the test JVM start), so the target names cannot be checked by reflection here. This checks the wiring
 * that ships: the mixin config, its class list and the mixins block in the mod metadata.
 */
class MixinTargetTest {

    private static String resource(String name) throws IOException {
        try (InputStream in = MixinTargetTest.class.getResourceAsStream("/" + name)) {
            assertNotNull(in, name + " missing from the mod resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void mixinConfigListsBothMixinsAndIsOptional() throws IOException {
        JsonObject cfg = JsonParser.parseString(resource("watchtower.mixins.json")).getAsJsonObject();
        assertTrue(!cfg.get("required").getAsBoolean());
        assertTrue(cfg.get("injectors").getAsJsonObject().get("defaultRequire").getAsInt() == 0);
        JsonArray server = cfg.getAsJsonArray("server");
        String pkg = cfg.get("package").getAsString();
        for (String simple : new String[] {"MinecraftServerCrashMixin", "ServerWatchdogMixin"}) {
            assertTrue(server.toString().contains("\"" + simple + "\""), simple);
            String path = pkg.replace('.', '/') + "/" + simple + ".class";
            assertNotNull(MixinTargetTest.class.getResource("/" + path), path + " not compiled");
        }
    }

    @Test
    void modMetadataPointsAtTheMixinConfig() throws IOException {
        String toml = resource("META-INF/neoforge.mods.toml");
        assertTrue(toml.contains("[[mixins]]"));
        assertTrue(toml.contains("config = \"watchtower.mixins.json\""));
    }
}
