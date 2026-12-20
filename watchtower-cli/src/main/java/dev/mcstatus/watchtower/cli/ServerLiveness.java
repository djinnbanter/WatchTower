package dev.mcstatus.watchtower.cli;

import java.io.IOException;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Properties;

/**
 * Finds out whether a server is running by testing the world's {@code session.lock}, which Minecraft holds
 * while the world is open. The probe never creates or writes the file. It holds a lock only between the
 * {@code tryLock} call and the {@code release} call, because on Windows a lock is mandatory and would block a
 * server that starts at that moment.
 */
final class ServerLiveness {

    private static final String DEFAULT_LEVEL_NAME = "world";
    private static final String LOCK_FILE = "session.lock";

    enum Liveness {
        /** Another process holds the world lock. */
        RUNNING("true"),
        /** The lock was free. */
        STOPPED("false"),
        /** No world or lock file, or the probe failed: WatchTower cannot tell. */
        UNKNOWN("unknown");

        private final String javaRunning;

        Liveness(String javaRunning) {
            this.javaRunning = javaRunning;
        }

        /** The value for the {@code JAVA_RUNNING} config key: {@code "true"}, {@code "false"} or {@code "unknown"}. */
        String javaRunningValue() {
            return javaRunning;
        }
    }

    private ServerLiveness() {
    }

    static Liveness probe(Path serverDir) {
        try {
            Path lockFile = serverDir.resolve(levelName(serverDir)).resolve(LOCK_FILE);
            if (!Files.isRegularFile(lockFile)) {
                return Liveness.UNKNOWN;
            }
            // A shared lock needs the file open for reading; the write flag keeps Windows and Linux happy.
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                FileLock lock;
                try {
                    lock = channel.tryLock(0, Long.MAX_VALUE, true);
                } catch (OverlappingFileLockException sameJvm) {
                    return Liveness.RUNNING;
                }
                if (lock == null) {
                    return Liveness.RUNNING;
                }
                try {
                    return Liveness.STOPPED;
                } finally {
                    lock.release();
                }
            }
        } catch (IOException | RuntimeException e) {
            return Liveness.UNKNOWN;
        }
    }

    /** {@code level-name} from {@code server.properties}, or {@code world} when absent or blank. */
    private static String levelName(Path serverDir) throws IOException {
        Path properties = serverDir.resolve("server.properties");
        if (!Files.isRegularFile(properties)) {
            return DEFAULT_LEVEL_NAME;
        }
        Properties loaded = new Properties();
        try (Reader reader = Files.newBufferedReader(properties, StandardCharsets.UTF_8)) {
            loaded.load(reader);
        }
        String name = loaded.getProperty("level-name");
        return name == null || name.isBlank() ? DEFAULT_LEVEL_NAME : name.strip();
    }
}
