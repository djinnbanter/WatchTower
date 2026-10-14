package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteLockFileTest {

    @Test
    void secondAcquireFailsUntilFirstIsClosed(@TempDir Path dir) {
        Path lock = dir.resolve("sub").resolve("watchtower.db.lock");
        SqliteLockFile first = SqliteLockFile.tryAcquire(lock);
        assertNotNull(first);
        assertNull(SqliteLockFile.tryAcquire(lock));
        first.close();
        assertTrue(Files.exists(lock), "lock file stays on disk");
        SqliteLockFile third = SqliteLockFile.tryAcquire(lock);
        assertNotNull(third);
        third.close();
        third.close(); // never throws
    }
}
