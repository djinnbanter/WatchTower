package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Decision of 14 Dec 2026: no saved choice means SQLite on a new install and JSON where old records sit. */
class StorageEngineDefaultTest {

    @Test
    void freshFolderGetsSqlite(@TempDir Path server) {
        assertFalse(StorageEngineKind.jsonRecordsExist(server));
        assertEquals(StorageEngineKind.SQLITE, StorageEngineKind.forServer(null, server));
        assertEquals(StorageEngineKind.SQLITE, StorageEngineKind.forServer("  ", server));
    }

    @Test
    void oldJsonRecordsKeepJson(@TempDir Path server) throws Exception {
        Files.createDirectories(server.resolve("watchtower"));
        Files.writeString(server.resolve("watchtower/ops-cache.json"), "{}");
        assertTrue(StorageEngineKind.jsonRecordsExist(server));
        assertEquals(StorageEngineKind.JSON, StorageEngineKind.forServer("", server));
    }

    @Test
    void aDatabaseFileMeansSqliteEvenWithJsonLeftBeside(@TempDir Path server) throws Exception {
        Files.createDirectories(server.resolve("watchtower"));
        Files.writeString(server.resolve("watchtower/ops-cache.json"), "{}");
        Files.write(server.resolve("watchtower/watchtower.db"), new byte[] {1});
        assertEquals(StorageEngineKind.SQLITE, StorageEngineKind.forServer(null, server));
    }

    @Test
    void aSavedChoiceIsRespected(@TempDir Path server) throws Exception {
        Files.createDirectories(server.resolve("watchtower"));
        Files.writeString(server.resolve("watchtower/ops-cache.json"), "{}");
        assertEquals(StorageEngineKind.SQLITE, StorageEngineKind.forServer("sqlite", server));
        assertEquals(StorageEngineKind.JSON, StorageEngineKind.forServer("json", server));
        Files.delete(server.resolve("watchtower/ops-cache.json"));
        assertEquals(StorageEngineKind.JSON, StorageEngineKind.forServer("json", server));
    }
}
