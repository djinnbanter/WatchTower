package dev.mcstatus.watchtower.core.condition;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

class ConditionLocalityTest {

    @Test
    void factsBuilderDoesNotEmitWorldPressure() throws Exception {
        String src = factsBuilderSource();
        assertFalse(src.contains("WORLD_PRESSURE"),
                "FactsBuilder must not grow a WORLD_PRESSURE twin");
    }

    @Test
    void factsBuilderDoesNotEmitJoinSync() throws Exception {
        assertFalse(factsBuilderSource().contains("JOIN_SYNC"),
                "FactsBuilder must not grow a JOIN_SYNC twin");
    }

    @Test
    void factsBuilderDoesNotEmitSilentFail() throws Exception {
        assertFalse(factsBuilderSource().contains("SILENT_FAIL"),
                "FactsBuilder must not grow a SILENT_FAIL twin");
    }

    @Test
    void factsBuilderDoesNotEmitSoftHang() throws Exception {
        assertFalse(factsBuilderSource().contains("SOFT_HANG"),
                "FactsBuilder must not grow a SOFT_HANG twin");
    }

    @Test
    void factsBuilderDoesNotEmitClientOnServer() throws Exception {
        assertFalse(factsBuilderSource().contains("CLIENT_ON_SERVER"),
                "FactsBuilder must not grow a CLIENT_ON_SERVER twin");
    }

    @Test
    void factsBuilderDoesNotEmitModJarDrift() throws Exception {
        assertFalse(factsBuilderSource().contains("MOD_JAR_DRIFT"),
                "FactsBuilder must not grow a MOD_JAR_DRIFT twin");
    }

    static String factsBuilderSource() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        return Files.readString(path);
    }
}
