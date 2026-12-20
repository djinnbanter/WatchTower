package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class IntelligencePackWordsTest {

    @Test
    void crashRuleReplacesHintsAndKeepsTheKind() {
        JsonArray old = new JsonArray();
        old.add("old hint");
        CrashClassifier.Classification current = new CrashClassifier.Classification(
                "mod", CrashClassifier.FK_MOD_RUNTIME, "example", "example", null, old);
        IntelligencePackSchema.Rule rule = rule("crash", "LOG_STALE_ENABLED", "mod_runtime",
                "Ignored for the kind.", "Pack hint.");
        CrashClassifier.Classification replaced = IntelligencePackWords.replaceCrashHints(current, List.of(rule));
        assertEquals("mod_runtime", replaced.failureKind());
        assertEquals("example", replaced.primaryModId());
        assertEquals("Pack hint.", replaced.fixHints().get(0).getAsString());
        assertEquals(1, replaced.fixHints().size());
        assertNull(IntelligencePackWords.replaceCrashHints(current, List.of(
                rule("crash", "LOG_STALE_ENABLED", "watchdog", "No.", "No."))));
    }

    private static IntelligencePackSchema.Rule rule(
            String kind, String enabledKey, String type, String summary, String step) {
        return new IntelligencePackSchema.Rule("r", kind, enabledKey, type, summary, List.of(step));
    }
}
