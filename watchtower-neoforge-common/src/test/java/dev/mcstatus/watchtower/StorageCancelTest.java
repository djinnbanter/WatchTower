package dev.mcstatus.watchtower;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class StorageCancelTest {

    @TempDir
    Path server;

    private StorageRoutesKit kit;

    @BeforeEach
    void setUp() throws Exception {
        kit = new StorageRoutesKit(server);
    }

    @AfterEach
    void tearDown() {
        kit.close();
        ImportBootKit.reset(server);
        LiveMetricsService.runningRawHours = 24;
    }

    private void open(String conf) throws Exception {
        ImportBootKit.conf(server, conf);
        ImportBootKit.writeJsonRecords(server);
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    @Test
    void cancelPendingImportRestoresJsonEngine() throws Exception {
        open("STORAGE_ENGINE=json\n");
        assertEquals(200, kit.post("/api/storage/engine", "{\"engine\":\"sqlite\"}").code());

        StorageRoutesKit.Reply reply = kit.post("/api/storage/cancel", "{}");

        assertEquals(200, reply.code());
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertFalse("pending".equals(ImportBootKit.readConf(server).get("STORAGE_IMPORT")));
        assertNull(reply.body().get("pending"));
        assertEquals("storage_cancel", kit.storageRows().get(kit.storageRows().size() - 1).event());
        assertEquals("Cancelled the pending storage switch.",
                kit.storageRows().get(kit.storageRows().size() - 1).detail());
    }

    @Test
    void cancelPendingExportClearsExportKeyAndRestoresSqliteEngine() throws Exception {
        open("STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        assertEquals(200, kit.post("/api/storage/engine", "{\"engine\":\"json\"}").code());

        StorageRoutesKit.Reply reply = kit.post("/api/storage/cancel", "{}");

        assertEquals(200, reply.code());
        assertEquals("sqlite", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertFalse("pending".equals(ImportBootKit.readConf(server).get("STORAGE_EXPORT")));
        assertNull(reply.body().get("pending"));
    }

    @Test
    void cancelWithNothingPendingIsRefused() throws Exception {
        open("STORAGE_ENGINE=json\n");
        String before = Files.readString(WatchtowerPaths.confPath(server));

        StorageRoutesKit.Reply reply = kit.post("/api/storage/cancel", "{}");

        assertEquals(409, reply.code());
        assertEquals("There is no switch waiting to cancel.", reply.body().get("error").getAsString());
        assertEquals(before, Files.readString(WatchtowerPaths.confPath(server)));
        assertEquals(0, kit.storageRows().size());
        assertNull(reply.body().get("pending"));
    }

    private static void assertTrue(boolean value) {
        org.junit.jupiter.api.Assertions.assertTrue(value);
    }
}
