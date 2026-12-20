package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Maintainer decision of 14 Dec 2026: new installs get SQLite; old JSON installs get json written once. */
class WatchtowerStorageDefaultEngineTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
        StorageHandles.find(server).ifPresent(StorageHandle::close);
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    @Test
    void aFreshServerWithNoKeyUsesSqlite() throws Exception {
        ImportBootKit.conf(server, "LOOKBACK_HOURS=24\n");
        open();
        assertNotNull(WatchtowerStorage.engine());
        assertEquals(StorageHandle.Engine.SQLITE, StorageHandles.find(server).orElseThrow().engine());
    }

    @Test
    void oldJsonRecordsWithNoKeyKeepJsonAndWriteTheKeyOnce() throws Exception {
        ImportBootKit.conf(server, "LOOKBACK_HOURS=24\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.opsCache(server), "{}");
        open();
        assertNull(WatchtowerStorage.engine());
        assertEquals(StorageHandle.Engine.JSON, StorageHandles.find(server).orElseThrow().engine());
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
        assertFalse(Files.exists(WatchtowerFiles.database(server)), "no database was made behind the owner's back");
    }

    @Test
    void aSavedChoiceIsRespected() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();
        assertNull(WatchtowerStorage.engine());
        assertEquals("json", ImportBootKit.readConf(server).get("STORAGE_ENGINE"));
    }
}
