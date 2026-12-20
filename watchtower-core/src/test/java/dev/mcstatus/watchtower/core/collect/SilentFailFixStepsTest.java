package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** A fix step that changes the owner's files starts with "Back up the server first." (issue.script.* rules). */
class SilentFailFixStepsTest {

    private static final String OPENER = "Back up the server first.";
    private static final List<String> KINDS = LogDetectionLists.silentFails().stream()
            .map(LogDetectionLists.SilentFail::kind).distinct().sorted().toList();
    private static final Pattern CHANGES_FILES = Pattern.compile("(?i)\\b(fix|edit|add|remove|delete|replace|change|correct)\\b");

    @Test
    void everyKindHasOneStepThatStartsWithTheOpener() {
        for (String kind : KINDS) {
            List<String> steps = SilentFailSignatures.fixStepsFor(kind);
            assertFalse(steps.isEmpty(), kind);
            assertTrue(steps.stream().anyMatch(s -> s.startsWith(OPENER)), kind + ": " + steps);
        }
    }

    @Test
    void aStepThatChangesFilesStartsWithTheOpener() {
        for (String kind : KINDS) {
            for (String step : SilentFailSignatures.fixStepsFor(kind)) {
                if (CHANGES_FILES.matcher(step).find()) {
                    assertTrue(step.startsWith(OPENER), kind + ": " + step);
                }
            }
        }
    }

    @Test
    void stepsHaveNoEmDash() {
        for (String kind : KINDS) {
            for (String step : SilentFailSignatures.fixStepsFor(kind)) {
                assertFalse(step.contains("—"), kind + ": " + step);
            }
        }
    }

    @Test
    void theKindListIsTheSignatureList() {
        assertTrue(KINDS.containsAll(List.of("crafttweaker", "datapack_json", "datapack_registry", "datapack_vanilla", "kubejs",
                "reload_failed")), KINDS.toString());
    }
}
