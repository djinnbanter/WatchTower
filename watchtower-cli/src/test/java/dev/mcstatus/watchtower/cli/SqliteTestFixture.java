package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteIncidentDao;
import dev.mcstatus.watchtower.core.storage.SqliteMigrations;
import dev.mcstatus.watchtower.core.storage.SqliteOpsDao;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.Statement;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Test helpers that make a real SQLite server: the driver, a fake mod jar and a version 2 database. */
final class SqliteTestFixture {

    private static byte[] driverBytes;
    private static String driverSha;

    private SqliteTestFixture() {
    }

    /**
     * The driver loads once per JVM and its class loader keeps the unpacked jar open, so the first load
     * goes to a folder that is not a test temp dir. Later loads in the tests hit the cache.
     */
    static synchronized void warmDriver() throws Exception {
        if (driverBytes != null) {
            return;
        }
        Path jar = Path.of(org.sqlite.JDBC.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        byte[] bytes = Files.readAllBytes(jar);
        String sha = sha256(bytes);
        SqliteDriverLoader.load(nativeDir(), source(bytes, sha));
        driverBytes = bytes;
        driverSha = sha;
    }

    static Path nativeDir() {
        return Path.of("build", "sqlite-test-native").toAbsolutePath();
    }

    static SqliteDriverLoader.ResourceSource source(byte[] bin, String sha) {
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(bin);
            }
            if (SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(("version=3.46.1.3\nsha256=" + sha + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return null;
        };
    }

    static String sha256(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    static String sha256(Path file) throws Exception {
        return sha256(Files.readAllBytes(file));
    }

    static void fakeModJar(Path dir, boolean withDriver) throws Exception {
        warmDriver();
        try (OutputStream out = Files.newOutputStream(dir.resolve("watchtower-mod.jar"));
             ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("META-INF/other.txt"));
            zip.write("x".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (withDriver) {
                zip.putNextEntry(new ZipEntry(SqliteDriverLoader.BIN_RESOURCE));
                zip.write(driverBytes);
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry(SqliteDriverLoader.PROPERTIES_RESOURCE));
                zip.write(("version=3.46.1.3\nsha256=" + driverSha + "\n").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    static Driver driver() throws Exception {
        warmDriver();
        return SqliteDriverLoader.load(nativeDir(), source(driverBytes, driverSha));
    }

    static JsonObject opsDoc() {
        JsonObject o = new JsonObject();
        o.addProperty("marker", "from-the-database");
        JsonObject summary = new JsonObject();
        summary.addProperty("grade", "B");
        o.add("summary", summary);
        return o;
    }

    /** A version 2 database in WAL mode with one ops document. The connection is returned open. */
    static Connection buildDb(Path dbFile) throws Exception {
        Connection c = driver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), new Properties());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
        }
        SqliteSchema.createVersion1(c);
        SqliteMigrations.upgrade(c, 1, SqliteMigrations.STEPS);
        SqliteOpsDao.writeDocument(c, opsDoc(), "2026-10-25T10:00:00Z");
        return c;
    }

    /** Same, plus one incident row. */
    static Connection buildDbWithIncident(Path dbFile, String incidentId) throws Exception {
        Connection c = buildDb(dbFile);
        JsonObject incident = new JsonObject();
        incident.addProperty("id", incidentId);
        incident.addProperty("source", "auto");
        incident.addProperty("narrative", "from-the-database-incident");
        SqliteIncidentDao.save(c, incidentId, incident, incident.toString(), 1_700_000_000_000L, 0);
        return c;
    }

    /** A database an older WatchTower left: version 1 (five tables) or version 2 (ten tables). Connection returned open. */
    static Connection buildOlderDb(Path dbFile, int version) throws Exception {
        Connection c = driver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), new Properties());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
        }
        SqliteSchema.createVersion1(c);
        if (version >= 2) {
            SqliteMigrations.upgrade(c, 1, SqliteMigrations.STEPS.subList(0, 1));
        }
        SqliteOpsDao.writeDocument(c, opsDoc(), "2026-10-25T10:00:00Z");
        return c;
    }
}
