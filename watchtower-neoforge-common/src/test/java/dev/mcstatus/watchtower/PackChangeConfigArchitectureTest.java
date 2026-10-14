package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackChangeConfigArchitectureTest {

    @Test
    void configRoutesDelegate() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String http = Files.readString(path);
        int configs = http.indexOf("private void handleModsConfigs(");
        int undo = http.indexOf("private void handleModsConfigsUndo");
        int tree = http.indexOf("private boolean allowForensicsFind");
        String configsMethod = http.substring(configs, undo);
        String undoMethod = http.substring(undo, tree);
        assertTrue(configsMethod.contains("ModMutateHttp.handleConfigs("), configsMethod);
        assertFalse(configsMethod.contains("ModConfigService"), configsMethod);
        assertTrue(undoMethod.contains("ModMutateHttp.handleConfigsUndo("), undoMethod);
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
