package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.live.LiveHistoryFiles;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageStageTest {

    private static final Instant NOW = Instant.parse("2026-10-24T12:00:00Z");

    @TempDir
    Path server;

    @TempDir
    Path stagingServer;

    private Path db;

    /** Fills a database from the JSON fixture, then closes the engine so only a reader remains. */
    private void filledDatabase() throws Exception {
        JsonSourcesFixture.write(server);
        Path watchtower = WatchtowerFiles.root(server);
        StorageOpenResult res = SqliteEngine.open(SqliteOpenRequest.defaults(watchtower, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        SqliteEngine engine = res.engine();
        try {
            StorageImport.run(engine.connection(), server, NOW, s -> {
            });
        } finally {
            engine.close();
        }
        db = watchtower.resolve(WatchtowerFiles.DATABASE_FILENAME);
    }

    private Connection readOnly() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        Properties p = new Properties();
        p.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        return driver.connect("jdbc:sqlite:" + db.toAbsolutePath(), p);
    }

    private Path staging() throws Exception {
        return Files.createDirectories(WatchtowerFiles.root(stagingServer));
    }

    @Test
    void stagesEverySourceAsFiles() throws Exception {
        filledDatabase();
        Path staging = staging();
        try (Connection c = readOnly()) {
            StorageExport.stage(c, staging);
            assertTrue(Files.exists(staging.resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
            assertTrue(Files.exists(staging.resolve(WatchtowerFiles.STATE_FILENAME)));
            assertTrue(Files.exists(staging.resolve(WatchtowerFiles.SNAPSHOT_FILENAME)));
            assertTrue(Files.exists(staging.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME)));
            assertTrue(Files.exists(staging.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME)));
            try (Stream<Path> inc = Files.list(staging.resolve(WatchtowerFiles.INCIDENTS_DIR))) {
                assertTrue(inc.anyMatch(p -> p.getFileName().toString().endsWith(".json")));
            }
            try (Stream<Path> all = Files.list(staging)) {
                List<String> names = all.map(p -> p.getFileName().toString()).toList();
                assertTrue(names.stream().anyMatch(n -> n.contains("facts")), names.toString());
                assertTrue(names.stream().anyMatch(n -> n.contains("brief")), names.toString());
            }
            for (Source s : Source.values()) {
                assertEquals(StorageImport.dbTotals(c, s), StorageImport.jsonTotalsAtRoot(staging, s), s.name());
            }
        }
    }

    @Test
    void liveWindowReadsFromStagedFiles() throws Exception {
        filledDatabase();
        Path staging = staging();
        try (Connection c = readOnly()) {
            StorageExport.stage(c, staging);
            var snap = LiveHistoryFiles.readMergedSnapshot(WatchtowerFiles.liveHistory(stagingServer));
            assertFalse(snap.series().get("tps").isEmpty());
            assertEquals(StorageImport.dbTotals(c, Source.LIVE).count(),
                    snap.series().values().stream().mapToLong(List::size).sum());
        }
    }

    @Test
    void readOnlyConnectionIsNotWritten() throws Exception {
        filledDatabase();
        byte[] before = Files.readAllBytes(db);
        try (Connection c = readOnly()) {
            StorageExport.stage(c, staging());
        }
        assertArrayEquals(before, Files.readAllBytes(db));
    }
}
