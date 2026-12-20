package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** LL4 task 14: a crash row shows no config path that leaves the server folder. Twin of ll4Task14.test.mjs. */
class Ll4Task14CrashConfigTest {

    private static CrashClassifier.Classification of(String path) {
        return CrashClassifier.classifyServerConfig("net.neoforged.fml.config.ConfigTracker$ConfigLoadingException:"
                + " Failed loading config file " + path + " of type SERVER for modid alphamod\n"
                + "Caused by: com.electronwill.nightconfig.core.io.ParsingException: x\n", null);
    }

    @Test
    void aPathOutsideTheServerFolderIsNotShown() {
        for (String p : List.of("../../x/alpha.toml", "a/../../x.toml", "/etc/x/alpha.toml", "C:/Users/x/alpha.toml",
                "C:\\x\\alpha.toml", "..\\x\\alpha.toml")) {
            CrashClassifier.Classification c = of(p);
            String all = c.fixHints() + " " + c.details();
            assertFalse(all.contains("alpha.toml") || all.contains("x.toml"), all);
            assertFalse(all.contains("move it"), all);
            assertTrue(c.fixHints().get(0).getAsString().startsWith("Back up the server first."), all);
        }
    }

    @Test
    void aPathInTheServerFolderIsShown() {
        String all = of("alphamod-server.toml").fixHints().toString();
        assertTrue(all.contains("alphamod-server.toml") && all.contains("move it"), all);
    }

    private static final String RECREATE = "java.lang.RuntimeException: Failed to recreate config file supplementaries-common.toml of type COMMON for modid supplementaries\nCaused by: java.nio.file.AccessDeniedException: config/supplementaries-common.toml";
    private static final String CREATE_DEFAULT = "java.lang.RuntimeException: Failed to create default config file examplemod-server.toml of type SERVER for modid examplemod\nCaused by: java.io.IOException: No space left on device";
    private static final String RECREATE_WARN = "[22Sep2026 15:52:01.227] [modloading-worker-0/WARN] [net.neoforged.fml.config.ConfigTracker/CONFIG]: Failed to load config supplementaries-common.toml: com.electronwill.nightconfig.core.io.ParsingException: Invalid bare key: '='. Attempting to recreate";

    @Test
    void neoForgeRecreateFailureIsNarrated() {
        CrashClassifier.Classification c = CrashClassifier.classifyServerConfig(RECREATE, null, Set.of("supplementaries"));
        assertNotNull(c);
        assertEquals(CrashClassifier.FK_MOD_LOAD_CONFIG, c.failureKind());
        assertEquals("supplementaries-common.toml", c.details().get("config_file").getAsString());
        assertEquals("COMMON", c.details().get("config_type").getAsString());
        assertFalse(c.fixHints().toString().contains("ParsingException"), c.fixHints().toString());
    }

    @Test
    void neoForgeCreateDefaultFailureIsNarrated() {
        CrashClassifier.Classification c = CrashClassifier.classifyServerConfig(CREATE_DEFAULT, null, Set.of("examplemod"));
        assertNotNull(c);
        assertEquals(CrashClassifier.FK_MOD_LOAD_CONFIG, c.failureKind());
        assertEquals("examplemod-server.toml", c.details().get("config_file").getAsString());
        assertEquals("SERVER", c.details().get("config_type").getAsString());
    }

    @Test
    void recreateWarnLineIsNotNarrated() {
        assertNull(CrashClassifier.classifyServerConfig(RECREATE_WARN, null, Set.of("supplementaries")));
    }

    @Test
    void forgeClientTypeIsRead() {
        CrashClassifier.Classification c = CrashClassifier.classifyServerConfig(
                "net.minecraftforge.fml.config.ConfigFileTypeHandler$ConfigLoadingException: Failed loading config file modelfix-client.toml of type CLIENT for modid modelfix\n"
                        + "Caused by: com.electronwill.nightconfig.core.io.ParsingException: x\n", null, Set.of("modelfix"));
        assertNotNull(c);
        assertEquals("CLIENT", c.details().get("config_type").getAsString());
    }
}
