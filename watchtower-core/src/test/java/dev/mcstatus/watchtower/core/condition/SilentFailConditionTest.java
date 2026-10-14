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

class SilentFailConditionTest {

    @Test
    void detectEmitsSilentFailAndOffIsEmpty() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/silent-fail.json");
        List<IssuesLiveRecord> on = SilentFailCondition.detect(cache, true);
        assertTrue(on.stream().anyMatch(r -> r.normalizedKey().startsWith("SILENT_FAIL:KUBEJS")));
        assertTrue(SilentFailCondition.detect(cache, false).isEmpty());
    }

    @Test
    void packReplacesSilentFailWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "SILENT_FAIL_DETECT_ENABLED", "kubejs",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/silent-fail.json");
            List<IssuesLiveRecord> on = SilentFailCondition.detect(cache, true);
            IssuesLiveRecord kubejs = on.stream()
                    .filter(r -> r.normalizedKey().startsWith("SILENT_FAIL:KUBEJS"))
                    .findFirst()
                    .orElseThrow();
            assertEquals("Pack summary.", kubejs.message());
            assertTrue(SilentFailCondition.detect(cache, false).isEmpty());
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
