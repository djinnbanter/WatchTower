package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteTestDriverTest {

    @Test
    void testDriverJarAndNativeDirAreProvided() {
        String jar = System.getProperty("watchtower.test.sqliteDriverJar");
        String nativeDir = System.getProperty("watchtower.test.nativeDir");
        assertNotNull(jar, "watchtower.test.sqliteDriverJar");
        assertNotNull(nativeDir, "watchtower.test.nativeDir");
        assertFalse(jar.isBlank());
        assertFalse(nativeDir.isBlank());
        Path jarPath = Path.of(jar);
        assertTrue(Files.isRegularFile(jarPath), "driver jar exists: " + jar);
        assertTrue(jarPath.getFileName().toString().startsWith("sqlite-jdbc-"), jar);
        Path tmp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        Path nat = Path.of(nativeDir).toAbsolutePath().normalize();
        assertFalse(nat.startsWith(tmp), "native dir must not be under java.io.tmpdir: " + nat);
        // the folder the tests really use (per fork when the tests run in several forks) obeys the same rule
        Path used = SqliteTestSupport.nativeDir();
        assertFalse(used.startsWith(tmp), "native dir must not be under java.io.tmpdir: " + used);
        assertTrue(used.getFileName().toString().startsWith(nat.getFileName().toString()), "per-fork folder sits beside the base: " + used);
    }
}
