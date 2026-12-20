package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** R10 fix round 1: the ops-cache crash row carries the rule id the scanner stamped. */
class OpsCacheRuleIdTest {

    private static CrashMtimeScanner.ScanResult scan(String ruleId) {
        CrashMtimeScanner.CrashEntry entry = new CrashMtimeScanner.CrashEntry(
                "crash-a.txt", 1_780_002_000L, 5200L, "Example crash", true,
                "host_resource", null, null, "java.lang.OutOfMemoryError: Java heap space",
                null, null, "low", null, null, null, ruleId);
        Map<String, Long> index = new LinkedHashMap<>();
        index.put("crash-a.txt", 1_780_002_000L);
        return new CrashMtimeScanner.ScanResult(Instant.now(), 1, 1, List.of(entry), index);
    }

    private static JsonObject firstRow(JsonObject crashes) {
        return crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject();
    }

    @Test
    void scanRowCarriesRuleId() {
        JsonObject row = firstRow(OpsCacheWriter.buildCrashesBlock(
                scan("crash.host.resource"), OpsCacheSchema.SOURCE_SCAN, null));
        assertEquals("crash.host.resource", row.get("rule_id").getAsString());
    }

    @Test
    void scanRowWithoutRuleIdHasNoField() {
        JsonObject row = firstRow(OpsCacheWriter.buildCrashesBlock(
                scan(null), OpsCacheSchema.SOURCE_SCAN, null));
        assertFalse(row.has("rule_id"));
    }

    @Test
    void blankRuleIdIsCarriedFromThePriorRow() {
        JsonObject prior = new JsonObject();
        prior.add(OpsCacheSchema.CRASHES, OpsCacheWriter.buildCrashesBlock(
                scan("crash.host.resource"), OpsCacheSchema.SOURCE_SCAN, null));
        JsonObject row = firstRow(OpsCacheWriter.buildCrashesBlock(
                scan(null), OpsCacheSchema.SOURCE_SCAN, prior));
        assertEquals("crash.host.resource", row.get("rule_id").getAsString());
    }
}
