package dev.mcstatus.watchtower;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The SQLite driver jar is about 13 MB. A handle keeps the resource source its open was given (for the availability
 * probe), so every test world that read its own copy pinned 13 MB until the run ended. All tests share one copy.
 */
final class SqliteJarBytes {

    private static byte[] bytes;

    private SqliteJarBytes() {
    }

    static synchronized byte[] get() throws IOException {
        if (bytes == null) {
            bytes = Files.readAllBytes(Path.of(System.getProperty("watchtower.test.sqliteDriverJar")));
        }
        return bytes;
    }
}
