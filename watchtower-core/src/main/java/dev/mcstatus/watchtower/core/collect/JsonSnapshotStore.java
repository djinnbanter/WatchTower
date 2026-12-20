package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Persists snapshot and platform stamps as UTF-8 files under a Watchtower directory. */
public final class JsonSnapshotStore implements SnapshotStore {

    private final Path watchtowerDir;

    public JsonSnapshotStore(Path watchtowerDir) {
        this.watchtowerDir = Objects.requireNonNull(watchtowerDir, "watchtowerDir");
    }

    @Override
    public void write(String name, String text) throws IOException {
        Path path = pathFor(name);
        Files.createDirectories(path.getParent());
        synchronized (WatchtowerPathLocks.lockFor(path)) {
            // Rebuildable: the next scan writes it again, so no fsync (D-62).
            SafeFiles.writeString(path, text, Durability.NO_SYNC);
        }
    }

    @Override
    public String read(String name) throws IOException {
        Path path = pathFor(name);
        if (!Files.isRegularFile(path)) {
            return null;
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Override
    public long savedAtMs(String name) throws IOException {
        Path path = pathFor(name);
        if (!Files.isRegularFile(path)) {
            return -1L;
        }
        return Files.getLastModifiedTime(path).toMillis();
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }

    private Path pathFor(String name) {
        if ("snapshot".equals(name)) {
            return watchtowerDir.resolve(WatchtowerFiles.SNAPSHOT_FILENAME);
        }
        if ("platform".equals(name)) {
            return watchtowerDir.resolve(WatchtowerFiles.PLATFORM_FILENAME);
        }
        throw new IllegalArgumentException("unknown snapshot name: " + name);
    }
}
