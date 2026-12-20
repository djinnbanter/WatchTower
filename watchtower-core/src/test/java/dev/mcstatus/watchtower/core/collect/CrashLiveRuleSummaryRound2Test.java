package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.CrashReviewState;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R66 live crash fix, round 2: servers upgraded from an older jar get the sentence once for crashes they
 * already scanned; the sqlite row is checked from the file, not from memory; the saved row only borrows the
 * prior sentence when the same rule matched.
 */
class CrashLiveRuleSummaryRound2Test {

    private static final String FILE = "crash-2026-04-21_21.35.01-server.txt";

    @TempDir
    Path tmp;

    @AfterAll
    static void closeStores() throws Exception {
        OpsStoreTestAdapters.cleanUp();
    }

    private Path serverWithTheCrash() throws Exception {
        Path server = tmp.resolve("server");
        Path crashes = Files.createDirectories(server.resolve("crash-reports"));
        try (InputStream in = CrashLiveRuleSummaryRound2Test.class
                .getResourceAsStream("/crash-live/ticking-block-create.txt")) {
            assertNotNull(in, "test resource");
            Files.write(crashes.resolve(FILE), in.readAllBytes());
        }
        return server;
    }

    private static void save(Path state, CrashMtimeScanner.ScanResult scan) throws Exception {
        StateManager.updateCrashMtimeIndex(state, scan.updatedIndex());
        StateManager.updateCrashFingerprintIndex(state, scan.updatedFingerprints());
    }

    /** A ledger as an older jar wrote it: the plain file|mtime|size value, no head-format mark. */
    private static void seedOldJarLedger(Path state, CrashMtimeScanner.CrashEntry e) throws Exception {
        StateManager.updateCrashMtimeIndex(state, Map.of(e.file(), e.mtime()));
        StateManager.updateCrashFingerprintIndex(state, Map.of(e.file(),
                CrashMtimeScanner.fingerprint(e.file(), e.mtime(), e.size())));
    }

    @Test
    void anOlderJarsLedgerIsRenarratedOnceAndKeepsItsReviewState() throws Exception {
        Path server = serverWithTheCrash();
        Path state = tmp.resolve("state.json");
        CrashMtimeScanner.CrashEntry probe = CrashMtimeScanner.scan(server.toString(), tmp.resolve("probe.json"))
                .entries().get(0);
        seedOldJarLedger(state, probe);
        CrashReviewState.acknowledgeCrash(state, FILE, Instant.parse("2026-11-01T10:00:00Z"), "tester", "x", "x");

        CrashMtimeScanner.ScanResult first = CrashMtimeScanner.scan(server.toString(), state);
        assertNotNull(first.entries().get(0).ruleSummary(), "old ledger: the sentence arrives on the first scan");
        assertEquals(0, first.unreviewed(), "the review of that file is kept");
        save(state, first);

        CrashMtimeScanner.ScanResult second = CrashMtimeScanner.scan(server.toString(), state);
        assertNull(second.entries().get(0).ruleSummary(), "second scan does not narrate again");
        assertEquals(0, second.unreviewed());
    }

    @Test
    void sqliteRowReadBackFromTheFileCarriesTheSentenceAndTicking() throws Exception {
        Path server = serverWithTheCrash();
        Path state = tmp.resolve("state2.json");
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state);
        Path db = tmp.resolve("reopen.db");

        java.sql.Connection c1 = SqliteTestSupport.openFile(db);
        SqliteSchema.createVersion1(c1);
        SqliteWriter w1 = new SqliteWriter(c1, SqliteTestSupport.loadRealDriver());
        w1.start();
        SqliteOpsStore store = SqliteOpsStore.open(w1, state);
        OpsCacheWriter.applyScanResult(store, state, tmp.resolve("no-rollups.json"), scan, OpsCacheSchema.SOURCE_SCAN);
        store.flush();
        StorageTestHooks.closeWriter(w1);

        SqliteWriter w2 = new SqliteWriter(SqliteTestSupport.openFile(db), SqliteTestSupport.loadRealDriver());
        w2.start();
        try {
            JsonObject row = SqliteOpsStore.open(w2, state).readDocument()
                    .getAsJsonObject(OpsCacheSchema.CRASHES).getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)
                    .get(0).getAsJsonObject();
            assertTrue(row.has("rule_summary") && !row.get("rule_summary").getAsString().isBlank(),
                    "sentence read back from the database file");
            assertEquals("create:encased_fluid_pipe", row.getAsJsonObject("ticking").get("type").getAsString());
        } finally {
            StorageTestHooks.closeWriter(w2);
        }
    }

    private static CrashMtimeScanner.CrashEntry entry(String ruleId, String sentence, JsonObject ticking) {
        return new CrashMtimeScanner.CrashEntry(FILE, 1_000L, 10L, "label", false, "mod_runtime", null, null,
                null, "plain", null, null, new JsonArray(), null, "fp", ruleId, sentence, ticking);
    }

    private static JsonObject entryRow(OpsStore store) throws Exception {
        return store.readDocument().getAsJsonObject(OpsCacheSchema.CRASHES)
                .getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject();
    }

    private void apply(OpsStore store, Path state, CrashMtimeScanner.CrashEntry e) throws Exception {
        CrashMtimeScanner.ScanResult scan = new CrashMtimeScanner.ScanResult(
                Instant.now(), 0, 1, List.of(e), Map.of(), Map.of());
        OpsCacheWriter.applyScanResult(store, state, tmp.resolve("no-rollups.json"), scan, OpsCacheSchema.SOURCE_SCAN);
    }

    @Test
    void thePriorSentenceAndTickingAreCarriedOnlyForTheSameRule() throws Exception {
        JsonObject ticking = new JsonObject();
        ticking.addProperty("kind", "block_entity");
        ticking.addProperty("type", "create:encased_fluid_pipe");
        Path state = tmp.resolve("carry-state.json");
        for (OpsStoreTestAdapters.Named a : OpsStoreTestAdapters.all()) {
            OpsStore store = a.store();
            apply(store, state, entry("crash.world.ticking-block", "The block crashed.", ticking));
            apply(store, state, entry("crash.world.ticking-block", null, null));
            assertEquals("The block crashed.", entryRow(store).get("rule_summary").getAsString(),
                    a.name() + ": same rule keeps the sentence");
            assertTrue(entryRow(store).has("ticking"), a.name() + ": same rule keeps ticking");

            apply(store, state, entry("crash.mod.runtime", null, null));
            assertFalse(entryRow(store).has("rule_summary"), a.name() + ": another rule drops the sentence");
            assertFalse(entryRow(store).has("ticking"), a.name() + ": another rule drops ticking");
        }
    }
}
