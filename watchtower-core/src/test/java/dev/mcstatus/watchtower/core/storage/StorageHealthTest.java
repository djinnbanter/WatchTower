package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageHealthTest {

    @TempDir
    Path dir;

    @Test
    void firstEntryWins() {
        StorageHealth health = new StorageHealth();
        assertTrue(health.current().isEmpty());

        Instant first = Instant.parse("2026-10-19T14:02:11Z");
        assertTrue(health.enter(StorageHealth.Cause.STOPPED_SAVING, "writer died", first));
        assertFalse(health.enter(StorageHealth.Cause.DAMAGED, "later", first.plusSeconds(60)));

        StorageHealth.Snapshot now = health.current().orElseThrow();
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, now.cause());
        assertEquals(first, now.since());
        assertEquals("writer died", now.detail());

        StorageTestHooks.resetHealth(health);
        assertTrue(health.current().isEmpty());
    }

    @Test
    void degradedIsNeverWrittenToDisk() throws IOException {
        String userDir = System.getProperty("user.dir");
        System.setProperty("user.dir", dir.toString());
        try {
            StorageHealth health = new StorageHealth();
            health.enter(StorageHealth.Cause.DAMAGED, "bad file", Instant.now());
        } finally {
            System.setProperty("user.dir", userDir);
        }
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void stoppedExceptionIsAnIoException() {
        IOException e = new StorageStoppedException("writer died", null);
        assertEquals("storage stopped saving", e.getMessage());
    }
}
