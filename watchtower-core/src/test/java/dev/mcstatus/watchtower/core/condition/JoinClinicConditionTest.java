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
        List<IssuesLiveRecord> on = JoinClinicCondition.detect(cache, true);
        assertTrue(on.get(0).normalizedKey().startsWith("JOIN_SYNC"));
        assertTrue(JoinClinicCondition.detect(cache, false).isEmpty());
    }

    @Test
    void packReplacesJoinWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "JOIN_CLINIC_ENABLED", "mismatched_channel",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/join-sync-positive.json");
            List<IssuesLiveRecord> on = JoinClinicCondition.detect(cache, true);
            assertTrue(on.get(0).normalizedKey().startsWith("JOIN_SYNC"));
            assertEquals("Pack summary.", on.get(0).message());
            assertEquals("Pack step.", on.get(0).fixSteps().get(0));
            assertTrue(JoinClinicCondition.detect(cache, false).isEmpty());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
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
