package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CrashMtimeScannerTest {

    @TempDir
    Path temp;

    @Test
    void scan_backgroundBudgetPreferMissingFingerprints() throws IOException {
        Path server = temp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Path statePath = temp.resolve("state.json");

        String fmlBody = """
                ---- Minecraft Crash Report ----
                Description: Mod loading failures have occurred; consult the issue messages for more details
                net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed
                -- Mod loading issue for: alloyed --
                """;
        // Seed fingerprint ledger with one "already known" crash so boot-seed is off.
        Files.writeString(crashDir.resolve("already-known.txt"), fmlBody, StandardCharsets.UTF_8);
        CrashMtimeScanner.ScanResult seed = CrashMtimeScanner.scan(server.toString(), statePath);
        StateManager.updateCrashMtimeIndex(statePath, seed.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, seed.updatedFingerprints());
        assertFalse(StateManager.getCrashFingerprintIndex(statePath).isEmpty());

        // Add older historical crashes that still need enrichment.
        for (int i = 0; i < 3; i++) {
            Path crash = crashDir.resolve("historical-" + i + ".txt");
            Files.writeString(crash, fmlBody, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(crash, java.nio.file.attribute.FileTime.fromMillis(1_000L * (i + 1)));
        }

        CrashMtimeScanner.ScanResult catchUp = CrashMtimeScanner.scan(server.toString(), statePath);
        long enrichedHistorical = catchUp.entries().stream()
                .filter(e -> e.file().startsWith("historical-"))
                .filter(e -> e.failureKind() != null && !e.failureKind().isBlank()
                        && !"unknown".equalsIgnoreCase(e.failureKind()))
                .count();
        assertEquals(3, enrichedHistorical, "background poll should enrich missing-FP historical crashes first");
    }

    @Test
    void scan_detectsNewCrashAndUpdatesIndex() throws IOException {
        Path server = temp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Path statePath = temp.resolve("state.json");

        Path crash = crashDir.resolve("crash-test.txt");
        Files.writeString(crash, """
                ---- Minecraft Crash Report ----
                Description: Watchdog timeout
                """, StandardCharsets.UTF_8);

        CrashMtimeScanner.ScanResult first = CrashMtimeScanner.scan(server.toString(), statePath);
        assertEquals(1, first.newCount());
        assertEquals(1, first.unreviewed());
        assertEquals(1, first.entries().size());
        assertFalse(first.entries().get(0).displayLabel().isBlank());
        assertNotNull(first.entries().get(0).plainEnglish());
        assertFalse(first.entries().get(0).plainEnglish().isBlank());

        StateManager.updateCrashMtimeIndex(statePath, first.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, first.updatedFingerprints());

        CrashMtimeScanner.ScanResult second = CrashMtimeScanner.scan(server.toString(), statePath);
        assertEquals(0, second.newCount());
        assertEquals(1, second.unreviewed());
        // Unchanged fingerprint → no re-narrate (blank plain_english on this pass; preserve via ops merge)
        assertTrue(second.entries().get(0).plainEnglish() == null
                || second.entries().get(0).plainEnglish().isBlank());

        Map<String, Long> index = StateManager.getCrashMtimeIndex(statePath);
        assertTrue(index.containsKey("crash-test.txt"));
    }

    @Test
    void scan_forceReenrich_reclassifiesUnchangedFingerprints() throws IOException {
        Path server = temp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Path statePath = temp.resolve("state.json");

        Files.writeString(crashDir.resolve("fml-load.txt"), """
                ---- Minecraft Crash Report ----
                Description: Mod loading failures have occurred; consult the issue messages for more details
                net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed
                -- Mod loading issue for: alloyed --
                """, StandardCharsets.UTF_8);

        CrashMtimeScanner.ScanResult first = CrashMtimeScanner.scan(server.toString(), statePath);
        StateManager.updateCrashMtimeIndex(statePath, first.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, first.updatedFingerprints());

        CrashMtimeScanner.ScanResult forced = CrashMtimeScanner.scan(
                server.toString(), statePath, true, true);
        assertEquals(1, forced.entries().size());
        // Was mod_load_dependency. LL4 G5: the report says the load failed, not that a dependency is missing.
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, forced.entries().get(0).failureKind());
        assertEquals("alloyed", forced.entries().get(0).primaryModId());
        assertNotNull(forced.entries().get(0).plainEnglish());
        assertFalse(forced.entries().get(0).plainEnglish().isBlank());
    }

    @Test
    void scan_classifiesWatchdogAndModLoadHead() throws IOException {
        Path server = temp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Path statePath = temp.resolve("state.json");

        Files.writeString(crashDir.resolve("watchdog.txt"), """
                ---- Minecraft Crash Report ----
                Description: Watching Server
                java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds
                at TRANSFORMER/squaremap@1.3.2/xyz.jpenilla.squaremap.common.util.chunksnapshot.VanillaChunkSnapshotProvider.chunkIfGenerated(VanillaChunkSnapshotProvider.java:97)
                """, StandardCharsets.UTF_8);

        Files.writeString(crashDir.resolve("fml-load.txt"), """
                ---- Minecraft Crash Report ----
                Description: Mod loading failures have occurred; consult the issue messages for more details
                net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed
                -- Mod loading issue for: alloyed --
                """, StandardCharsets.UTF_8);

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), statePath);
        assertEquals(2, scan.entries().size());

        CrashMtimeScanner.CrashEntry watchdog = scan.entries().stream()
                .filter(e -> "watchdog.txt".equals(e.file()))
                .findFirst()
                .orElseThrow();
        assertEquals(CrashClassifier.FK_WATCHDOG_PREGEN, watchdog.failureKind());
        assertEquals("squaremap", watchdog.stallModId());

        CrashMtimeScanner.CrashEntry fml = scan.entries().stream()
                .filter(e -> "fml-load.txt".equals(e.file()))
                .findFirst()
                .orElseThrow();
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, fml.failureKind());
        assertEquals("alloyed", fml.primaryModId());
    }

    // LL4 task 11 round 1: rows read by an older jar are read again, so their kind and words are the new ones.
    @Test
    void theStoredRowFormatIsNew() {
        assertEquals(6, CrashMtimeScanner.HEAD_FORMAT);
    }

    @Test
    void scan_persistsStackFramesModFileAndWatchdogTickMsIntoOpsCache() throws IOException {
        Path server = temp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Path statePath = temp.resolve("state.json");

        Files.writeString(crashDir.resolve("watchdog.txt"), """
                ---- Minecraft Crash Report ----
                Description: Watching Server
                java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds
                \tat TRANSFORMER/squaremap@1.3.2/xyz.jpenilla.squaremap.common.util.chunksnapshot.VanillaChunkSnapshotProvider.chunkIfGenerated(VanillaChunkSnapshotProvider.java:97)
                Mod File: squaremap-neoforge-1.3.2.jar
                """, StandardCharsets.UTF_8);

        CrashMtimeScanner.ScanResult first = CrashMtimeScanner.scan(server.toString(), statePath);
        StateManager.updateCrashMtimeIndex(statePath, first.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, first.updatedFingerprints());

        CrashMtimeScanner.CrashEntry entry = first.entries().get(0);
        assertEquals("squaremap-neoforge", entry.modFile());
        assertNotNull(entry.stackFrames());
        assertFalse(entry.stackFrames().isEmpty());
        assertEquals(60_000, entry.watchdogTickMs());

        JsonObject block1 = dev.mcstatus.watchtower.core.ops.write.CacheBlocks.buildCrashesBlock(first, "scan");
        JsonObject row1 = block1.getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals("squaremap-neoforge", row1.get("mod_file").getAsString());
        assertTrue(row1.getAsJsonArray("stack_frames").size() > 0);
        assertEquals(60_000, row1.get("watchdog_tick_ms").getAsInt());

        // Subsequent un-narrated poll carries stack_frames, mod_file, watchdog_tick_ms from prior ops-cache.
        CrashMtimeScanner.ScanResult second = CrashMtimeScanner.scan(server.toString(), statePath);
        JsonObject priorCache = new JsonObject();
        priorCache.add("crashes", block1);
        JsonObject block2 = dev.mcstatus.watchtower.core.ops.write.CacheBlocks.buildCrashesBlock(second, "scan", priorCache);
        JsonObject row2 = block2.getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals("squaremap-neoforge", row2.get("mod_file").getAsString());
        assertTrue(row2.getAsJsonArray("stack_frames").size() > 0);
        assertEquals(60_000, row2.get("watchdog_tick_ms").getAsInt());
    }

    // Crash re-read on a rulebook change: the book version is part of the ledger stamp.
    private static final String FML_BODY = """
            ---- Minecraft Crash Report ----
            Description: Mod loading failures have occurred; consult the issue messages for more details
            net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed
            -- Mod loading issue for: alloyed --
            """;

    @org.junit.jupiter.api.AfterEach
    void resetBook() {
        CrashMtimeScanner.setBookVersionForTest(null);
        CrashMtimeScanner.forceWeakHeadsForTest(false);
        CrashMtimeScanner.setBookVersionSupplierForTest(null);
    }

    private Path crashDir() throws IOException {
        Path dir = temp.resolve("server/crash-reports");
        Files.createDirectories(dir);
        return dir;
    }

    private void writeCrashes(int count) throws IOException {
        Path dir = crashDir();
        for (int i = 0; i < count; i++) {
            Path f = dir.resolve(count == 1 ? "fml-load.txt" : "fml-" + i + ".txt");
            Files.writeString(f, FML_BODY, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(1_000_000L + 1_000L * i));
        }
    }

    private CrashMtimeScanner.ScanResult settle() throws IOException {
        Path statePath = temp.resolve("state.json");
        CrashMtimeScanner.ScanResult r = CrashMtimeScanner.scan(temp.resolve("server").toString(), statePath);
        StateManager.updateCrashMtimeIndex(statePath, r.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, r.updatedFingerprints());
        return r;
    }

    @Test
    void scan_sameBook_doesNotRereadLedgeredCrashes() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        settle();
        long before = CrashMtimeScanner.headParseCount();
        settle();
        assertEquals(before, CrashMtimeScanner.headParseCount());
    }

    @Test
    void scan_bookChange_rereadsLedgeredCrash() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        settle();
        long before = CrashMtimeScanner.headParseCount();
        CrashMtimeScanner.setBookVersionForTest("b2");
        CrashMtimeScanner.ScanResult r = settle();
        assertEquals(before + 1, CrashMtimeScanner.headParseCount());
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, r.entries().get(0).failureKind());
    }

    @Test
    void scan_blankBookVersion_isStable() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("");
        writeCrashes(1);
        settle();
        long before = CrashMtimeScanner.headParseCount();
        settle();
        assertEquals(before, CrashMtimeScanner.headParseCount());
        assertTrue(StateManager.getCrashFingerprintIndex(temp.resolve("state.json")).get("fml-load.txt")
                .endsWith("|b-"));
    }

    @Test
    void scan_bookChange_keepsReviewedCrashReviewed() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        settle();
        StateManager.acknowledgeCrash(temp.resolve("state.json"), "fml-load.txt", java.time.Instant.now());
        assertEquals(0, settle().unreviewed());
        CrashMtimeScanner.setBookVersionForTest("b2");
        assertEquals(0, settle().unreviewed());
    }

    @Test
    void scan_bookChange_catchesUpWithinBudget() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(45);
        for (int i = 0; i < 4; i++) {
            settle();
        }
        long base = CrashMtimeScanner.headParseCount();
        settle();
        assertEquals(base, CrashMtimeScanner.headParseCount(), "settled under b1");
        CrashMtimeScanner.setBookVersionForTest("b2");
        long[] rises = new long[4];
        for (int i = 0; i < 4; i++) {
            long before = CrashMtimeScanner.headParseCount();
            settle();
            rises[i] = CrashMtimeScanner.headParseCount() - before;
        }
        assertArrayEquals(new long[] {20, 20, 5, 0}, rises);
    }

    @Test
    void scan_bookChange_weakRereadKeepsLabelAndStamps() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        assertFalse(settle().entries().get(0).displayLabel().isBlank());
        CrashMtimeScanner.setBookVersionForTest("b2");
        CrashMtimeScanner.forceWeakHeadsForTest(true);
        CrashMtimeScanner.ScanResult weak = settle();
        assertTrue(weak.entries().get(0).displayLabel() == null || weak.entries().get(0).displayLabel().isBlank());
        assertTrue(StateManager.getCrashFingerprintIndex(temp.resolve("state.json")).get("fml-load.txt")
                .endsWith("|bb2"));
        long before = CrashMtimeScanner.headParseCount();
        settle();
        assertEquals(before, CrashMtimeScanner.headParseCount());
    }

    // Gate-fix, review S2: unledgered files with a weak head must not take narrate slots on every poll.
    @Test
    void scan_weakFirstReads_doNotStarveTheBookChangeReread() throws IOException {
        Path dir = crashDir();
        CrashMtimeScanner.setBookVersionForTest("b1");
        for (int i = 0; i < 5; i++) {
            Path f = dir.resolve("old-" + i + ".txt");
            Files.writeString(f, FML_BODY, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(1_000_000L + 1_000L * i));
        }
        settle();
        CrashMtimeScanner.forceWeakHeadsForTest(true);
        for (int i = 0; i < 25; i++) {
            Path f = dir.resolve("weak-" + i + ".txt");
            Files.writeString(f, FML_BODY, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(5_000_000L + 1_000L * i));
        }
        settle();
        settle();
        CrashMtimeScanner.setBookVersionForTest("b2");
        settle();
        java.util.Map<String, String> ledger = StateManager.getCrashFingerprintIndex(temp.resolve("state.json"));
        for (int i = 0; i < 5; i++) {
            assertTrue(ledger.get("old-" + i + ".txt").endsWith("|bb2"), "old-" + i + " " + ledger.get("old-" + i + ".txt"));
        }
    }

    // Gate-fix, review M4: a rewritten crash file whose head comes back weak keeps its new content.
    @Test
    void scan_rewrittenFileWithAWeakHead_keepsTheNewContent() throws IOException {
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        settle();
        Path f = crashDir().resolve("fml-load.txt");
        Files.writeString(f, FML_BODY + "-- another section --\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(9_000_000L));
        CrashMtimeScanner.forceWeakHeadsForTest(true);
        CrashMtimeScanner.ScanResult r = settle();
        assertFalse(r.entries().get(0).displayLabel() == null || r.entries().get(0).displayLabel().isBlank());
    }

    // Gate-fix, review M5: the book version is read once per scan, so a swap in the middle gives one stamp.
    @Test
    void scan_readsTheBookVersionOnce() throws IOException {
        writeCrashes(3);
        int[] reads = {0};
        CrashMtimeScanner.setBookVersionSupplierForTest(() -> "b" + (++reads[0]));
        try {
            settle();
        } finally {
            CrashMtimeScanner.setBookVersionSupplierForTest(null);
        }
        assertEquals(1, reads[0]);
        java.util.Set<String> tails = new java.util.TreeSet<>();
        StateManager.getCrashFingerprintIndex(temp.resolve("state.json"))
                .values().forEach(v -> tails.add(v.substring(v.lastIndexOf("|b"))));
        assertEquals(1, tails.size(), tails.toString());
    }

    @Test
    void reconcile_bookChange_parsesAgain() throws IOException {
        CrashMtimeScanner.clearHeadCache();
        CrashMtimeScanner.setBookVersionForTest("b1");
        writeCrashes(1);
        Path statePath = temp.resolve("state.json");
        String server = temp.resolve("server").toString();
        CrashMtimeScanner.scanForReconcile(server, statePath, 0);
        long once = CrashMtimeScanner.headParseCount();
        CrashMtimeScanner.scanForReconcile(server, statePath, 0);
        assertEquals(once, CrashMtimeScanner.headParseCount());
        CrashMtimeScanner.setBookVersionForTest("b2");
        CrashMtimeScanner.scanForReconcile(server, statePath, 0);
        assertEquals(once + 1, CrashMtimeScanner.headParseCount());
    }
}
