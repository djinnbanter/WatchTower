package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A server that already moved to the database gets its set-aside chart history back, once. */
class StorageChartBackfillTest {

    private static void setAside(Path server) throws Exception {
        Path root = server.resolve("watchtower");
        Path folder = root.resolve(".migration-backup").resolve("2026-12-14-001709");
        Files.createDirectories(folder);
        for (String name : new String[] {"live-history.json", "live-history-tail.jsonl", "performance-rollups.json"}) {
            if (Files.exists(root.resolve(name))) {
                Files.move(root.resolve(name), folder.resolve(name));
            }
        }
    }

    @Test
    void copiesOlderChartHistoryOnceAndOnlyOnce(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        setAside(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.Backfill first = StorageImport.backfillChartHistory(c, server, Instant.now());
            assertNotNull(first);
            assertTrue(first.livePoints() > 0, "chart points came back");
            assertTrue(first.rollupRows() > 0, "minute rows came back");
            long live = JsonSourcesFixture.count(c, "select count(*) from live_points");
            long rollups = JsonSourcesFixture.count(c, "select count(*) from rollups");
            assertEquals(60, rollups);
            assertNull(StorageImport.backfillChartHistory(c, server, Instant.now()), "the done mark stops a repeat");
            assertEquals(live, JsonSourcesFixture.count(c, "select count(*) from live_points"));
            assertEquals(rollups, JsonSourcesFixture.count(c, "select count(*) from rollups"));
        }
    }

    @Test
    void doesNothingWithoutASetAsideFolder(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            assertNull(StorageImport.backfillChartHistory(c, server, Instant.now()));
            assertEquals(0, JsonSourcesFixture.count(c, "select count(*) from live_points"));
        }
    }

    @Test
    void afterANormalImportItAddsNothing(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            StorageImport.run(c, server, Instant.now(), s -> {
            });
            long live = JsonSourcesFixture.count(c, "select count(*) from live_points");
            long rollups = JsonSourcesFixture.count(c, "select count(*) from rollups");
            setAside(server);
            StorageImport.Backfill back = StorageImport.backfillChartHistory(c, server, Instant.now());
            assertNotNull(back);
            assertEquals(0, back.livePoints());
            assertEquals(0, back.rollupRows());
            assertEquals(live, JsonSourcesFixture.count(c, "select count(*) from live_points"));
            assertEquals(rollups, JsonSourcesFixture.count(c, "select count(*) from rollups"));
        }
    }
}
