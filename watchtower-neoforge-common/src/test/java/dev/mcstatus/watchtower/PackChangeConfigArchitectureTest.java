package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackChangeConfigArchitectureTest {

    @Test
    void configRoutesDelegate() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/ModRoutes.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String http = Files.readString(path);
        int configs = http.indexOf("private static void handleModsConfigs(");
        int undo = http.indexOf("private static void handleModsConfigsUndo");
        int next = http.indexOf("private static void handleModsMutateStatus");
        String configsMethod = http.substring(configs, undo);
        String undoMethod = http.substring(undo, next);
        assertTrue(configsMethod.contains("ModMutateHttp.handleConfigs("), configsMethod);
        // R65 T1: the row holds the right; the handler does not check it.
        String configsRow = http.substring(http.indexOf("\"/api/mods/configs\""),
                http.indexOf("ModRoutes::handleModsConfigs)"));
        assertTrue(configsRow.contains("AccountCapabilities.MODS_CONFIG"), configsRow);
        assertFalse(configsMethod.contains("session"), configsMethod);
        assertFalse(configsMethod.contains("ModConfigService"), configsMethod);
        assertTrue(undoMethod.contains("ModMutateHttp.handleConfigsUndo("), undoMethod);
        String undoRow = http.substring(http.indexOf("\"/api/mods/configs/undo\""),
                http.indexOf("ModRoutes::handleModsConfigsUndo"));
        assertTrue(undoRow.contains("AccountCapabilities.MODS_CONFIG"), undoRow);
        assertFalse(undoMethod.contains("session"), undoMethod);
        assertFalse(undoMethod.contains("ModConfigService"), undoMethod);

        Path mutatePath = Path.of("src/main/java/dev/mcstatus/watchtower/ModMutateHttp.java");
        if (!Files.isRegularFile(mutatePath)) {
            mutatePath = Path.of("watchtower-neoforge-common").resolve(mutatePath);
        }
        String mutate = Files.readString(mutatePath);
        assertTrue(mutate.contains("mod_config_edit_disabled"), mutate);
        assertTrue(mutate.contains("public static void handleConfigs("), mutate);
        assertTrue(mutate.contains("public static void handleConfigsUndo("), mutate);
    }
}
