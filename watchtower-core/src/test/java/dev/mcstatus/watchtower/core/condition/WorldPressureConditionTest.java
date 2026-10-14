package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldPressureConditionTest {

    @Test
    void detectEmitsDimensionKeyAndOffIsEmpty() {
        JsonObject cache = itemStormCache();
        List<IssuesLiveRecord> on = WorldPressureCondition.detect(cache, true);
        assertEquals("WORLD_PRESSURE:ITEM_STORM:MINECRAFT:OVERWORLD", on.get(0).normalizedKey());
        assertEquals("Item storm in Overworld — 1,840 item entities in Overworld.", on.get(0).message());
        assertTrue(WorldPressureCondition.detect(cache, false).isEmpty());
    }

    @Test
    void matchingRuleReplacesMessageAndFixStepsOnly() {
        JsonObject cache = itemStormCache();
        IntelligencePackSchema.Rule rule = new IntelligencePackSchema.Rule(
                "world-pressure-items",
                "issue",
                "WORLD_PRESSURE_ENABLED",
                "item_storm",
                "Too many dropped items.",
                java.util.List.of("Look at the busiest chunks."));
        List<IssuesLiveRecord> rows = WorldPressureCondition.applyPack(
                WorldPressureCondition.detect(cache, true),
                java.util.List.of(rule));
        assertEquals("WORLD_PRESSURE:ITEM_STORM:MINECRAFT:OVERWORLD", rows.get(0).normalizedKey());
        assertEquals("warning", rows.get(0).severity());
        assertEquals("Too many dropped items.", rows.get(0).message());
        assertEquals("Look at the busiest chunks.", rows.get(0).fixSteps().get(0));
    }

    @Test
    void familyTypeDoesNotMatchAClassifierKind() {
        JsonObject cache = itemStormCache();
        IntelligencePackSchema.Rule rule = new IntelligencePackSchema.Rule(
                "wrong-type",
                "issue",
                "WORLD_PRESSURE_ENABLED",
                "WORLD_PRESSURE",
                "Should not show.",
                java.util.List.of("nope"));
        List<IssuesLiveRecord> rows = WorldPressureCondition.applyPack(
                WorldPressureCondition.detect(cache, true),
                java.util.List.of(rule));
        assertEquals("Item storm in Overworld — 1,840 item entities in Overworld.", rows.get(0).message());
    }

    @Test
    void disabledIgnoresInstalledRules() {
        IntelligencePackSchema.LoadResult pack = new IntelligencePackSchema.LoadResult(
                "published",
                "2",
                java.util.List.of(new IntelligencePackSchema.Rule(
                        "world-pressure-items",
                        "issue",
                        "WORLD_PRESSURE_ENABLED",
                        "item_storm",
                        "Too many dropped items.",
                        java.util.List.of("Look at the busiest chunks."))),
                java.util.List.of());
        IntelligencePackCatalog.install(pack);
        try {
            assertTrue(WorldPressureCondition.detect(itemStormCache(), false).isEmpty());
            List<IssuesLiveRecord> on = WorldPressureCondition.detect(itemStormCache(), true);
            assertEquals("Too many dropped items.", on.get(0).message());
            assertEquals("WORLD_PRESSURE:ITEM_STORM:MINECRAFT:OVERWORLD", on.get(0).normalizedKey());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    private static JsonObject itemStormCache() {
        JsonObject cache = new JsonObject();
        JsonObject wp = new JsonObject();
        JsonArray classifiers = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("kind", "item_storm");
        c.addProperty("dimension", "minecraft:overworld");
        c.addProperty("severity", "warning");
        c.addProperty("headline", "Item storm in Overworld");
        c.addProperty("detail", "1,840 item entities in Overworld.");
        classifiers.add(c);
        wp.add(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS, classifiers);
        cache.add(OpsCacheSchema.WORLD_PRESSURE, wp);
        return cache;
    }
}
