package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonSnapshotStoreTest {

    private Path watchtowerDir;

    @AfterEach
    void tearDown() throws IOException {
        if (watchtowerDir != null && Files.exists(watchtowerDir)) {
            try (Stream<Path> walk = Files.walk(watchtowerDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // Best effort on Windows.
                    }
                });
            }
        }
    }

    @Test
    void bytesMatchTheString() throws IOException {
        watchtowerDir = Files.createTempDirectory("json-snapshot-store");
        JsonSnapshotStore store = new JsonSnapshotStore(watchtowerDir);
        String text = "{\"x\":1}\n";
        store.write("snapshot", text);

        Path file = watchtowerDir.resolve(WatchtowerFiles.SNAPSHOT_FILENAME);
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));

        try (Stream<Path> listed = Files.list(watchtowerDir)) {
            assertTrue(listed.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void savedAtMsDoesNotTouchTheFile() throws IOException {
        watchtowerDir = Files.createTempDirectory("json-snapshot-store-readonly");
        JsonSnapshotStore store = new JsonSnapshotStore(watchtowerDir);
        store.write("snapshot", "{\"x\":1}\n");
        Path file = watchtowerDir.resolve(WatchtowerFiles.SNAPSHOT_FILENAME);
        byte[] bytes = Files.readAllBytes(file);
        java.nio.file.attribute.FileTime mtime = Files.getLastModifiedTime(file);
        assertEquals(mtime.toMillis(), store.savedAtMs("snapshot"));
        assertEquals(-1L, store.savedAtMs("platform"));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertEquals(mtime, Files.getLastModifiedTime(file));
        try (Stream<Path> listed = Files.list(watchtowerDir)) {
            assertEquals(1L, listed.count());
        }
    }

    @Test
    void missingFileReadsNull() throws IOException {
        watchtowerDir = Files.createTempDirectory("json-snapshot-store-missing");
        JsonSnapshotStore store = new JsonSnapshotStore(watchtowerDir);
        assertNull(store.read("snapshot"));
        assertNull(store.read("platform"));
    }
}
