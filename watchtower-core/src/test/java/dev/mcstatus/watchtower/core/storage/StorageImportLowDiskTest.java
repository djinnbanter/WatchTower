package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageImportLowDiskTest {

    @Test
    void tooLittleFreeSpaceFailsBeforeAnyDatabaseFile(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        long total = StorageSources.totalBytes(server);
        assertTrue(total > 0);
        StorageMoveException e = assertThrows(StorageMoveException.class,
                () -> StorageImport.checkDisk(server, total * 2 - 1));
        assertTrue(e.getMessage().startsWith("The disk is too full to copy the records. WatchTower needs "),
                e.getMessage());
        assertTrue(e.getMessage().contains(" MB free and has "), e.getMessage());
        assertTrue(e.getMessage().endsWith(" MB."), e.getMessage());
        assertDoesNotThrow(() -> StorageImport.checkDisk(server, total * 2));
        assertFalse(Files.exists(server.resolve("watchtower/watchtower.db")));
    }
}
