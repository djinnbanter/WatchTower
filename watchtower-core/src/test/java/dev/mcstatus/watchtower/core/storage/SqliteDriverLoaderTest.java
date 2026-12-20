package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.stream.Stream;
import java.util.Properties;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteDriverLoaderTest {

    @TempDir
    Path tmp;

    private Path finalPath(SqliteDriverLoader.ResourceSource s) throws Exception {
        return tmp.resolve(WatchtowerFiles.NATIVE_LIB_DIR).resolve(SqliteDriverLoader.libJarName(s));
    }

    private void assertNoPartFiles() throws IOException {
        Path lib = tmp.resolve(WatchtowerFiles.NATIVE_LIB_DIR);
        if (!Files.isDirectory(lib)) {
            return;
        }
        try (Stream<Path> files = Files.list(lib)) {
            assertEquals(0, files.filter(f -> f.getFileName().toString().endsWith(".part")).count());
        }
    }

    private static SqliteDriverLoader.ResourceSource binThrows(Throwable t) {
        SqliteDriverLoader.ResourceSource real = SqliteTestSupport.realSource();
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                if (t instanceof IOException io) {
                    throw io;
                }
                throw (RuntimeException) t;
            }
            return real.open(name);
        };
    }

    private static SqliteDriverLoader.ResourceSource withProperties(String text) {
        byte[] bin = SqliteTestSupport.jarBytes();
        return name -> SqliteDriverLoader.BIN_RESOURCE.equals(name)
                ? new java.io.ByteArrayInputStream(bin)
                : new java.io.ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void binOpenIoExceptionIsLibraryMissing() throws Exception {
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.unpack(tmp, binThrows(new IOException("gone"))));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
        assertNoPartFiles();
    }

    @Test
    void binOpenRuntimeExceptionIsLibraryMissing() throws Exception {
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.unpack(tmp, binThrows(new IllegalStateException("boom"))));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
        assertNoPartFiles();
    }

    @Test
    void nullNativeDirIsOtherNotNpe() {
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.unpack(null, SqliteTestSupport.realSource()));
        assertEquals(SqliteStartException.Reason.OTHER, e.reason());
    }

    @Test
    void uppercaseShaStillUnpacks() throws Exception {
        String sha = SqliteTestSupport.sha256Hex(SqliteTestSupport.jarBytes()).toUpperCase();
        Path p = SqliteDriverLoader.unpack(tmp, withProperties("version=3.46.1.3\nsha256=" + sha + "\n"));
        assertArrayEquals(SqliteTestSupport.jarBytes(), Files.readAllBytes(p));
    }

    @Test
    void malformedShaIsLibraryMissing() {
        // properties that cannot be used count as unreadable: LIBRARY_MISSING
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.unpack(tmp, withProperties("version=1\nsha256=abc123\n")));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
    }

    @Test
    void libJarNameUsesFirstTwelveHexOfSha() throws Exception {
        String sha = SqliteTestSupport.sha256Hex(SqliteTestSupport.jarBytes());
        assertEquals("sqlite-jdbc-" + sha.substring(0, 12) + ".jar",
                SqliteDriverLoader.libJarName(SqliteTestSupport.realSource()));
    }

    @Test
    void libJarNameWithoutPropertiesIsLibraryMissing() {
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.libJarName(SqliteTestSupport.noPropertiesSource()));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
    }

    @Test
    void unpackWritesRightContent() throws Exception {
        Path p = SqliteDriverLoader.unpack(tmp, SqliteTestSupport.realSource());
        assertEquals(finalPath(SqliteTestSupport.realSource()), p);
        assertArrayEquals(SqliteTestSupport.jarBytes(), Files.readAllBytes(p));
    }

    @Test
    void unpackReusesExistingFileWithRightHash() throws Exception {
        Path p = SqliteDriverLoader.unpack(tmp, SqliteTestSupport.realSource());
        FileTime old = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(p, old);
        Path again = SqliteDriverLoader.unpack(tmp, SqliteTestSupport.realSource());
        assertEquals(p, again);
        assertEquals(old, Files.getLastModifiedTime(again));
    }

    @Test
    void unpackReplacesFileWithWrongContent() throws Exception {
        Path target = finalPath(SqliteTestSupport.realSource());
        Files.createDirectories(target.getParent());
        Files.writeString(target, "junk");
        Path p = SqliteDriverLoader.unpack(tmp, SqliteTestSupport.realSource());
        assertArrayEquals(SqliteTestSupport.jarBytes(), Files.readAllBytes(p));
    }

    @Test
    void unpackMissingBinIsLibraryMissing() {
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.unpack(tmp, SqliteTestSupport.noBinSource()));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
    }

    @Test
    void unpackHashMismatchIsLibraryBadAndLeavesNoFile() throws Exception {
        SqliteDriverLoader.ResourceSource s = SqliteTestSupport.wrongShaSource();
        SqliteStartException e = assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.unpack(tmp, s));
        assertEquals(SqliteStartException.Reason.LIBRARY_BAD, e.reason());
        assertFalse(Files.exists(finalPath(s)));
        assertNoPartFiles();
    }

    @Test
    void unpackNotAZipIsLibraryBadAndLeavesNoFile() throws Exception {
        SqliteDriverLoader.ResourceSource s = SqliteTestSupport.notZipSource();
        SqliteStartException e = assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.unpack(tmp, s));
        assertEquals(SqliteStartException.Reason.LIBRARY_BAD, e.reason());
        assertFalse(Files.exists(finalPath(s)));
        assertNoPartFiles();
    }

    @Test
    void sourceThatThrowsRuntimeExceptionOnlyYieldsStartException() {
        SqliteDriverLoader.ResourceSource boom = name -> {
            throw new IllegalStateException("boom");
        };
        assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.unpack(tmp, boom));
        assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.libJarName(boom));
    }

    @Test
    void sourceThatThrowsOnBinOnlyYieldsStartException() {
        SqliteDriverLoader.ResourceSource real = SqliteTestSupport.realSource();
        SqliteDriverLoader.ResourceSource boom = name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                throw new IllegalStateException("boom");
            }
            return real.open(name);
        };
        assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.unpack(tmp, boom));
    }

    @Test
    void probeWithFailingDriverIsLibraryBad() {
        Driver bad = new Driver() {
            public Connection connect(String url, Properties info) throws SQLException {
                throw new SQLException("nope");
            }

            public boolean acceptsURL(String url) {
                return true;
            }

            public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
                return new DriverPropertyInfo[0];
            }

            public int getMajorVersion() {
                return 1;
            }

            public int getMinorVersion() {
                return 0;
            }

            public boolean jdbcCompliant() {
                return false;
            }

            public Logger getParentLogger() {
                return Logger.getAnonymousLogger();
            }
        };
        SqliteStartException e = assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.probe(bad));
        assertEquals(SqliteStartException.Reason.LIBRARY_BAD, e.reason());
    }

    @Test
    void unsupportedPlatformGivesPlainLibraryBadReason() {
        // the real driver throws this Error when it has no native library for the machine
        Driver noNative = new Driver() {
            public Connection connect(String url, Properties info) {
                throw new UnsatisfiedLinkError("no native library for linux/aarch64 (musl)");
            }

            public boolean acceptsURL(String url) {
                return true;
            }

            public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
                return new DriverPropertyInfo[0];
            }

            public int getMajorVersion() {
                return 1;
            }

            public int getMinorVersion() {
                return 0;
            }

            public boolean jdbcCompliant() {
                return false;
            }

            public Logger getParentLogger() {
                return Logger.getAnonymousLogger();
            }
        };
        SqliteStartException e = assertThrows(SqliteStartException.class, () -> SqliteDriverLoader.probe(noNative));
        // LIBRARY_BAD is the reason WatchtowerStorage turns into "SQLite could not start on this system."
        // plus "WatchTower is using the JSON files." (see StorageOpenFailureDegradedTest.firstSwitchWithNoDatabaseStillFallsBackToJson)
        assertEquals(SqliteStartException.Reason.LIBRARY_BAD, e.reason());
        assertEquals("the SQLite library did not start", e.getMessage());
        assertFalse(e.getMessage().contains("UnsatisfiedLinkError"));
        assertFalse(e.getMessage().contains("aarch64"));
        assertTrue(e.getCause() instanceof UnsatisfiedLinkError);
    }

    @Test
    void loadReturnsPrivateWorkingDriverAndCachesIt() throws Exception {
        Driver d = SqliteTestSupport.loadRealDriver();
        assertNotNull(d);
        assertTrue(SqliteDriverLoader.isLoaded());
        ClassLoader own = d.getClass().getClassLoader();
        assertNotSame(getClass().getClassLoader(), own);
        assertSame(ClassLoader.getPlatformClassLoader(), own.getParent());
        try (Connection c = d.connect("jdbc:sqlite::memory:", new Properties());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("select sqlite_version()")) {
            assertTrue(rs.next());
            assertFalse(rs.getString(1).isBlank());
        }
        assertSame(d, SqliteDriverLoader.load(SqliteTestSupport.nativeDir(), SqliteTestSupport.realSource()));
        // a missing resource fails the same way even with a driver cached
        SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqliteDriverLoader.load(SqliteTestSupport.nativeDir(), SqliteTestSupport.noPropertiesSource()));
        assertEquals(SqliteStartException.Reason.LIBRARY_MISSING, e.reason());
    }
}
