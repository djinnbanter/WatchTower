package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A stored oom / mod_load kind is mapped before it is carried into a fresh ops-cache row. */
class OpsCacheLegacyKindTest {

    private static String carried(String storedKind) {
        JsonObject prior = JsonParser.parseString("{\"crashes\":{\"entries\":[{\"file\":\"crash-a.txt\",\"failure_kind\":\""
                + storedKind + "\"}]}}").getAsJsonObject();
        CrashMtimeScanner.CrashEntry fresh = new CrashMtimeScanner.CrashEntry(
                "crash-a.txt", 1L, 1L, null, false, null, null, null, null, null, null, null, null, null, null);
        CrashMtimeScanner.ScanResult scan = new CrashMtimeScanner.ScanResult(
                Instant.parse("2026-01-01T00:00:00Z"), 0, 0, List.of(fresh), Map.of());
        JsonObject block = OpsCacheWriter.buildCrashesBlock(scan, "scan", prior);
        return block.getAsJsonArray("entries").get(0).getAsJsonObject().get("failure_kind").getAsString();
    }

    @Test
    void carriesMappedKind() {
        assertEquals("host_resource", carried("oom"));
        assertEquals("mod_load_dependency", carried("mod_load"));
        assertEquals("watchdog", carried("watchdog"));
    }
}
