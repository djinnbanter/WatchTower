package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkGoldenSupport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T5: summary building. For every Spark fixture, {@link SparkSummary#toFacts} and the thin
 * {@code SparkParser.toFacts} wrapper give JSON that is byte for byte the JSON {@code SparkParser.toFacts} gave before
 * the split: same SHA-256 of the compact text, same key order, same hash for every section. The verdict after
 * {@code SparkRecommendationBuilder.enrich} (the R13 live-limits header grade) is compared too.
 */
class SparkSummaryTest {

    @Test
    void everyFixtureSummarisesLikeBefore() throws Exception {
        for (Path fixture : SparkGoldenSupport.fixtures()) {
            String name = SparkGoldenSupport.name(fixture);
            JsonObject golden = SparkGoldenSupport.golden(fixture);
            JsonObject facts = SparkSummary.toFacts(SparkGoldenSupport.result(fixture), SparkGoldenSupport.config(),
                    SparkGoldenSupport.limits());
            JsonObject record = SparkGoldenSupport.record(facts);
            assertEquals(golden.get("keys"), record.get("keys"), name + " key order");
            assertEquals(golden.get("sections"), record.get("sections"), name + " sections");
            assertEquals(golden.get("sha256"), record.get("sha256"), name + " whole profile");
            assertEquals(golden.get("verdict"), record.get("verdict"), name + " verdict");
            assertEquals(golden.get("enriched_verdict"), SparkGoldenSupport.enrichedVerdict(facts),
                    name + " header grade after enrich");
        }
    }

    @Test
    void wrapperGivesTheSameFacts() throws Exception {
        for (Path fixture : SparkGoldenSupport.fixtures()) {
            JsonObject viaWrapper = SparkParser.toFacts(SparkGoldenSupport.result(fixture), SparkGoldenSupport.config(),
                    SparkGoldenSupport.limits());
            assertEquals(SparkGoldenSupport.golden(fixture).get("sha256"),
                    SparkGoldenSupport.record(viaWrapper).get("sha256"), SparkGoldenSupport.name(fixture));
        }
    }

    @Test
    void nothingToSummariseGivesNull() {
        assertNull(SparkSummary.toFacts(null, SparkGoldenSupport.config(), SparkGoldenSupport.limits()));
        assertNull(SparkParser.toFacts(null, SparkGoldenSupport.config(), SparkGoldenSupport.limits()));
    }

    /** The order the keys are declared in {@code SparkParser.SELECTED_SERVER_PROPERTY_KEYS}; the wire order of {@code capture.selected_server_properties}. */
    private static final List<String> DECLARED_ORDER = List.of(
            "view-distance", "simulation-distance", "player-idle-timeout", "sync-chunk-writes",
            "region-file-compression", "entity-broadcast-range-percentage", "max-chained-neighbor-updates",
            "network-compression-threshold", "max-tick-time", "use-native-transport", "spawn-protection",
            "pause-when-empty-seconds", "rate-limit");

    @Test
    void selectedKeyConstantKeepsItsDeclaredOrder() {
        assertEquals(DECLARED_ORDER, List.copyOf(SparkParser.SELECTED_SERVER_PROPERTY_KEYS));
    }

    @Test
    void selectedServerPropertiesComeOutInOneFixedOrder() {
        // Input written in reverse, plus a secret key and an unlisted key that must both be left out.
        List<String> reversed = new ArrayList<>(DECLARED_ORDER);
        java.util.Collections.reverse(reversed);
        StringBuilder json = new StringBuilder("{\"rcon.password\":\"x\",\"motd\":\"hi\"");
        for (String key : reversed) {
            json.append(",\"").append(key).append("\":1");
        }
        json.append('}');
        JsonObject out = SparkSummary.selectedServerProperties(json.toString());
        assertEquals(DECLARED_ORDER, new ArrayList<>(out.keySet()));
        assertTrue(!out.has("rcon.password") && !out.has("motd"));
    }

    @Test
    void infrastructureListIdsAreCurrent() {
        var limits = SparkGoldenSupport.limits();
        assertTrue(SparkSummary.isInfrastructureMod("cloth_config", limits));
        assertTrue(SparkSummary.isInfrastructureMod("cloth-config", limits));
        assertFalse(SparkSummary.isInfrastructureMod("cloth-config2", limits));
        assertFalse(SparkSummary.isInfrastructureMod("jade", limits));
        assertFalse(SparkSummary.isInfrastructureMod("wthit", limits));
        assertFalse(SparkSummary.isInfrastructureMod("pehkui", limits));
    }
}
