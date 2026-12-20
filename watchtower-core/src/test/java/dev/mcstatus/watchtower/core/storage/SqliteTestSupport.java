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

    /**
     * The folder the driver unpacks into. When the core tests run in several forks (-PcoreTestForks=N), each fork gets
     * its own folder: SqliteNativeDir.prepare deletes half-written and old library files, which would break a fork
     * that shares the folder. There are at most N folders ({@code -w0} to {@code -w<N-1>}), so runs do not pile up new
     * ones: a fork starts at its Gradle worker id modulo N and takes the first slot no other fork holds, holding it
     * with a file lock until the JVM exits. Without a worker id or with one fork the folder is the one Gradle passed.
     */
    public static synchronized Path nativeDir() {
        Path base = Path.of(System.getProperty("watchtower.test.nativeDir")).toAbsolutePath().normalize();
        String worker = System.getProperty("org.gradle.test.worker");
        int forks = Integer.getInteger("watchtower.test.forks", 1);
        if (worker == null || worker.isBlank() || forks <= 1) {
            return base;
        }
        if (claimedDir == null) {
            claimedDir = claimSlot(base, worker.trim(), forks);
        }
        return claimedDir;
    }

    private static Path claimedDir;
    @SuppressWarnings("unused") // held open so the slot stays this fork's until the JVM exits
    private static java.nio.channels.FileLock slotLock;

    private static Path claimSlot(Path base, String worker, int forks) {
        long id;
        try {
            id = Long.parseLong(worker);
        } catch (NumberFormatException e) {
            id = worker.hashCode() & 0x7fffffffL;
        }
        int start = (int) (id % forks);
        try {
            Files.createDirectories(base.getParent());
            for (int i = 0; i < forks; i++) {
                int slot = (start + i) % forks;
                Path lockFile = base.resolveSibling(base.getFileName() + "-w" + slot + ".lock");
                java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockFile,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
                java.nio.channels.FileLock lock = channel.tryLock();
                if (lock != null) {
                    slotLock = lock;
                    return base.resolveSibling(base.getFileName() + "-w" + slot);
                }
                channel.close();
            }
        } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
            // fall through to the worker's own slot
        }
        return base.resolveSibling(base.getFileName() + "-w" + start);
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
