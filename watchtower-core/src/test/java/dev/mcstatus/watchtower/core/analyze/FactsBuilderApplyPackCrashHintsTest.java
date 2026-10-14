package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsBuilderApplyPackCrashHintsTest {

    @Test
    void packReplacesFollowupHintsIncludingEmptyList() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "1",
                List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "crash", "", CrashClassifier.FK_WATCHDOG_FOLLOWUP,
                        "Ignored.", List.of("Pack step."))),
                List.of()));
        try {
            JsonObject row = followupRow();
            FactsBuilder.applyPackCrashHints(row);
            assertEquals(1, row.getAsJsonArray("fix_hints").size());
            assertEquals("Pack step.", row.getAsJsonArray("fix_hints").get(0).getAsString());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void packEmptyStepsClearsNarratorHints() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "1",
                List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "crash", "", CrashClassifier.FK_WATCHDOG_FOLLOWUP,
                        "Ignored.", List.of())),
                List.of()));
        try {
            JsonObject row = followupRow();
            FactsBuilder.applyPackCrashHints(row);
            assertTrue(row.get("fix_hints").isJsonArray());
            assertEquals(0, row.getAsJsonArray("fix_hints").size());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    private static JsonObject followupRow() {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_FOLLOWUP);
        row.addProperty("category", "watchdog");
        JsonArray hints = new JsonArray();
        hints.add("narrator");
        row.add("fix_hints", hints);
        return row;
    }
}
