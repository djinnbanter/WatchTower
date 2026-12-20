package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Support pack reads the stores the server hands out, never the record files (sprint 30a, Task 4). */
class SupportComposeServiceTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private JsonObject composeManifest() throws Exception {
        Path out = Files.createDirectories(WatchtowerFiles.root(server));
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                out, server, SupportComposeService.sources(server), "test-host", "neoforge", "none", true, 15));
        assertTrue(Files.isRegularFile(result.zipPath()));
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            ZipEntry entry = zip.getEntry("manifest.json");
            assertNotNull(entry);
            return JsonParser.parseString(new String(zip.getInputStream(entry).readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void degradedUsesMemory() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(
                null, SqliteStartException.Reason.LIBRARY_BAD, "forced for the test", false, null, null);
        open();
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, WatchtowerStorage.health().orElseThrow().cause());

        WatchtowerStorage.handle(server).ops().save(save -> save.document().addProperty("running_mods", "x"));
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));

        assertEquals("memory", SupportComposeService.sources(server).recordsSource());
        assertEquals("memory", composeManifest().get("records_source").getAsString());
    }

    @Test
    void sqliteWithNoFilesComposes() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();
        assertNotNull(WatchtowerStorage.engine());
        WatchtowerStorage.handle(server).ops().save(save -> save.document().addProperty("running_mods", "x"));
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));
        assertFalse(Files.exists(WatchtowerFiles.performanceRollups(server)));

        SupportSources sources = SupportComposeService.sources(server);
        assertEquals("database", sources.recordsSource());
        assertTrue(sources.hasData());
        assertEquals("database", composeManifest().get("records_source").getAsString());
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));
    }

    @Test
    void jsonServerReadsFiles() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();
        assertEquals("files", SupportComposeService.sources(server).recordsSource());
    }

    @Test
    void rollupsWithNoOpsDocumentStillComposes() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();
        dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator acc =
                new dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator();
        acc.addSample(20.0, 18.0, 4, 2.0, 6.0, 30.0, 19.5);
        com.google.gson.JsonObject row = acc.finalizeRow(java.time.Instant.now().getEpochSecond() / 60 * 60);
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.performanceRollups(server), new com.google.gson.Gson().toJson(
                dev.mcstatus.watchtower.core.live.PerformanceRollupWriter.document(14, java.util.List.of(row))),
                StandardCharsets.UTF_8);
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));

        assertTrue(SupportComposeService.sources(server).hasData());
        assertEquals("files", composeManifest().get("records_source").getAsString());
    }

    /** R51 T5c (D30): the pack's records source follows the handle's engine kind, not the static storage flags. */
    @Test
    void theRecordsSourceFollowsTheHandleKind() {
        dev.mcstatus.watchtower.core.storage.StorageHandle handle =
                dev.mcstatus.watchtower.core.storage.StorageHandles.of(server);
        try {
            assertEquals("files", SupportComposeService.sources(server).recordsSource());
            handle.engine(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.SQLITE);
            assertEquals("database", SupportComposeService.sources(server).recordsSource());
            handle.engine(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.MEMORY);
            assertEquals("memory", SupportComposeService.sources(server).recordsSource());
        } finally {
            handle.close();
        }
    }

    @org.junit.jupiter.api.Test
    void unknownPanelRaisesNothing() {
        var unknown = dev.mcstatus.watchtower.core.report.engine.ReportConfig.builder()
                .panelRunning(false).panelRunningUnknown(true).build();
        org.junit.jupiter.api.Assertions.assertNull(SupportComposeService.panelRunningFor(unknown));
    }
}
