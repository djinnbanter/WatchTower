package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Exclusive lock on a file so only one WatchTower process opens the database. */
public final class SqliteLockFile implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;

    private SqliteLockFile(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /** Returns the held lock, or null when another holder has it or the file cannot be opened. */
    public static SqliteLockFile tryAcquire(Path lockPath) {
        FileChannel ch = null;
        try {
            Path parent = lockPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            ch = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock l = ch.tryLock();
            if (l == null) {
                ch.close();
                return null;
            }
            return new SqliteLockFile(ch, l);
        } catch (OverlappingFileLockException | IOException e) {
            closeQuietly(ch);
            return null;
        }
    }

    /** Releases the lock and closes the channel. The file stays on disk. Never throws. */
    @Override
    public void close() {
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } catch (IOException | RuntimeException ignored) {
            // closing the channel below drops the lock anyway
        }
        closeQuietly(channel);
    }

    private static void closeQuietly(FileChannel ch) {
        if (ch == null) {
            return;
        }
        try {
            ch.close();
        } catch (IOException | RuntimeException ignored) {
            // nothing more to do
        }
    }
}
