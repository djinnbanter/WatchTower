package dev.mcstatus.watchtower.core.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Driver;

/** Shared helpers for tests that need the real SQLite driver or a broken copy of it. */
public final class SqliteTestSupport {

    private SqliteTestSupport() {
    }

    public static Path nativeDir() {
        return Path.of(System.getProperty("watchtower.test.nativeDir")).toAbsolutePath().normalize();
    }

    public static Path driverJar() {
        return Path.of(System.getProperty("watchtower.test.sqliteDriverJar"));
    }

    public static byte[] jarBytes() {
        try {
            return Files.readAllBytes(driverJar());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String propertiesText(String sha) {
        return "version=3.46.1.3\nsha256=" + sha + "\n";
    }

    private static SqliteDriverLoader.ResourceSource source(byte[] bin, String props) {
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return bin == null ? null : new ByteArrayInputStream(bin);
            }
            if (SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return props == null ? null : stream(props);
            }
            return null;
        };
    }

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    public static SqliteDriverLoader.ResourceSource realSource() {
        byte[] bin = jarBytes();
        return source(bin, propertiesText(sha256Hex(bin)));
    }

    public static SqliteDriverLoader.ResourceSource noBinSource() {
        return source(null, propertiesText(sha256Hex(jarBytes())));
    }

    public static SqliteDriverLoader.ResourceSource noPropertiesSource() {
        return source(jarBytes(), null);
    }

    public static SqliteDriverLoader.ResourceSource wrongShaSource() {
        byte[] bin = jarBytes();
        return source(bin, propertiesText(sha256Hex("something else".getBytes(StandardCharsets.UTF_8))));
    }

    public static SqliteDriverLoader.ResourceSource notZipSource() {
        byte[] bin = "this is not a zip file".getBytes(StandardCharsets.UTF_8);
        return source(bin, propertiesText(sha256Hex(bin)));
    }

    /** Prepares the shared native folder, then loads the real driver (cached for the JVM). */
    public static Driver loadRealDriver() throws SqliteStartException {
        SqliteDriverLoader.ResourceSource src = realSource();
        SqliteNativeDir.prepare(nativeDir(), SqliteDriverLoader.libJarName(src));
        return SqliteDriverLoader.load(nativeDir(), src);
    }

    /** Opens (creating if needed) a database file with the real driver. The caller closes it. */
    public static java.sql.Connection openFile(Path dbFile) throws Exception {
        return loadRealDriver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), new java.util.Properties());
    }
}
