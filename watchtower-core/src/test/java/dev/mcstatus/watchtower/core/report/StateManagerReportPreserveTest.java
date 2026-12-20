package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateManagerReportPreserveTest {

    @TempDir
    Path temp;

    @Test
    void reportKeepsReviewsAndAppendsOneCpuSample() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Instant when = Instant.parse("2026-10-11T12:00:00Z");
        StateManager.acknowledgeCrash(statePath, "crash-a.txt", when);
        StateManager.acknowledgeIssue(statePath, "issue:DISK_HIGH", when, "dashboard");
        JsonArray suppressed = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("id", "WORLD_PRESSURE");
        suppressed.add(row);
        StateManager.setSuppressedIssues(statePath, suppressed);
        assertEquals(1, StateManager.incrementOpsCacheSeq(statePath));

        JsonObject system = new JsonObject();
        system.addProperty("host_cpu_pct_now", 12.5);
        JsonObject facts = new JsonObject();
        facts.add("system", system);

        StateManager.updateAfterReport(statePath, "2026-10-11T00:00:00Z", facts, 24);

        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
        assertTrue(StateManager.getAcknowledgedIssues(statePath).has("issue:DISK_HIGH"));
        assertEquals(1, StateManager.getSuppressedIssues(statePath).size());
        JsonObject state = StateManager.loadStateObject(statePath);
        assertEquals(1, state.get("ops_cache_seq").getAsInt());
        assertTrue(state.get("cpu_samples").isJsonArray());
        assertEquals(1, state.getAsJsonArray("cpu_samples").size());
        assertEquals(12.5, state.getAsJsonArray("cpu_samples").get(0).getAsJsonObject()
                .get("host_pct").getAsDouble());
    }

    @Test
    void aSecondPassWithTheSameReportTimeAddsEachSampleOnce() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject system = new JsonObject();
        system.addProperty("host_cpu_pct_now", 12.5);
        JsonObject overworld = new JsonObject();
        overworld.addProperty("mspt", 40.0);
        JsonObject tps = new JsonObject();
        tps.add("overworld", overworld);
        tps.addProperty("source", "test");
        JsonObject minecraft = new JsonObject();
        minecraft.add("tps", tps);
        JsonObject storage = new JsonObject();
        storage.addProperty("world_bytes", 1000L);
        JsonObject optional = new JsonObject();
        optional.add("storage", storage);
        JsonObject facts = new JsonObject();
        facts.add("system", system);
        facts.add("minecraft", minecraft);
        facts.add("optional", optional);
        java.time.ZonedDateTime at = java.time.ZonedDateTime.now().withNano(0);

        StateManager.updateAfterReport(statePath, "w", facts, 24, at);
        StateManager.updateAfterReport(statePath, "w", facts, 24, at);

        JsonObject state = StateManager.loadStateObject(statePath);
        assertEquals(1, state.getAsJsonArray("cpu_samples").size());
        assertEquals(1, state.getAsJsonArray("tps_samples").size());
        assertEquals(1, state.getAsJsonArray("world_size_history").size());
    }

    @Test
    void counterBumpLeavesTheCrashAckInPlace() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.acknowledgeCrash(statePath, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"));
        assertEquals(1, StateManager.incrementOpsCacheSeq(statePath));
        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
        assertEquals(1, StateManager.loadStateObject(statePath).get("ops_cache_seq").getAsInt());
    }

    @Test
    void updateAfterReportKeepsEveryUnrelatedKey() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        String[] objectKeys = {"acknowledged_crashes", "acknowledged_issues", "inbox_dismissals",
                "acknowledged_groups", "ignored_client_mods", "crash_mtime_index", "crash_fp_index",
                "perf_baseline", "future_key"};
        JsonObject seed = new JsonObject();
        for (String key : objectKeys) {
            JsonObject value = new JsonObject();
            value.addProperty("marker", key + "-value");
            value.addProperty("n", key.length());
            seed.add(key, value);
        }
        JsonArray suppressed = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("id", "WORLD_PRESSURE");
        suppressed.add(row);
        seed.add("suppressed_issues", suppressed);
        seed.addProperty("ops_cache_seq", 7);
        JsonArray mods = new JsonArray();
        mods.add("old-mod");
        seed.add("last_mods_snapshot", mods);
        JsonObject disk = new JsonObject();
        disk.addProperty("disk_use_pct", 11.0);
        seed.add("disk_baseline", disk);
        StateManager.writeStateObject(statePath, seed);

        JsonObject facts = new JsonObject();
        facts.add("system", new JsonObject());
        JsonObject optional = new JsonObject();
        JsonArray freshMods = new JsonArray();
        freshMods.add("fresh-mod");
        optional.add("mods_inventory_snapshot", freshMods);
        JsonObject freshDisk = new JsonObject();
        freshDisk.addProperty("disk_use_pct", 42.0);
        optional.add("disk_baseline", freshDisk);
        facts.add("optional", optional);
        StateManager.updateAfterReport(statePath, "w", facts, 24);

        JsonObject after = StateManager.loadStateObject(statePath);
        for (String key : objectKeys) {
            assertEquals(seed.get(key), after.get(key), key);
        }
        assertEquals(seed.get("suppressed_issues"), after.get("suppressed_issues"));
        assertEquals(7, after.get("ops_cache_seq").getAsInt());
        assertEquals(freshMods, after.get("last_mods_snapshot"), "the report replaces the mods snapshot");
        assertEquals(freshDisk, after.get("disk_baseline"), "the report replaces the disk baseline");
    }

    @Test
    void aWriteFromAnotherProcessBetweenLoadAndWriteSurvives() throws Exception {
        Path statePath = temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject facts = new JsonObject();
        facts.add("system", new JsonObject());
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(statePath, new JsonObject(),
                p -> StateManager.updateAfterReport(p, "w", facts, 24));
        assertTrue(doc.has("other_process"), "the report waits for the file lock and keeps the other write");
        assertEquals("w", doc.get("window_start").getAsString());
    }
}
