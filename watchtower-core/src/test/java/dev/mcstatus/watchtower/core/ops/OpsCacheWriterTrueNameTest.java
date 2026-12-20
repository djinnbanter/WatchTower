package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R45 D14 + RC: the four blocks whose old {@code scanned_at} held a write time carry only {@code updated_at}.
 * The old key was removed on the maintainer's yes (24 Nov). The crash scan path stores a real scan time,
 * so it keeps its one name, {@code scanned_at}.
 */
class OpsCacheWriterTrueNameTest {

    @TempDir
    Path temp;
    Path ops;
    Path state;

    @BeforeEach
    void paths() {
        ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private OpsStore store() {
        return OpsStores.at(ops, state);
    }

    private static void assertOnlyUpdatedAt(JsonObject cache, String block) {
        assertTrue(cache.has(block) && cache.get(block).isJsonObject(), block + " block missing");
        JsonObject b = cache.getAsJsonObject(block);
        assertFalse(b.has("scanned_at"), block + ".scanned_at must not be written");
        assertTrue(b.has("updated_at"), block + ".updated_at missing");
    }

    private static JsonObject event(String type, String detail) {
        JsonObject ev = new JsonObject();
        ev.addProperty("time", Instant.now().minusSeconds(120).toString());
        ev.addProperty("type", type);
        ev.addProperty("detail", detail);
        ev.addProperty("source", "scan");
        return ev;
    }

    @Test
    void writesOnlyTrueName_activityBackfill() throws IOException {
        JsonObject cache = OpsCacheWriter.applyActivityBackfillChunk(store(),
                List.of(event("world_save", "World saved")), 1);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.ACTIVITY);
    }

    @Test
    void writesOnlyTrueName_activityLagIncident() throws IOException {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "inc-1");
        JsonObject entry = new JsonObject();
        entry.addProperty("id", "LAG-inc-1");
        entry.addProperty("incident_id", "inc-1");
        entry.addProperty("severity", "warning");
        entry.addProperty("time", Instant.now().minusSeconds(300).toString());
        entry.addProperty("title", "Lag spike");
        JsonObject ev = event("lag_incident", "Lag spike captured");
        ev.addProperty("incident_id", "inc-1");
        JsonObject cache = OpsCacheWriter.applyLagIncident(store(), incident, entry, ev);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.ACTIVITY);
    }

    @Test
    void writesOnlyTrueName_activitySpikeEvents() throws IOException {
        JsonArray episodes = new JsonArray();
        JsonObject ep = new JsonObject();
        ep.addProperty("ended_at", Instant.now().minusSeconds(60).toString());
        ep.addProperty("narrative", "Lag stayed after the last player left");
        episodes.add(ep);
        JsonObject cache = OpsCacheWriter.applyPerformanceSpikeEvents(store(), episodes);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.ACTIVITY);
    }

    @Test
    void writesOnlyTrueName_crashesAndActivityOnReconcile() throws IOException {
        Path serverDir = Files.createDirectories(temp.resolve("server"));
        JsonObject facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        facts.add("meta", meta);
        JsonArray events = new JsonArray();
        events.add(event("server_start", "Server started"));
        facts.add("events", events);
        JsonObject cache = OpsCacheWriter.reconcileFromFacts(store(), state,
                temp.resolve("no-rollups.json"), facts, 72);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.CRASHES);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.ACTIVITY);
    }

    @Test
    void writesOnlyTrueName_backupsLive() throws IOException {
        JsonArray inventory = new JsonArray();
        JsonObject cache = OpsCacheWriter.applyBackupsLive(store(), null, inventory);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.BACKUPS_LIVE);
    }

    @Test
    void writesOnlyTrueName_worldPressure() throws IOException {
        JsonObject block = new JsonObject();
        block.addProperty("learning", true);
        JsonObject cache = OpsCacheWriter.applyWorldPressure(store(), block);
        assertOnlyUpdatedAt(cache, OpsCacheSchema.WORLD_PRESSURE);
    }

    /** The crash scan writes the folder's real scan time, so the honest path keeps one name (D14). */
    @Test
    void crashScanKeepsOneName() throws IOException {
        CrashMtimeScanner.ScanResult scan = new CrashMtimeScanner.ScanResult(
                Instant.now(), 0, 0, List.of(), Map.of(), Map.of());
        JsonObject cache = OpsCacheWriter.applyScanResult(store(), state,
                temp.resolve("no-rollups.json"), scan, OpsCacheSchema.SOURCE_SCAN);
        JsonObject crashes = cache.getAsJsonObject(OpsCacheSchema.CRASHES);
        assertTrue(crashes.has("scanned_at"));
        assertFalse(crashes.has("updated_at"), "crash scan path must not add updated_at");
    }
}
