package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageImportNoLossNoDoubleTest {

    @Test
    void importTotalsEqualTheFixture(@TempDir Path server) throws Exception {
        JsonSourcesFixture.Expected expected = JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.run(c, server, Instant.now(), s -> {
            });
            for (var e : expected.counts().entrySet()) {
                assertEquals(e.getValue(), StorageImport.dbTotals(c, e.getKey()).count(), e.getKey().name());
            }
            // nothing doubled: a plain row count agrees
            assertEquals(365, JsonSourcesFixture.count(c, "select count(*) from live_points"));
            assertEquals(25, JsonSourcesFixture.count(c, "select count(*) from audit_log"));
        }
    }

    @Test
    void roundTripGivesEqualJson(@TempDir Path server) throws Exception {
        JsonSourcesFixture.Expected expected = JsonSourcesFixture.write(server);
        Path wt = WatchtowerFiles.root(server);
        var opsBefore = OpsCacheReader.load(wt.resolve(WatchtowerFiles.OPS_CACHE_FILENAME));
        var stateBefore = StateFile.load(wt.resolve(WatchtowerFiles.STATE_FILENAME));
        var totalsBefore = new java.util.EnumMap<StorageSources.Source, StorageImport.Totals>(StorageSources.Source.class);
        for (var s : StorageSources.Source.values()) {
            totalsBefore.put(s, StorageImport.jsonTotals(server, s));
        }
        StorageOpenResult res = SqliteEngine.open(SqliteOpenRequest.defaults(wt, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try (SqliteEngine engine = res.engine()) {
            StorageImport.run(engine.connection(), server, Instant.now(), s -> {
            });
            StorageImport.moveToMigrationBackup(server, StorageImport.pathsToMove(server, List.of()), Instant.now());
            StorageExport.run(engine, server, Instant.now().plusSeconds(5), () -> Long.MAX_VALUE, s -> {
            });
        }
        assertEquals(opsBefore, OpsCacheReader.load(wt.resolve(WatchtowerFiles.OPS_CACHE_FILENAME)));
        assertEquals(stateBefore, StateFile.load(wt.resolve(WatchtowerFiles.STATE_FILENAME)));
        for (var s : StorageSources.Source.values()) {
            assertEquals(totalsBefore.get(s), StorageImport.jsonTotals(server, s), s.name());
            assertEquals(expected.counts().get(s) == null ? totalsBefore.get(s).count() : expected.counts().get(s),
                    StorageImport.jsonTotals(server, s).count(), s.name());
        }
        assertTrue(Files.isRegularFile(wt.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME)));
        Path tail = wt.resolve(WatchtowerFiles.LIVE_HISTORY_TAIL_FILENAME);
        assertTrue(!Files.exists(tail) || Files.size(tail) == 0, "the tail is empty");
    }
}
