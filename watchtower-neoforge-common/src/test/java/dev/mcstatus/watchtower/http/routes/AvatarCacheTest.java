package dev.mcstatus.watchtower.http.routes;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R52 T2c: the picture cache keeps to its count and size limits and drops the oldest first. */
class AvatarCacheTest {

    @TempDir
    Path dir;

    private static String id(int n) {
        return String.format("%032x", n);
    }

    private long files() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".img")).count();
        }
    }

    private long bytes() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            long total = 0;
            for (Path p : (Iterable<Path>) s.filter(p -> p.getFileName().toString().endsWith(".img"))::iterator) {
                total += Files.size(p);
            }
            return total;
        }
    }

    private void age(int n, long secondsAgo) throws IOException {
        Files.setLastModifiedTime(dir.resolve(id(n) + ".img"),
                FileTime.fromMillis(System.currentTimeMillis() - secondsAgo * 1000));
    }

    @Test
    void countCapDropsTheOldestFirst() throws Exception {
        AvatarCache cache = new AvatarCache(dir);
        byte[] small = {1, 2, 3};
        for (int i = 0; i < AvatarCache.MAX_FILES; i++) {
            cache.put(id(i), small);
            age(i, 10_000 - i);
        }
        assertEquals(AvatarCache.MAX_FILES, files());
        cache.put(id(9999), small);
        assertEquals(AvatarCache.MAX_FILES, files());
        assertFalse(Files.exists(dir.resolve(id(0) + ".img")), "the oldest picture is the one removed");
        assertTrue(Files.exists(dir.resolve(id(1) + ".img")));
        assertTrue(Files.exists(dir.resolve(id(9999) + ".img")));
    }

    @Test
    void bytesCapDropsTheOldestFirst() throws Exception {
        AvatarCache cache = new AvatarCache(dir);
        byte[] big = new byte[(int) (AvatarCache.MAX_BYTES / 4) + 1];
        for (int i = 0; i < 4; i++) {
            cache.put(id(i), big);
            age(i, 10_000 - i);
        }
        assertTrue(bytes() <= AvatarCache.MAX_BYTES, "total " + bytes());
        assertFalse(Files.exists(dir.resolve(id(0) + ".img")), "the oldest picture went first");
        assertTrue(Files.exists(dir.resolve(id(3) + ".img")), "the newest stays");
    }
}
