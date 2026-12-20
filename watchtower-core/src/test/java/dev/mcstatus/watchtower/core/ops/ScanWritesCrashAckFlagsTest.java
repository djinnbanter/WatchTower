package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G4 root cause: the fast crash scan wrote crash rows with no review flag, so a reviewed newest crash was
 * taken as the newest unreviewed one (the restart card named the wrong crash time).
 * The scan write must stamp {@code acknowledged} and {@code latest_unreviewed} like the ack and reconcile writes do.
 */
class ScanWritesCrashAckFlagsTest {

    @TempDir
    Path tmp;

    private static void crashAt(Path server, String name, Instant when) throws Exception {
        Path dir = Files.createDirectories(server.resolve("crash-reports"));
        Path f = dir.resolve(name);
        Files.writeString(f, "---- Minecraft Crash Report ----\n");
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.from(when));
    }

    @Test
    void scanStampsReviewFlagsAndTheScorecardNamesTheOlderUnreviewedCrash() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server"));
        Path state = tmp.resolve("state.json");
        Path rollups = tmp.resolve("no-rollups.json");
        Instant oldAt = Instant.now().minusSeconds(3 * 86400L).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        crashAt(server, "crash-old.txt", oldAt);
        crashAt(server, "crash-new.txt", Instant.now().minusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        StateManager.acknowledgeCrash(state, "crash-new.txt", Instant.now());
        InMemoryOpsStore store = new InMemoryOpsStore();

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state, false);
        OpsCacheWriter.applyScanResult(store, state, rollups, scan, OpsCacheSchema.SOURCE_SCAN);

        JsonObject cache = store.readDocument();
        JsonObject crashes = cache.getAsJsonObject(OpsCacheSchema.CRASHES);
        assertEquals(1, crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt());
        JsonArray entries = crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES);
        for (var el : entries) {
            JsonObject row = el.getAsJsonObject();
            assertTrue(row.has("acknowledged"), "row " + row.get("file") + " carries no acknowledged flag");
            boolean isNew = row.get("file").getAsString().equals("crash-new.txt");
            assertEquals(isNew, row.get("acknowledged").getAsBoolean(), row.get("file").getAsString());
        }
        assertTrue(crashes.has("latest_unreviewed"), "no latest_unreviewed written by the scan");
        assertEquals("crash-old.txt", crashes.getAsJsonObject("latest_unreviewed").get("file").getAsString());

        JsonObject card = ScorecardBuilder.build(cache, null, 19.5, 50, 8);
        assertEquals(oldAt.toEpochMilli() / 1000,
                Instant.parse(card.getAsJsonObject("crashes").get("latest_unreviewed_at").getAsString())
                        .getEpochSecond(),
                "the restart card must use the unreviewed crash's time, not the newest crash overall");
    }

    @Test
    void scanWithEverythingReviewedHasNoLatestUnreviewed() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server2"));
        Path state = tmp.resolve("state2.json");
        crashAt(server, "crash-a.txt", Instant.now().minusSeconds(3600));
        StateManager.acknowledgeCrash(state, "crash-a.txt", Instant.now());
        InMemoryOpsStore store = new InMemoryOpsStore();

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state, false);
        OpsCacheWriter.applyScanResult(store, state, tmp.resolve("no-rollups2.json"), scan, OpsCacheSchema.SOURCE_SCAN);

        JsonObject crashes = store.readDocument().getAsJsonObject(OpsCacheSchema.CRASHES);
        assertFalse(crashes.has("latest_unreviewed"));
        assertTrue(crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject()
                .get("acknowledged").getAsBoolean());
    }

    /** I1: the fast scan lists files missing from the fingerprint ledger first, so row 0 is not the newest. */
    @Test
    void newestUnreviewedWinsWhenTheScanListsAnOlderUnledgeredCrashFirst() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server3"));
        Path state = tmp.resolve("state3.json");
        Instant olderAt = Instant.now().minusSeconds(3 * 86400L).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant newerAt = Instant.now().minusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        crashAt(server, "crash-older.txt", olderAt);
        crashAt(server, "crash-newer.txt", newerAt);
        // Only the newer file is in the ledger, so the scan walks the older one first.
        StateManager.updateCrashFingerprintIndex(state, java.util.Map.of("crash-newer.txt", "fp-newer"));
        InMemoryOpsStore store = new InMemoryOpsStore();

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state, false);
        OpsCacheWriter.applyScanResult(store, state, tmp.resolve("no-rollups3.json"), scan, OpsCacheSchema.SOURCE_SCAN);

        JsonObject cache = store.readDocument();
        JsonObject crashes = cache.getAsJsonObject(OpsCacheSchema.CRASHES);
        assertEquals("crash-newer.txt", crashes.getAsJsonObject("latest_unreviewed").get("file").getAsString());
        assertEquals("crash-newer.txt", crashes.getAsJsonObject(OpsCacheSchema.CRASHES_LATEST).get("file").getAsString());
        assertEquals("crash-newer.txt",
                crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject().get("file").getAsString());
        JsonObject card = ScorecardBuilder.build(cache, null, 19.5, 50, 8);
        assertEquals(newerAt.getEpochSecond(),
                Instant.parse(card.getAsJsonObject("crashes").get("latest_unreviewed_at").getAsString())
                        .getEpochSecond());
    }

    /** I2: an ack that lands between the scan's ack read and its save must not be overwritten by stale flags. */
    @Test
    void anAckThatLandsMidScanIsNotLost() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server4"));
        Path state = tmp.resolve("state4.json");
        crashAt(server, "crash-a.txt", Instant.now().minusSeconds(3600));
        InMemoryOpsStore store = new InMemoryOpsStore();
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state, false);

        dev.mcstatus.watchtower.core.ops.write.CrashAckSync.afterAckReadHook = () -> {
            try {
                StateManager.acknowledgeCrash(state, "crash-a.txt", Instant.now());
                OpsCacheWriter.applyCrashAcks(store, state);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        try {
            OpsCacheWriter.applyScanResult(store, state, tmp.resolve("no-rollups4.json"), scan, OpsCacheSchema.SOURCE_SCAN);
        } finally {
            dev.mcstatus.watchtower.core.ops.write.CrashAckSync.afterAckReadHook = null;
        }

        JsonObject crashes = store.readDocument().getAsJsonObject(OpsCacheSchema.CRASHES);
        assertEquals(0, crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt());
        assertFalse(crashes.has("latest_unreviewed"));
        assertTrue(crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject()
                .get("acknowledged").getAsBoolean());
    }
}
