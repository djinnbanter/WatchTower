package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RollupColumnsTest {

    @TempDir
    Path dir;

    @Test
    void everyFinalizeRowKeyHasAColumn() throws Exception {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(
                20.0,
                40.0,
                3,
                4.5,
                8.0,
                50.0,
                15.0,
                55.0,
                2.0,
                60.0,
                120.0,
                4.0,
                3.0,
                900.0,
                400.0,
                20.0,
                61.5);
        JsonObject row = acc.finalizeRow(1_700_000_040L);
        Set<String> keys = new TreeSet<>(row.keySet());
        keys.remove("ts");

        assertTrue(row.has("world_save_pulse"));

        List<String> rollupColumns = SqliteSchema.rollupColumns();
        Set<String> rollupColumnSet = new TreeSet<>(rollupColumns);
        for (String key : keys) {
            assertTrue(rollupColumnSet.contains(key), key);
        }

        try (Connection c = SqliteTestSupport.openFile(dir.resolve("cols.db"))) {
            SqliteSchema.createVersion1(c);
            List<String> pragmaOrder = new ArrayList<>();
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
                while (rs.next()) {
                    pragmaOrder.add(rs.getString("name"));
                }
            }
            Set<String> tableColumns = new TreeSet<>(pragmaOrder);
            tableColumns.remove("minute_epoch");
            tableColumns.remove("extra");
            assertEquals(tableColumns, keys);
            for (String col : rollupColumns) {
                assertTrue(tableColumns.contains(col), col);
            }
        }
    }
}
