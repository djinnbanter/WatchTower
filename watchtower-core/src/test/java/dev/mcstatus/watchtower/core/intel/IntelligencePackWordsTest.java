package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class IntelligencePackWordsTest {

    @Test
    void issueRuleReplacesMessageAndStepsWhenTypeAndSwitchMatch() {
        IssuesLiveRecord row = IssuesLiveRecord.builder()
                .id("JOIN_SYNC:player")
                .key("JOIN_SYNC:player")
                .severity("warning")
                .message("old")
                .addFixStep("old step")
                .build();
        IntelligencePackSchema.Rule rule = rule("issue", "JOIN_CLINIC_ENABLED", "missing_mod",
                "Pack summary.", "Pack step.");
        IssuesLiveRecord applied = IntelligencePackWords.apply(row, "missing_mod", "JOIN_CLINIC_ENABLED", List.of(rule));
        assertEquals("JOIN_SYNC:player", applied.key());
        assertEquals("warning", applied.severity());
        assertEquals("Pack summary.", applied.message());
        assertEquals(List.of("Pack step."), applied.fixSteps());
    }

    @Test
    void wrongSwitchOrWrongTypeLeavesTheRow() {
        IssuesLiveRecord row = IssuesLiveRecord.builder()
                .id("JOIN_SYNC:player")
                .key("JOIN_SYNC:player")
                .severity("warning")
                .message("old")
                .build();
        IntelligencePackSchema.Rule other = rule("issue", "WORLD_PRESSURE_ENABLED", "missing_mod", "No.", "No.");
        assertSame(row, IntelligencePackWords.apply(row, "missing_mod", "JOIN_CLINIC_ENABLED", List.of(other)));
        assertSame(row, IntelligencePackWords.apply(row, "", "JOIN_CLINIC_ENABLED", List.of(other)));
    }

    @Test
    void blankEnabledKeyMatchesOnTypeOnly() {
        IssuesLiveRecord row = IssuesLiveRecord.builder()
                .id("SOFT_HANG")
                .key("SOFT_HANG")
                .severity("critical")
                .message("old")
                .build();
        IntelligencePackSchema.Rule rule = rule("issue", "NOT_A_SWITCH", "SOFT_HANG", "Hung.", "Look at the dump.");
        IssuesLiveRecord applied = IntelligencePackWords.apply(row, "SOFT_HANG", null, List.of(rule));
        assertEquals("Hung.", applied.message());
        assertEquals("critical", applied.severity());
    }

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
