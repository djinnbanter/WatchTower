package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.StateManager;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the store forms of {@link OpsCacheWriter} against a store that has a counter, and pins when the counter
 * moves. The golden test runs the never-bump methods on a store with no counter, so it cannot see one of them
 * starting to bump. This test can.
 */
class OpsCacheWriterBumpTest {

    @TempDir
    Path tmp;

    private static JsonObject obj(String key, String value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    private static void assertNeverBumps(InMemoryOpsStore store) throws IOException {
        assertEquals(0, store.seq());
        assertFalse(store.readDocument().has(OpsCacheSchema.OPS_CACHE_SEQ));
    }

    private static void assertBumpedOnce(InMemoryOpsStore store) throws IOException {
        assertEquals(1, store.seq());
        assertEquals(1, store.readDocument().get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());
    }

    @Test
    void mutateNeverBumps() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.mutate(store, doc -> doc.addProperty("probe", 1));
        assertNeverBumps(store);
        assertEquals(1, store.readDocument().get("probe").getAsInt());
    }

    @Test
    void modsDeepNeverBumps() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyModsDeep(store, obj("a", "b"));
        assertNeverBumps(store);
        assertTrue(store.readDocument().has(OpsCacheSchema.MODS_DEEP));
    }

    @Test
    void modsLightNeverBumps() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyModsLight(store, obj("a", "b"));
        assertNeverBumps(store);
        assertTrue(store.readDocument().has("mods_light"));
    }

    @Test
    void modrinthScanNeverBumps() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyModrinthScan(store, obj("a", "b"));
        assertNeverBumps(store);
        assertTrue(store.readDocument().has(OpsCacheSchema.MODRINTH_SCAN));
    }

    @Test
    void supportComposeAtNeverBumps() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applySupportComposeAt(store);
        assertNeverBumps(store);
        assertTrue(store.readDocument().has(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT));
    }

    @Test
    void backupVerifyWithoutSectionWritesNothing() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonObject before = store.readDocument();
        OpsCacheWriter.applyBackupVerify(store, "/b/world.zip", obj("ok", "yes"));
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());
    }

    @Test
    void eachSectionWriterBumpsOnce() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyRunningMods(store, new JsonArray());
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyIssuesLive(store, List.of());
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.refreshIssuesLive(
                store, true, 7.0, null, 48.0, IssueSuppressionStore.load(tmp.resolve("state.json"), "", ""));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyModsInventory(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyDiskJump(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyDiskProjection(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyWorldPressure(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applySoftHang(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyWeeklyDigest(store, obj("a", "b"), 4);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyBackupsLive(store, null, null);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        store.save(s -> s.document().add(OpsCacheSchema.BACKUPS_LIVE, new JsonObject()));
        int seeded = store.seq();
        OpsCacheWriter.applyBackupVerify(store, "/b/world.zip", obj("ok", "yes"));
        assertEquals(seeded + 1, store.seq());
        assertEquals(seeded + 1, store.readDocument().get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyBackupExternal(store, obj("a", "b"));
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyIncidentStories(store, IncidentStoryBuilder.Settings.defaults(), new JsonArray());
        assertBumpedOnce(store);
    }

    // ---------------------------------------------------------------- scan, ledger and reconcile writers

    private Path missingRollups() {
        return tmp.resolve("no-rollups.json");
    }

    private Path stateFile() {
        return tmp.resolve("state.json");
    }

    private static CrashMtimeScanner.ScanResult oneCrashScan() {
        CrashMtimeScanner.CrashEntry entry = new CrashMtimeScanner.CrashEntry(
                "crash-a.txt", 1_780_002_000L, 5200L, "Example crash", true,
                "mod_exception", "samplelib", null, "java.lang.IllegalStateException: example",
                null, null, "low", null, null, null);
        Map<String, Long> index = new LinkedHashMap<>();
        index.put("crash-a.txt", 1_780_002_000L);
        return new CrashMtimeScanner.ScanResult(Instant.now(), 1, 1, List.of(entry), index);
    }

    private static OpsLogTailScanner.ScanResult logScan(boolean hadNewData) {
        return new OpsLogTailScanner.ScanResult(
                Instant.now(), 0, List.of(), new JsonArray(), List.of(), List.of(), List.of(),
                List.of(), new JsonObject(), new JsonObject(), hadNewData);
    }

    private static JsonObject event(String type, String detail) {
        JsonObject ev = new JsonObject();
        ev.addProperty(OpsCacheSchema.EVENT_TIME, Instant.now().toString());
        ev.addProperty(OpsCacheSchema.EVENT_TYPE, type);
        ev.addProperty(OpsCacheSchema.EVENT_DETAIL, detail);
        ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_SCAN);
        return ev;
    }

    private static JsonObject episodeEndedSecondsAgo(long seconds) {
        JsonObject ep = new JsonObject();
        ep.addProperty("ended_at", Instant.now().minusSeconds(seconds).toString());
        ep.addProperty("narrative", "Sticky lag after players left");
        return ep;
    }

    private static JsonObject crashesWithOneEntry() {
        JsonObject row = new JsonObject();
        row.addProperty(OpsCacheSchema.ENTRY_FILE, "crash-a.txt");
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject crashes = new JsonObject();
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        return crashes;
    }

    private static JsonObject factsWithServerDir(Path serverDir) {
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        JsonObject facts = new JsonObject();
        facts.add("meta", meta);
        return facts;
    }

    @Test
    void lagResolutionNeverBumps() throws IOException {
        InMemoryOpsStore withoutSection = new InMemoryOpsStore();
        OpsCacheWriter.updateLagIssueResolution(withoutSection, 20.0, 40.0, 18.0, 50.0);
        assertNeverBumps(withoutSection);
        assertFalse(withoutSection.readDocument().has(OpsCacheSchema.LAG_ISSUES));

        InMemoryOpsStore withSection = new InMemoryOpsStore();
        JsonObject lagIssues = new JsonObject();
        lagIssues.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, new JsonArray());
        withSection.save(s -> s.document().add(OpsCacheSchema.LAG_ISSUES, lagIssues));
        OpsCacheWriter.updateLagIssueResolution(withSection, 20.0, 40.0, 18.0, 50.0);
        assertNeverBumps(withSection);
        assertTrue(withSection.readDocument().has(OpsCacheSchema.LAG_ISSUES));
    }

    @Test
    void quietLogScanDoesNotBump() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(s -> {
            s.document().add(OpsCacheSchema.MOD_LOG_ERRORS, new JsonObject());
            s.document().addProperty(OpsCacheSchema.UPDATED_AT, "2000-01-01T00:00:00Z");
        });
        OpsCacheWriter.applyOpsLogScanResult(store, missingRollups(), logScan(false), null, null, null);
        assertNeverBumps(store);
        assertEquals("2000-01-01T00:00:00Z",
                store.readDocument().get(OpsCacheSchema.UPDATED_AT).getAsString());
        assertTrue(store.readDocument().has(OpsCacheSchema.ACTIVITY));
    }

    @Test
    void logScanWithoutModLogErrorsBumpsEvenWhenQuiet() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyOpsLogScanResult(store, missingRollups(), logScan(false), null, null, null);
        assertBumpedOnce(store);
    }

    @Test
    void writeNothingCasesDoNotBump() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonObject before = store.readDocument();
        OpsCacheWriter.applyCrashAcks(store, stateFile());
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyIssueReview(store, "   ", false);
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyActivityBackfillChunk(store, List.of(), 0);
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());

        store = new InMemoryOpsStore();
        JsonArray old = new JsonArray();
        old.add(episodeEndedSecondsAgo(7200));
        OpsCacheWriter.applyPerformanceSpikeEvents(store, old);
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());

        store = new InMemoryOpsStore();
        OpsCacheWriter.reconcileFromFacts(store, stateFile(), missingRollups(), new JsonObject(), 72);
        assertNeverBumps(store);
        assertEquals(before, store.readDocument());
    }

    @Test
    void eachScanWriterBumpsOnce() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyScanResult(store, stateFile(), missingRollups(), oneCrashScan(),
                OpsCacheSchema.SOURCE_SCAN);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyActivityBackfillChunk(store, List.of(event("world_save", "World saved")), 1);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyOpsLogScanResult(store, missingRollups(), logScan(true), null, null, null);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyLagIncident(store, new JsonObject(), obj("incident_id", "inc-1"), null);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        JsonArray recent = new JsonArray();
        recent.add(episodeEndedSecondsAgo(60));
        OpsCacheWriter.applyPerformanceSpikeEvents(store, recent);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        store.save(s -> s.document().add(OpsCacheSchema.CRASHES, crashesWithOneEntry()));
        OpsCacheWriter.applyCrashAcks(store, stateFile());
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        OpsCacheWriter.applyIssueReview(store, "SOME_ISSUE", true);
        assertBumpedOnce(store);

        store = new InMemoryOpsStore();
        Path serverDir = Files.createDirectories(tmp.resolve("server"));
        OpsCacheWriter.reconcileFromFacts(store, stateFile(), missingRollups(), factsWithServerDir(serverDir), 72);
        assertBumpedOnce(store);
    }

    @Test
    void inMemoryStoreLeavesTheStateFileCounterAlone() throws IOException {
        Path state = stateFile();

        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyScanResult(store, state, missingRollups(), oneCrashScan(), OpsCacheSchema.SOURCE_SCAN);
        assertBumpedOnce(store);
        assertStateFileHasNoOpsCounter(state);

        store = new InMemoryOpsStore();
        store.save(s -> s.document().add(OpsCacheSchema.CRASHES, crashesWithOneEntry()));
        OpsCacheWriter.applyCrashAcks(store, state);
        assertBumpedOnce(store);
        assertStateFileHasNoOpsCounter(state);

        store = new InMemoryOpsStore();
        Path serverDir = Files.createDirectories(tmp.resolve("server"));
        OpsCacheWriter.reconcileFromFacts(store, state, missingRollups(), factsWithServerDir(serverDir), 72);
        assertBumpedOnce(store);
        assertStateFileHasNoOpsCounter(state);
    }

    /** Those writers still use the state file for crash indexes and acks, so it may exist; its counter must not. */
    private static void assertStateFileHasNoOpsCounter(Path state) throws IOException {
        if (Files.exists(state)) {
            assertFalse(StateManager.loadStateObject(state).has(OpsCacheSchema.OPS_CACHE_SEQ));
        }
    }
}
