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

class ModJarDriftConditionTest {

    @Test
    void detectEmitsDriftKey() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/mod-jar-drift.json");
        List<IssuesLiveRecord> rows = ModJarDriftCondition.detect(cache);
        assertEquals("MOD_JAR_DRIFT:SWAP.JAR", rows.get(0).normalizedKey());
        assertEquals("warning", rows.get(0).severity());
    }

    @Test
    void packReplacesModJarDriftWords() throws Exception {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "issue", "NOT_A_SWITCH", "MOD_JAR_DRIFT",
                        "Pack summary.", java.util.List.of("Pack step."))),
                java.util.List.of()));
        try {
            JsonObject cache = loadFixture("samples/fixtures/issues-live/mod-jar-drift.json");
            List<IssuesLiveRecord> rows = ModJarDriftCondition.detect(cache);
            assertEquals("MOD_JAR_DRIFT:SWAP.JAR", rows.get(0).normalizedKey());
            assertEquals("warning", rows.get(0).severity());
            assertEquals("Pack summary.", rows.get(0).message());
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
