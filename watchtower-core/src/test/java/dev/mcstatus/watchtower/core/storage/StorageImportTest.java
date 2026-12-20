package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageImportTest {

    private StorageImport.Result run(Connection c, Path server) throws Exception {
        return StorageImport.run(c, server, Instant.now(), s -> {
        });
    }

    @Test
    void allEightSourcesMatchCountsAndEnds(@TempDir Path server) throws Exception {
        JsonSourcesFixture.Expected expected = JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Result r = run(c, server);
            for (Source s : Source.values()) {
                StorageImport.Totals db = StorageImport.dbTotals(c, s);
                StorageImport.Totals json = StorageImport.jsonTotals(server, s);
                assertEquals(json, db, s.name());
                assertEquals(r.totals().get(s), db, s.name());
                if (expected.counts().containsKey(s)) {
                    assertEquals(expected.counts().get(s), db.count(), s.name() + " count");
                }
                if (expected.first().containsKey(s)) {
                    assertEquals(expected.first().get(s), db.first(), s.name() + " first");
                    assertEquals(expected.last().get(s), db.last(), s.name() + " last");
                }
            }
            assertTrue(r.skipped().isEmpty());
        }
    }

    @Test
    void opsAndStateDocumentsReadBackEqual(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            run(c, server);
            var ops = SqliteOpsDao.load(c);
            var state = SqliteStateDao.load(c);
            assertTrue(ops.document().has("issues_live"));
            assertEquals(4, ops.document().getAsJsonArray("issues_live").size());
            assertEquals(7, ops.document().get("ops_cache_seq").getAsInt());
            assertEquals(6, state.document().size());
            assertEquals(7, state.document().get("ops_cache_seq").getAsInt());
        }
    }

    @Test
    void staleTailPointIsNotImported(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            run(c, server);
            assertEquals(120, JsonSourcesFixture.count(c, "select count(*) from live_points where series="
                    + dev.mcstatus.watchtower.core.live.LiveSeriesCodes.code("mspt")));
        }
    }

    @Test
    void duplicateRollupMinutesCollapse(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            run(c, server);
            assertEquals(60, JsonSourcesFixture.count(c, "select count(*) from rollups"));
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("select tps_avg from rollups order by minute_epoch limit 1 offset 9")) {
                assertTrue(rs.next());
                assertEquals(Double.parseDouble(JsonSourcesFixture.DUPLICATE_MINUTE_TPS), rs.getDouble(1), 1e-9);
            }
        }
    }

    @Test
    void auditOverCapKeepsNewest(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Path file = server.resolve("watchtower/audit-log.jsonl");
        StringBuilder sb = new StringBuilder();
        Instant now = Instant.now();
        for (int i = 0; i < 2100; i++) {
            sb.append("{\"at\":\"").append(now.minusSeconds(2100 - i)).append("\",\"event\":\"login\",\"actor\":\"a\",")
                    .append("\"result\":\"ok\"}\n");
        }
        Files.writeString(file, sb.toString());
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Result r = run(c, server);
            assertEquals(2000, r.totals().get(Source.AUDIT).count());
            assertEquals(2000, StorageImport.dbTotals(c, Source.AUDIT).count());
            assertEquals(StorageImport.jsonTotals(server, Source.AUDIT), StorageImport.dbTotals(c, Source.AUDIT));
        }
    }

    @Test
    void brokenSourceIsSkippedRecordedAndLeftInPlace(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        JsonSourcesFixture.writeBroken(server, Source.INCIDENTS);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Result r = run(c, server);
            assertEquals(1, r.skipped().size());
            assertEquals("incidents/2026-09-30-a1b2.json", r.skipped().get(0).file());
            assertEquals(3, StorageImport.dbTotals(c, Source.INCIDENTS).count());
            assertTrue(Files.exists(server.resolve("watchtower/incidents/2026-09-30-a1b2.json")));
            String marks = SqliteLiveDao.getMeta(c, StorageImport.META_SKIPPED);
            assertTrue(marks.contains("2026-09-30-a1b2"));
        }
    }

    @Test
    void twoWindowsOfOneKeyImportAsTwoRows(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Path file = server.resolve("watchtower")
                .resolve(dev.mcstatus.watchtower.core.WatchtowerFiles.OPS_CACHE_FILENAME);
        com.google.gson.JsonObject ops = com.google.gson.JsonParser.parseString(Files.readString(file))
                .getAsJsonObject();
        com.google.gson.JsonArray rows = com.google.gson.JsonParser.parseString(
                "[{\"id\":\"DISK_HIGH\",\"key\":\"DISK_HIGH\",\"severity\":\"warning\",\"status\":\"open\","
                + "\"window\":\"live\",\"clear_passes\":1},"
                + "{\"id\":\"DISK_HIGH\",\"key\":\"DISK_HIGH\",\"severity\":\"warning\",\"status\":\"resolved\","
                + "\"window\":\"report\",\"resolved_reason\":\"superseded\",\"superseded_by\":\"LOG_STALE\"}]")
                .getAsJsonArray();
        ops.add("issues_live", rows);
        Files.writeString(file, ops.toString());
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            run(c, server);
            assertEquals(rows, SqliteOpsDao.load(c).document().getAsJsonArray("issues_live"));
        }
    }

    @Test
    void marksAreWritten(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            run(c, server);
            assertTrue(SqliteLiveDao.getMeta(c, StorageImport.META_STARTED) != null);
            assertTrue(SqliteLiveDao.getMeta(c, StorageImport.META_DONE) != null);
            assertEquals("[]", SqliteLiveDao.getMeta(c, StorageImport.META_SKIPPED));
        }
    }

    @Test
    void missingSourceImportsAsEmpty(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        Files.delete(server.resolve("watchtower/audit-log.jsonl"));
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Result r = run(c, server);
            assertEquals(0, r.totals().get(Source.AUDIT).count());
            assertNull(r.totals().get(Source.AUDIT).first());
            assertTrue(r.skipped().isEmpty());
        }
    }

    @Test
    void rollupRowWithoutFlagColumnsImportsAsFalse(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        // Rows written by older versions have no world_save_pulse or low_tps_flag.
        Files.writeString(server.resolve("watchtower/performance-rollups.json"),
                "{\"schema\":1,\"rows\":[{\"ts\":\"2026-10-24T09:00:00Z\",\"tps_avg\":19.5}]}");
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Result r = run(c, server);
            assertTrue(r.skipped().isEmpty());
            assertEquals(1, StorageImport.dbTotals(c, Source.ROLLUPS).count());
            assertEquals(0, JsonSourcesFixture.count(c,
                    "select world_save_pulse + low_tps_flag from rollups"));
        }
    }
}
