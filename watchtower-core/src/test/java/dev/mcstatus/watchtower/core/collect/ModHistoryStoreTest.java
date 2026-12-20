package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModHistoryStoreTest {

    @TempDir
    Path tempDir;

    private Path boundStatePath;
    private SqliteStoreFixture sqliteFixture;

    @AfterEach
    void tearDown() throws Exception {
        if (boundStatePath != null) {
            StateStores.unbind(boundStatePath);
            boundStatePath = null;
        }
        if (sqliteFixture != null) {
            sqliteFixture.close();
            sqliteFixture = null;
        }
    }

    private Path bindStore(String engine) throws Exception {
        Path statePath = tempDir.resolve(engine).resolve(WatchtowerFiles.STATE_FILENAME);
        java.nio.file.Files.createDirectories(tempDir.resolve(engine));
        StateStore store;
        if ("sqlite".equals(engine)) {
            sqliteFixture = SqliteStoreFixture.open(tempDir.resolve(engine));
            store = SqliteStateStore.open(sqliteFixture.writer());
        } else {
            store = new JsonStateStore(statePath);
        }
        StateStores.bind(statePath, store);
        boundStatePath = statePath;
        return statePath;
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "sqlite"})
    void recordBatchUpdatesHistoryAndSnapshotAtomicallyAcrossEngines(String engine) throws Exception {
        Path statePath = bindStore(engine);
        Instant t1 = Instant.parse("2026-12-01T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-02T10:00:00Z");

        JsonObject e1 = entry("mh_1", t1, "watchtower", "update", "Updated Sodium");
        JsonArray snap1 = snapshotRow("sodium-0.5.jar", "sodium", "0.5");
        ModHistoryStore.recordBatch(statePath, e1, snap1, t1, 90, 500);

        JsonObject e2 = entry("mh_2", t2, "manual", "disk_change", "Added Iris");
        JsonArray snap2 = snapshotRow("iris-1.7.jar", "iris", "1.7");
        ModHistoryStore.recordBatch(statePath, e2, snap2, t2, 90, 500);

        JsonObject state = StorageHandles.stateStore(statePath).read();
        JsonArray entries = ModHistoryStore.readEntries(state);
        assertEquals(2, entries.size());
        assertEquals("mh_2", entries.get(0).getAsJsonObject().get("id").getAsString(), "newest-first order");
        assertEquals("mh_1", entries.get(1).getAsJsonObject().get("id").getAsString());

        JsonArray storedSnap = ModsInventoryDiff.loadOpsBaseline(state);
        assertEquals(1, storedSnap.size());
        assertEquals("iris-1.7.jar", storedSnap.get(0).getAsJsonObject().get("jar").getAsString());
        assertTrue(ModHistoryStore.serializedBytes(state) > 20);
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "sqlite"})
    void retentionDaysZeroKeepsAllAgesUntilMaxEntriesCap(String engine) throws Exception {
        Path statePath = bindStore(engine);
        Instant now = Instant.parse("2026-12-17T12:00:00Z");

        ModHistoryStore.recordBatch(statePath,
                entry("mh_very_old", now.minus(400, ChronoUnit.DAYS), "manual", "disk_change", "Old"),
                (JsonArray) null, now, 0, 2);
        ModHistoryStore.recordBatch(statePath,
                entry("mh_mid", now.minus(200, ChronoUnit.DAYS), "manual", "disk_change", "Mid"),
                (JsonArray) null, now, 0, 2);
        ModHistoryStore.recordBatch(statePath,
                entry("mh_new", now.minus(1, ChronoUnit.DAYS), "watchtower", "install", "New"),
                (JsonArray) null, now, 0, 2);

        JsonObject state = StorageHandles.stateStore(statePath).read();
        JsonArray entries = ModHistoryStore.readEntries(state);
        assertEquals(2, entries.size());
        assertEquals("mh_new", entries.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("mh_mid", entries.get(1).getAsJsonObject().get("id").getAsString());

        assertEquals(1, ModHistoryStore.countWouldRemove(state, now, 0, 1));
        assertEquals(1, ModHistoryStore.countWouldRemove(state, now, 30, 500));

        int pruned = ModHistoryStore.prune(statePath, now, 30, 500);
        assertEquals(1, pruned);
        JsonArray afterPrune = ModHistoryStore.readEntries(StorageHandles.stateStore(statePath).read());
        assertEquals(1, afterPrune.size());
        assertEquals("mh_new", afterPrune.get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void fromInventoryDiffDetectsDisabledEnabledUpdatedAndInPlaceChanges() {
        JsonArray baseline = new JsonArray();
        baseline.add(modRow("create-6.0.jar", "create", "6.0", 1000L, 100L));
        baseline.add(modRow("jei-19.0.jar", "jei", "19.0", 500L, 100L));
        baseline.add(modRow("old.jar.disabled", "oldmod", "1.0", 200L, 100L));
        baseline.add(modRow("same-name.jar", "samemod", "1.0", 300L, 100L));
        baseline.add(modRow("gone.jar", "gonemod", "1.0", 400L, 100L));

        JsonArray current = new JsonArray();
        current.add(modRow("create-6.0.jar.disabled", "create", "6.0", 1000L, 100L));
        current.add(modRow("jei-19.1.jar", "jei", "19.1", 520L, 200L));
        current.add(modRow("old.jar", "oldmod", "1.0", 200L, 100L));
        current.add(modRow("same-name.jar", "samemod", "1.0", 350L, 200L));
        current.add(modRow("fresh.jar", "freshmod", "2.0", 600L, 200L));

        JsonObject diff = ModsInventoryDiff.diff(current, baseline);
        Instant now = Instant.parse("2026-12-17T12:00:00Z");
        JsonObject entry = ModHistoryStore.fromInventoryDiff(diff, now);

        assertNotNull(entry);
        assertEquals("manual", entry.get("source").getAsString());
        assertEquals("disk_change", entry.get("action").getAsString());

        JsonArray items = entry.getAsJsonArray("items");
        assertEquals(6, items.size());
        assertEquals("disabled", kindFor(items, "create"));
        assertEquals("updated", kindFor(items, "jei"));
        assertEquals("enabled", kindFor(items, "oldmod"));
        assertEquals("changed_in_place", kindFor(items, "samemod"));
        assertEquals("added", kindFor(items, "freshmod"));
        assertEquals("removed", kindFor(items, "gonemod"));

        JsonObject noDiff = ModsInventoryDiff.diff(current, current);
        assertNull(ModHistoryStore.fromInventoryDiff(noDiff, now));
    }

    private static String kindFor(JsonArray items, String modId) {
        for (var el : items) {
            JsonObject o = el.getAsJsonObject();
            if (modId.equals(o.get("mod_id").getAsString())) {
                return o.get("kind").getAsString();
            }
        }
        throw new AssertionError("missing item for " + modId);
    }

    private static JsonObject entry(String id, Instant at, String source, String action, String summary) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("at", at.toString());
        o.addProperty("source", source);
        o.addProperty("action", action);
        o.addProperty("summary", summary);
        o.add("items", new JsonArray());
        return o;
    }

    private static JsonArray snapshotRow(String jar, String modId, String version) {
        JsonArray arr = new JsonArray();
        arr.add(modRow(jar, modId, version, 100L, 1000L));
        return arr;
    }

    private static JsonObject modRow(String jar, String modId, String version, long size, long mtime) {
        JsonObject o = new JsonObject();
        o.addProperty("jar", jar);
        o.addProperty("mod_id", modId);
        o.addProperty("version", version);
        o.addProperty("size", size);
        o.addProperty("mtime", mtime);
        return o;
    }
}
