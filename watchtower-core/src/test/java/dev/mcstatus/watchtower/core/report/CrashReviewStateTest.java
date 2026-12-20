package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import com.google.gson.JsonObject;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReviewStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        CrashReviewState.acknowledgeCrash(
                statePath, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"),
                "dashboard", null, null);
        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        String src = Files.readString(source());
        assertTrue(src.contains("return CrashReviewState.getAcknowledgedCrashes(statePath);"));
        assertTrue(src.contains(
                "CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, category, plainEnglish);"));
        assertFalse(method(src, "public static JsonObject getAcknowledgedCrashes").contains("loadState"));
    }

    @Test
    void ackRecordCarriesRuleId() {
        JsonObject rec = CrashReviewState.ackRecord("wtadmin", "2026-11-01T10:00:00+00:00",
                "crash.x.y", null, null);
        assertEquals("crash.x.y", rec.get("rule_id").getAsString());
        assertEquals("wtadmin", rec.get("by").getAsString());
        assertFalse(rec.has("category"));
        assertFalse(CrashReviewState.ackRecord("wtadmin", "2026-11-01T10:00:00+00:00", null, null, null)
                .has("rule_id"));
    }

    @Test
    void oldRecordWithoutRuleIdStillAcked() {
        JsonObject acks = new JsonObject();
        JsonObject old = new JsonObject();
        old.addProperty("ackedAt", "2026-10-20T13:00:00+00:00");
        old.addProperty("by", "wtadmin");
        acks.add("crash-a.txt", old);
        assertTrue(CrashReviewState.isCrashAcked(acks, "crash-a.txt"));
    }

    @Test
    void acknowledgeCrashStoresRuleId() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        CrashReviewState.acknowledgeCrash(statePath, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"),
                "dashboard", "crash.x.y", null, null);
        assertEquals("crash.x.y", StateManager.getAcknowledgedCrashes(statePath)
                .getAsJsonObject("crash-a.txt").get("rule_id").getAsString());
    }

    private static final Instant RACE_AT = Instant.parse("2026-10-11T12:00:00Z");

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private static JsonObject objectWith(String key, String... children) {
        JsonObject inner = new JsonObject();
        for (String child : children) {
            inner.add(child, new JsonObject());
        }
        JsonObject doc = new JsonObject();
        doc.add(key, inner);
        return doc;
    }

    @Test
    void acknowledgeCrashKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p ->
                CrashReviewState.acknowledgeCrash(p, "crash-a.txt", RACE_AT, "dashboard", null, null));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("acknowledged_crashes").has("crash-a.txt"));
    }

    @Test
    void unacknowledgeCrashKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                objectWith("acknowledged_crashes", "crash-a.txt", "crash-reports/crash-a.txt"),
                p -> CrashReviewState.unacknowledgeCrash(p, "crash-a.txt"));
        assertTrue(doc.has("other_process"));
        assertFalse(doc.getAsJsonObject("acknowledged_crashes").has("crash-a.txt"));
    }

    @Test
    void acknowledgeAllCrashesKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p ->
                CrashReviewState.acknowledgeAllCrashes(p, java.util.List.of("crash-a.txt", "crash-b.txt"),
                        RACE_AT, "dashboard"));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("acknowledged_crashes").has("crash-b.txt"));
    }

    @Test
    void recordAcknowledgedGroupKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p ->
                CrashReviewState.recordAcknowledgedGroup(p, "fp-1", RACE_AT, "dashboard", 3));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("acknowledged_groups").has("fp-1"));
    }

    @Test
    void dismissInboxItemKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p ->
                CrashReviewState.dismissInboxItem(p, "item-1", RACE_AT, "dashboard", "t", "b", "1.0"));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("inbox_dismissals").has("item-1"));
    }

    @Test
    void clearInboxItemKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                objectWith("inbox_dismissals", "item-1"),
                p -> CrashReviewState.clearInboxItem(p, "item-1"));
        assertTrue(doc.has("other_process"));
        assertFalse(doc.getAsJsonObject("inbox_dismissals").has("item-1"));
    }

    @Test
    void updateCrashMtimeIndexKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                objectWith("crash_mtime_index", "old.txt"),
                p -> CrashReviewState.updateCrashMtimeIndex(p, java.util.Map.of("a.txt", 5L)));
        assertTrue(doc.has("other_process"));
        assertEquals(5L, doc.getAsJsonObject("crash_mtime_index").get("a.txt").getAsLong());
    }

    @Test
    void updateCrashFingerprintIndexKeepsAnotherProcessWrite() throws Exception {
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                objectWith("crash_fp_index", "old.txt"),
                p -> CrashReviewState.updateCrashFingerprintIndex(p, java.util.Map.of("a.txt", "fp")));
        assertTrue(doc.has("other_process"));
        assertEquals("fp", doc.getAsJsonObject("crash_fp_index").get("a.txt").getAsString());
    }

    private dev.mcstatus.watchtower.core.storage.StorageHandle sqliteHandle;

    @org.junit.jupiter.api.AfterEach
    void closeSqliteHandle() {
        if (sqliteHandle != null) {
            sqliteHandle.close();
        }
    }

    private Path sqliteState() {
        sqliteHandle = dev.mcstatus.watchtower.core.storage.StorageHandles.of(temp);
        Path state = WatchtowerFiles.state(temp);
        sqliteHandle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.STATE,
                new InMemoryStateStore());
        sqliteHandle.engine(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.SQLITE);
        return state;
    }

    @Test
    void ackWorksOnTheSqliteEngine() throws Exception {
        Path state = sqliteState();
        CrashReviewState.acknowledgeCrash(state, "crash-a.txt", RACE_AT, "dashboard", null, null);
        assertTrue(CrashReviewState.getAcknowledgedCrashes(state).has("crash-a.txt"));
    }

    @Test
    void dismissWorksOnTheSqliteEngine() throws Exception {
        Path state = sqliteState();
        CrashReviewState.dismissInboxItem(state, "item-1", RACE_AT, "dashboard");
        assertTrue(CrashReviewState.getInboxDismissals(state).has("item-1"));
    }

    private static Path source() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        return path;
    }

    private static String method(String src, String signature) {
        int start = src.indexOf(signature);
        int end = src.indexOf("public static", start + signature.length());
        return src.substring(start, end);
    }

    @Test
    void unacknowledgeOfACrashThatIsNotAckedWritesNothing() throws Exception {
        Path statePath = temp.resolve("noop").resolve(WatchtowerFiles.STATE_FILENAME);
        CrashReviewState.unacknowledgeCrash(statePath, "crash-2026-01-01.txt");
        assertFalse(Files.exists(statePath), "nothing to undo, so no state file is made");
    }

    @Test
    void acknowledgeAllOfCrashesThatAreAlreadyAckedLeavesTheFileAlone() throws Exception {
        Path statePath = temp.resolve("again").resolve(WatchtowerFiles.STATE_FILENAME);
        java.util.List<String> files = java.util.List.of("crash-a.txt", "crash-b.txt");
        assertEquals(2, CrashReviewState.acknowledgeAllCrashes(statePath, files, Instant.parse("2026-10-11T12:00:00Z"), "me"));
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(946_684_800_000L);
        Files.setLastModifiedTime(statePath, old);
        assertEquals(0, CrashReviewState.acknowledgeAllCrashes(statePath, files, Instant.now(), "you"));
        assertEquals(old, Files.getLastModifiedTime(statePath), "nothing new, so the file is not rewritten");
    }

    @Test
    void clearingAnItemThatIsNotThereLeavesTheFileAsItIs() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        String text = "{\"inbox_dismissals\":   {\"other\": {}}, \"keep\":1}";
        Files.writeString(statePath, text);
        CrashReviewState.clearInboxItem(statePath, "item-absent");
        assertEquals(text, Files.readString(statePath), "no change, so no rewrite");
    }

    @Test
    void clearingWithNoDismissalsAtAllLeavesTheFileAsItIs() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        String text = "{\"keep\":   1}";
        Files.writeString(statePath, text);
        CrashReviewState.clearInboxItem(statePath, "item-absent");
        assertEquals(text, Files.readString(statePath), "no change, so no rewrite");
    }
}
