package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.fs.SafeFiles;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Player head pictures kept on disk under {@code watchtower/avatars/}, one {@code <uuid>.img} per player, for
 * 24 hours. Bounded: at most {@link #MAX_FILES} files and {@link #MAX_BYTES} bytes, oldest removed first.
 * Every write goes through {@code SafeFiles}.
 */
final class AvatarCache {

    static final Duration MAX_AGE = Duration.ofHours(24);
    static final int MAX_FILES = 500;
    static final long MAX_BYTES = 32L * 1024L * 1024L;

    private final Path dir;

    AvatarCache(Path dir) {
        this.dir = dir;
    }

    private Path file(String uuid) {
        return dir.resolve(uuid + ".img");
    }

    /** The cached picture, when it is younger than 24 hours. */
    Optional<byte[]> fresh(String uuid) {
        return read(uuid, true);
    }

    /** The cached picture whatever its age, for a fetch that failed. */
    Optional<byte[]> any(String uuid) {
        return read(uuid, false);
    }

    private Optional<byte[]> read(String uuid, boolean mustBeFresh) {
        Path f = file(uuid);
        try {
            if (!Files.isRegularFile(f)) {
                return Optional.empty();
            }
            if (mustBeFresh) {
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis();
                if (age >= MAX_AGE.toMillis()) {
                    return Optional.empty();
                }
            }
            return Optional.of(Files.readAllBytes(f));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    void put(String uuid, byte[] bytes) throws IOException {
        Files.createDirectories(dir);
        SafeFiles.write(file(uuid), bytes);
        prune();
    }

    private void prune() throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.img")) {
            for (Path p : stream) {
                files.add(p);
            }
        }
        files.sort(Comparator.comparing((Path p) -> modified(p)));
        long total = 0;
        for (Path p : files) {
            total += size(p);
        }
        int index = 0;
        while (index < files.size() && (files.size() - index > MAX_FILES || total > MAX_BYTES)) {
            Path oldest = files.get(index++);
            total -= size(oldest);
            Files.deleteIfExists(oldest);
        }
    }

    private static FileTime modified(Path p) {
        try {
            return Files.getLastModifiedTime(p);
        } catch (IOException e) {
            return FileTime.fromMillis(0);
        }
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }
}
