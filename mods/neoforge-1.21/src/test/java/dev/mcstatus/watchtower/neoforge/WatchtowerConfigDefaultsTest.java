package dev.mcstatus.watchtower.neoforge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NeoForge classes are not on the test classpath, so these tests read the source
 * and pin the default the config writes for a new install.
 */
class WatchtowerConfigDefaultsTest {

    private static String source(String name) throws Exception {
        return Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/neoforge/" + name));
    }

    @Test
    void dashboardBindsToLocalhostByDefault() throws Exception {
        assertTrue(source("WatchtowerConfig.java").contains(".define(\"dashboardBindHost\", \"127.0.0.1\")"));
    }

    @Test
    void runtimeFallbackBindsToLocalhostWhenConfigIsNotLoaded() throws Exception {
        String src = source("NeoForgeModRuntimeConfig.java");
        int at = src.indexOf("String dashboardBindHost()");
        assertTrue(at > 0);
        assertTrue(src.substring(at, src.indexOf("dashboardPort()", at)).contains("return \"127.0.0.1\";"));
    }
}
