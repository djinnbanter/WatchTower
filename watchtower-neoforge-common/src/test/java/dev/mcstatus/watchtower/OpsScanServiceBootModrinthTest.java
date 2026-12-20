package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.collect.mods.CliUndoNote;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** beta.23 T7: one Modrinth scan at every start; plus the command-line undo note read by the inventory scan. */
class OpsScanServiceBootModrinthTest {

    @TempDir
    Path serverDir;

    private final AtomicInteger starts = new AtomicInteger();

    @BeforeEach
    void setUp() {
        OpsScanService.resetBootScanForTests();
        OpsScanService.modrinthScanStarter = s -> starts.incrementAndGet();
    }

    @AfterEach
    void tearDown() {
        OpsScanService.resetBootScanForTests();
    }

    private void conf(String text) throws Exception {
        Files.createDirectories(WatchtowerFiles.conf(serverDir).getParent());
        // The scans here must not start the async mods deep job: it writes into the temp dir and sets shared state.
        Files.writeString(WatchtowerFiles.conf(serverDir), text + "MODS_DEEP_ON_JAR_CHANGE=false\n");
    }

    private void finishSetup() throws Exception {
        JsonObject saved = new JsonObject();
        saved.addProperty("completedAt", 1_700_000_000_000L);
        new SetupWizardStore(WatchtowerPaths.watchtowerRoot(serverDir)).write(saved);
    }

    private void jar(String name) throws Exception {
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve(name), "bytes-" + name);
    }

    @Test
    void lookupOnAndUnchangedJarsStillStartsOneScan() throws Exception {
        conf("MODRINTH_LOOKUP=true\n");
        finishSetup();
        jar("a.jar");
        ServerContext server = new StubContext(serverDir);
        OpsScanService.scanModsInventory(server);
        assertEquals(1, starts.get());
        OpsScanService.scanModsInventory(server);
        assertEquals(1, starts.get(), "only the first scan after start begins one");
    }

    @Test
    void modChangeOnTheFirstScanDoesNotAddASecondScan() throws Exception {
        conf("MODRINTH_LOOKUP=true\nMODRINTH_AUTO_SCAN_ON_MOD_CHANGES=true\n");
        finishSetup();
        jar("a.jar");
        ServerContext server = new StubContext(serverDir);
        OpsScanService.scanModsInventory(server, false);
        jar("b.jar");
        OpsScanService.scanModsInventory(server);
        assertEquals(1, starts.get());
    }

    @Test
    void lookupOffStartsNothing() throws Exception {
        conf("MODRINTH_LOOKUP=false\n");
        finishSetup();
        jar("a.jar");
        OpsScanService.scanModsInventory(new StubContext(serverDir));
        assertEquals(0, starts.get());
    }

    @Test
    void setupNotFinishedStartsNothing() throws Exception {
        conf("MODRINTH_LOOKUP=true\n");
        jar("a.jar");
        OpsScanService.scanModsInventory(new StubContext(serverDir));
        assertEquals(0, starts.get());
    }

    @Test
    void disasterRecoveryModeStartsNothing() {
        ReportConfig dr = ReportConfig.fromMap(Map.of("MODRINTH_LOOKUP", "true", "REPORT_MODE", "dr"));
        ReportConfig live = ReportConfig.fromMap(Map.of("MODRINTH_LOOKUP", "true"));
        assertFalse(OpsScanService.bootModrinthScanWanted(dr, true));
        assertTrue(OpsScanService.bootModrinthScanWanted(live, true));
        assertFalse(OpsScanService.bootModrinthScanWanted(live, false));
    }

    // --- consumeCliUndoNote at the service level ---

    private static JsonObject row(String jar, String modId, String version) {
        JsonObject o = new JsonObject();
        o.addProperty("jar", jar);
        o.addProperty("mod_id", modId);
        o.addProperty("display_name", modId);
        o.addProperty("version", version);
        o.addProperty("size", 100L);
        o.addProperty("mtime", 1000L);
        return o;
    }

    private void writeNote() {
        assertTrue(CliUndoNote.write(serverDir, "mut_1", Instant.now(), List.of(
                new dev.mcstatus.watchtower.core.collect.mods.ModUpdateUndoService.RestoredEntry(
                        "a", "a-2.0.jar", "a-1.0.jar", "1.0", "2.0", "bk_a"))));
    }

    @Test
    void matchingNoteGivesOneWatchtowerEntryAndNoteIsDeleted() {
        writeNote();
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-1.0.jar", "a", "1.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);

        CliUndoNote.Applied applied = OpsScanService.consumeCliUndoNote(new StubContext(serverDir), now, diff, true);

        JsonObject entry = applied.undoEntry();
        assertNotNull(entry);
        assertEquals("watchtower", entry.get("source").getAsString());
        assertEquals("restored",
                entry.getAsJsonArray("items").get(0).getAsJsonObject().get("kind").getAsString());
        assertNull(ModHistoryStore.fromInventoryDiff(applied.remainingDiff(), Instant.now()));
        assertFalse(Files.exists(CliUndoNote.path(serverDir)));
    }

    @Test
    void deferredConsumeKeepsTheNoteForTheCallerToDelete() {
        writeNote();
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-1.0.jar", "a", "1.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);

        CliUndoNote.Applied applied =
                OpsScanService.consumeCliUndoNote(new StubContext(serverDir), now, diff, true, true);

        assertNotNull(applied.undoEntry());
        assertTrue(Files.exists(CliUndoNote.path(serverDir)));
    }

    @Test
    void mismatchedNoteIsIgnoredAndDeleted() {
        writeNote();
        JsonArray before = new JsonArray();
        before.add(row("a-2.0.jar", "a", "2.0"));
        JsonArray now = new JsonArray();
        now.add(row("a-3.0.jar", "a", "3.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, before);

        CliUndoNote.Applied applied = OpsScanService.consumeCliUndoNote(new StubContext(serverDir), now, diff, true);

        assertNull(applied.undoEntry());
        assertNotNull(ModHistoryStore.fromInventoryDiff(applied.remainingDiff(), Instant.now()));
        assertFalse(Files.exists(CliUndoNote.path(serverDir)));
    }

    @Test
    void validNoteWithNothingChangedIsDeleted() {
        writeNote();
        JsonArray now = new JsonArray();
        now.add(row("a-1.0.jar", "a", "1.0"));
        JsonObject diff = ModsInventoryDiff.diff(now, now);

        CliUndoNote.Applied applied = OpsScanService.consumeCliUndoNote(new StubContext(serverDir), now, diff, false);

        assertNull(applied.undoEntry());
        assertFalse(Files.exists(CliUndoNote.path(serverDir)));
    }

    private static WatchtowerSample.Sample emptySample() {
        return new WatchtowerSample.Sample(
                50, 20, 0, -1, -1, 0, List.of(),
                new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH),
                new WatchtowerSample.HeapMb(100, 200, 512),
                List.of(),
                List.of());
    }

    private static class StubContext implements ServerContext {
        private final Path dir;

        StubContext(Path dir) {
            this.dir = dir;
        }

        @Override
        public Path serverDirectory() {
            return dir;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
            return false;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        @Override
        public int playerCount() {
            return 0;
        }

        @Override
        public String modId() {
            return "watchtower";
        }

        @Override
        public String modVersion() {
            return "test";
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }

        @Override
        public Logger logger() {
            return LoggerFactory.getLogger("OpsScanServiceBootModrinthTest");
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return new ArrayList<>();
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return emptySample();
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return emptySample();
        }

        @Override
        public double smoothedMspt() {
            return 50;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }
    }
}
