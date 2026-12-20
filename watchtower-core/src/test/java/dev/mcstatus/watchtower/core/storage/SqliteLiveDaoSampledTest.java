package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.storage.SqliteLiveDao.LivePointRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A chart read returns about the chart size however many rows are stored, and never invents points. */
class SqliteLiveDaoSampledTest {

    @TempDir
    Path dir;

    private Connection open() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("sampled.db"));
        SqliteSchema.createVersion1(c);
        return c;
    }

    private static void fill(Connection c, int series, long base, int count, int step) throws Exception {
        List<LivePointRow> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(new LivePointRow(base + (long) i * step, i));
        }
        // One transaction: autocommit syncs the file on every row.
        c.setAutoCommit(false);
        SqliteLiveDao.insertPoints(c, series, rows, 0, rows.size());
        c.commit();
        c.setAutoCommit(true);
    }

    @Test
    void rangeWithinTargetComesBackWhole() throws Exception {
        try (Connection c = open()) {
            fill(c, 1, 1_000, 50, 1);
            List<LivePointRow> out = SqliteLiveDao.sampled(c, 1, 1_000, 1_049, 50);
            assertEquals(SqliteLiveDao.points(c, 1, 1_000, 1_049), out);
        }
    }

    @Test
    void largeRangeIsThinnedKeepsFirstAndLastAndOnlyStoredRows() throws Exception {
        try (Connection c = open()) {
            fill(c, 1, 1_000, 100_000, 1);
            fill(c, 2, 1_000, 10, 1);
            long to = 1_000 + 99_999;
            List<LivePointRow> out = SqliteLiveDao.sampled(c, 1, 1_000, to, 200);

            assertTrue(out.size() <= 201, "size " + out.size());
            assertTrue(out.size() >= 190, "size " + out.size());
            assertEquals(1_000, out.get(0).epochSec());
            assertEquals(to, out.get(out.size() - 1).epochSec());
            Set<Long> seen = new HashSet<>();
            long prev = -1;
            for (LivePointRow r : out) {
                assertTrue(r.epochSec() > prev, "ascending");
                prev = r.epochSec();
                assertTrue(seen.add(r.epochSec()));
                assertEquals(r.epochSec() - 1_000, r.value(), "value belongs to its own row");
            }
        }
    }

    @Test
    void gapsInTheRangeDoNotProduceEmptyOrDuplicatePoints() throws Exception {
        try (Connection c = open()) {
            fill(c, 1, 1_000, 500, 1);
            fill(c, 1, 50_000, 500, 1);
            List<LivePointRow> out = SqliteLiveDao.sampled(c, 1, 1_000, 50_499, 100);
            Set<Long> seen = new HashSet<>();
            for (LivePointRow r : out) {
                assertTrue(seen.add(r.epochSec()));
            }
            assertEquals(1_000, out.get(0).epochSec());
            assertEquals(50_499, out.get(out.size() - 1).epochSec());
        }
    }

    @Test
    void aTargetBelowOneIsRefusedNotADivideByZero() throws Exception {
        try (Connection c = open()) {
            fill(c, 1, 1_000, 10, 1);
            assertThrows(IllegalArgumentException.class, () -> SqliteLiveDao.sampled(c, 1, 1_000, 1_009, 0));
        }
    }
}
