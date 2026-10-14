package dev.mcstatus.watchtower.core.intel;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelligencePackCrashWiringTest {

    @Test
    void factsBuilderReplacesHintsAfterYaml() throws Exception {
        String source = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java",
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java"));
        int eval = source.indexOf("CrashRuleEvaluator.evaluate");
        int pack = source.indexOf("IntelligencePackWords.replaceCrashHints");
        assertTrue(eval >= 0);
        assertTrue(pack > eval);
    }

    private static Path resolve(String fromModule, String fromRepo) {
        Path module = Path.of(fromModule);
        if (Files.isRegularFile(module)) {
            return module;
        }
        return Path.of(fromRepo);
    }
}
