package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;
import java.util.zip.ZipFile;

/**
 * Unpacks the packed SQLite driver jar and loads it through a private class loader, so no other mod
 * can see it and nothing else sees ours. WatchTower never calls the JDBC driver registry itself.
 * The driver class may register itself when it loads, but other mods cannot reach that entry
 * because registry lookups are filtered by the caller's class loader.
 */
public final class SqliteDriverLoader {

    public static final String BIN_RESOURCE = "META-INF/watchtower-private/sqlite-jdbc.bin";
    public static final String PROPERTIES_RESOURCE = "META-INF/watchtower-private/sqlite-jdbc.properties";

    /** Where the packed bytes come from: the mod jar in production, a test double in tests. */
    public interface ResourceSource {
        /** Returns the stream, or null or throws when the resource is absent. */
        InputStream open(String resourceName) throws IOException;
    }

    private static Driver cached;

    private SqliteDriverLoader() {
    }

    public static synchronized boolean isLoaded() {
        return cached != null;
    }

    public static String libJarName(ResourceSource source) throws SqliteStartException {
        return jarName(expectedSha(source));
    }

    public static Path unpack(Path nativeDir, ResourceSource source) throws SqliteStartException {
        String sha = expectedSha(source);
        if (nativeDir == null) {
            throw new SqliteStartException(SqliteStartException.Reason.OTHER,
                    "no folder was given for the SQLite library", null);
        }
        Path lib = nativeDir.resolve(WatchtowerFiles.NATIVE_LIB_DIR);
        Path target = lib.resolve(jarName(sha));
        Path tmp = null;
        try {
            Files.createDirectories(lib);
            if (Files.isRegularFile(target) && sha.equals(sha256(target))) {
                return target;
            }
            tmp = Files.createTempFile(lib, "sqlite-jdbc-", ".part");
            InputStream in;
            try {
                in = source.open(BIN_RESOURCE);
            } catch (IOException | RuntimeException e) {
                throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_MISSING,
                        "the packed SQLite library is missing", e);
            }
            if (in == null) {
                throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_MISSING,
                        "the packed SQLite library is missing", null);
            }
            try (in) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!sha.equals(sha256(tmp))) {
                throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_BAD,
                        "the packed SQLite library does not match its checksum", null);
            }
            try (ZipFile ignored = new ZipFile(tmp.toFile())) {
                // opening is the check
            } catch (IOException e) {
                throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_BAD,
                        "the packed SQLite library is not a valid archive", e);
            }
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
            return target;
        } catch (SqliteStartException e) {
            throw e;
        } catch (Exception e) {
            throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_BAD,
                    "the SQLite library could not be unpacked", e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException | RuntimeException ignored) {
                    // a leftover .part file is harmless
                }
            }
        }
    }

    public static void probe(Driver driver) throws SqliteStartException {
        try (Connection c = driver.connect("jdbc:sqlite::memory:", new Properties());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("select sqlite_version()")) {
            if (!rs.next()) {
                throw new IllegalStateException("no version row");
            }
        } catch (Throwable t) {
            throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_BAD,
                    "the SQLite library did not start", t);
        }
    }

    public static synchronized Driver load(Path nativeDir, ResourceSource source) throws SqliteStartException {
        libJarName(source);
        if (cached != null) {
            return cached;
        }
        Path jar = unpack(nativeDir, source);
        Driver driver;
        try {
            URL url = jar.toUri().toURL();
            // never closed: the loaded jar and native library stay in use for the life of the JVM
            URLClassLoader loader = new URLClassLoader(new URL[]{url}, ClassLoader.getPlatformClassLoader());
            Class<?> type = Class.forName("org.sqlite.JDBC", true, loader);
            driver = (Driver) type.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_BAD,
                    "the SQLite library could not be loaded", t);
        }
        probe(driver);
        cached = driver;
        return driver;
    }

    private static String jarName(String sha) {
        return "sqlite-jdbc-" + sha.substring(0, 12) + ".jar";
    }

    private static String expectedSha(ResourceSource source) throws SqliteStartException {
        Properties props = new Properties();
        try (InputStream in = source.open(PROPERTIES_RESOURCE)) {
            if (in == null) {
                throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_MISSING,
                        "the packed SQLite library is missing", null);
            }
            props.load(in);
        } catch (SqliteStartException e) {
            throw e;
        } catch (Exception e) {
            throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_MISSING,
                    "the packed SQLite library details could not be read", e);
        }
        String sha = props.getProperty("sha256");
        if (sha == null || !sha.trim().matches("(?i)[0-9a-f]{64}")) {
            throw new SqliteStartException(SqliteStartException.Reason.LIBRARY_MISSING,
                    "the packed SQLite library has no valid checksum", null);
        }
        return sha.trim().toLowerCase(Locale.ROOT);
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
