package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RollupColumnsTest {

    @TempDir
    Path dir;

    @Test
    void rollupRowKeysMatchTheRollupsTableColumns() throws Exception {
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(19.0, 52.0, 3, 4.5, 8.0, 40.0, 19.5, 55.0, 2.0, 60.0, 120.0, 4.0, 3.0, 900.0, 400.0, 20.0);
        acc.addSample(20.0, 48.0, 4, 4.6, 8.1, 42.0, 19.5, 56.0, 2.5, 61.0, 119.0, 5.0, 3.5, 910.0, 410.0, 25.0);
        JsonObject row = acc.finalizeRow(1_700_000_040L);
        Set<String> keys = new TreeSet<>(row.keySet());
        keys.remove("ts");

        StorageOpenResult res = SqliteEngine.open(SqliteOpenRequest
                .defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        Set<String> columns = new TreeSet<>();
        try {
            try (Statement s = res.engine().connection().createStatement();
                 ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
                while (rs.next()) {
                    columns.add(rs.getString("name"));
                }
            }
        } finally {
            res.engine().close();
        }
        columns.remove("minute_epoch");
        columns.remove("extra");
        assertEquals(columns, keys);
    }
}
