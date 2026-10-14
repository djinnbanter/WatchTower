package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteNativeDirTest {

    private String savedTmpdir;

    @BeforeEach
    void save() {
        savedTmpdir = System.getProperty("org.sqlite.tmpdir");
    }

    @AfterEach
    void restore() {
        if (savedTmpdir == null) {
            System.clearProperty("org.sqlite.tmpdir");
        } else {
            System.setProperty("org.sqlite.tmpdir", savedTmpdir);
        }
    }

    private static void touch(Path p) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, "fake");
    }

    @Test
    void removesStaleNativesAndOldDriverJarsOnly(@TempDir Path root) throws IOException {
        Path dir = root.resolve(".native");
        String[] stale = {
                "sqlite-3.46.1.3-aaaa-sqlitejdbc.dll", "sqlite-3.46.1.3-aaaa-sqlitejdbc.dll.lck",
                "sqlite-3.46.1.3-bbbb-libsqlitejdbc.so", "sqlite-3.46.1.3-bbbb-libsqlitejdbc.so.lck",
                "sqlite-3.46.1.3-cccc-libsqlitejdbc.dylib", "sqlite-3.46.1.3-cccc-libsqlitejdbc.dylib.lck",
                "sqlite-3.46.1.3-dddd-libsqlitejdbc.jnilib", "sqlite-3.46.1.3-dddd-libsqlitejdbc.jnilib.lck"
        };
        for (String n : stale) {
            touch(dir.resolve(n));
        }
        touch(dir.resolve("notes.txt"));
        touch(dir.resolve("lib").resolve("other.txt"));
        touch(dir.resolve("lib").resolve("sqlite-jdbc-aaaaaaaaaaaa.jar"));
        touch(dir.resolve("lib").resolve("sqlite-jdbc-bbbbbbbbbbbb.jar"));

        SqliteNativeDir.prepare(dir, "sqlite-jdbc-bbbbbbbbbbbb.jar");

        for (String n : stale) {
            assertFalse(Files.exists(dir.resolve(n)), n);
        }
        assertTrue(Files.exists(dir.resolve("notes.txt")));
        assertTrue(Files.exists(dir.resolve("lib").resolve("other.txt")));
        assertFalse(Files.exists(dir.resolve("lib").resolve("sqlite-jdbc-aaaaaaaaaaaa.jar")));
        assertTrue(Files.exists(dir.resolve("lib").resolve("sqlite-jdbc-bbbbbbbbbbbb.jar")));
        assertEquals(dir.toString(), System.getProperty("org.sqlite.tmpdir"));
    }

    @Test
    void tmpdirIsAbsoluteForARelativeInput(@TempDir Path root) {
        Path relative = Path.of("build", "tmp", "relative-native-dir-test");
        try {
            SqliteNativeDir.prepare(relative, "sqlite-jdbc-x.jar");
            String value = System.getProperty("org.sqlite.tmpdir");
            assertTrue(Path.of(value).isAbsolute(), value);
            assertEquals(relative.toAbsolutePath().toString(), value);
        } finally {
            try {
                Files.deleteIfExists(relative.resolve("lib"));
                Files.deleteIfExists(relative);
            } catch (IOException ignored) {
                // scratch folder under build/
            }
        }
    }

    @Test
    void createsFoldersWhenMissing(@TempDir Path root) {
        Path dir = root.resolve("fresh").resolve(".native");
        SqliteNativeDir.prepare(dir, "sqlite-jdbc-x.jar");
        assertTrue(Files.isDirectory(dir));
        assertTrue(Files.isDirectory(dir.resolve("lib")));
    }

    @Test
    void removesLeftoverPartFilesInLibOnly(@TempDir Path root) throws IOException {
        Path dir = root.resolve(".native");
        touch(dir.resolve("lib").resolve("sqlite-jdbc-123456.part"));
        touch(dir.resolve("lib").resolve("other.part"));
        touch(dir.resolve("sqlite-jdbc-top.part"));
        SqliteNativeDir.prepare(dir, "sqlite-jdbc-x.jar");
        assertFalse(Files.exists(dir.resolve("lib").resolve("sqlite-jdbc-123456.part")));
        assertTrue(Files.exists(dir.resolve("lib").resolve("other.part")));
        assertTrue(Files.exists(dir.resolve("sqlite-jdbc-top.part")));
    }
}
