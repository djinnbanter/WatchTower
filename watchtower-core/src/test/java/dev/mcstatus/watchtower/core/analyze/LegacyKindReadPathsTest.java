package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Every Java place that reads a stored crash kind sees the mapped kind. Rows mirror legacy-kind-map.json. */
class LegacyKindReadPathsTest {

    private static JsonObject row(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void briefLineMapsOldModLoad() {
        JsonObject optional = row("{\"crash_summaries\":[{\"failure_kind\":\"mod_load\",\"primary_mod_id\":\"sable\"}]}");
        JsonObject current = row("{\"crash_summaries\":[{\"failure_kind\":\"mod_load_dependency\",\"primary_mod_id\":\"sable\"}]}");
        assertNotNull(BriefFormatters.fmtCaCrashOneLiner(current));
        assertEquals(BriefFormatters.fmtCaCrashOneLiner(current), BriefFormatters.fmtCaCrashOneLiner(optional));
    }

    @Test
    void packHintsMatchTheMappedKind() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "1",
                List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "crash", "", CrashClassifier.FK_HOST_RESOURCE,
                        "Ignored.", List.of("Pack step."))),
                List.of()));
        try {
            JsonObject oldOom = row("{\"failure_kind\":\"oom\",\"fix_hints\":[\"old\"]}");
            FactsBuilder.applyPackCrashHints(oldOom);
            assertEquals("Pack step.", oldOom.getAsJsonArray("fix_hints").get(0).getAsString());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void mappedKindGivesTheMappedKindOrNull() {
        assertEquals("host_resource", LegacyKindMap.mappedKind(row("{\"failure_kind\":\"oom\"}")));
        assertNull(LegacyKindMap.mappedKind(row("{}")));
    }
}
