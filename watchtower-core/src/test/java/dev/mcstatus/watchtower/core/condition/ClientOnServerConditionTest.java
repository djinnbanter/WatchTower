package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientOnServerConditionTest {

    @Test
    void detectEmitsHighConfidenceIrisAndOffIsEmpty() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/client-on-server-band.json");
        List<IssuesLiveRecord> on = ClientOnServerCondition.detect(cache, true);
        assertEquals("CLIENT_ON_SERVER:IRIS", on.get(0).normalizedKey());
        assertTrue(ClientOnServerCondition.detect(cache, false).isEmpty());
    }

    @Test
    void packReplacesClientOnServerWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "CLIENT_ON_SERVER_ISSUES_ENABLED", "CLIENT_ON_SERVER",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/client-on-server-band.json");
            List<IssuesLiveRecord> on = ClientOnServerCondition.detect(cache, true);
            assertEquals("CLIENT_ON_SERVER:IRIS", on.get(0).normalizedKey());
            assertEquals("Pack summary.", on.get(0).message());
            assertTrue(ClientOnServerCondition.detect(cache, false).isEmpty());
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
