package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JoinClinicConditionTest {

    @Test
    void detectEmitsJoinSyncAndOffIsEmpty() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/join-sync-positive.json");
        List<IssuesLiveRecord> on = rows(cache, true);
        assertTrue(on.get(0).normalizedKey().startsWith("ISSUE.JOIN."));
        assertTrue(rows(cache, false).isEmpty());
    }

    @Test
    void packNoLongerReplacesJoinWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "JOIN_CLINIC_ENABLED", "mismatched_channel",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/join-sync-positive.json");
            List<IssuesLiveRecord> on = rows(cache, true);
            assertTrue(on.get(0).normalizedKey().startsWith("ISSUE.JOIN."));
            assertEquals("FriendName can't join — create, flywheel (mismatched channels)", on.get(0).message());
            assertFalse(on.get(0).fixSteps().contains("Pack step."));
            assertTrue(rows(cache, false).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    /** The join rows the built-in rules raise (the old Java raiser is gone); off switches the check off. */
    private static List<IssuesLiveRecord> rows(JsonObject cache, boolean joinClinic) {
        return dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(cache, List.of(),
                new dev.mcstatus.watchtower.core.ops.DetectorSettings(true, true, true, true, joinClinic, true))
                .stream().filter(r -> r.ruleId().startsWith("issue.join.")).toList();
    }

    private static JsonObject loadFixture(String relative) throws Exception {
        Path path = Path.of(relative);
        if (!Files.isRegularFile(path)) {
            path = Path.of("..").resolve(relative);
        }
        if (!Files.isRegularFile(path)) {
            path = Path.of("../..").resolve(relative);
        }
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }
}
