package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteMemoryWindowTest {

    @TempDir
    Path dir;

    @Test
    void memoryWindowAnswersWithTheWriterClosed() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        SqliteMetricsStore store = new SqliteMetricsStore(writer);
        store.configureLive(1, 24, 30, dir.resolve("live-history.json"));
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 7.5);
        snap.addProperty("tps", 19.5);
        store.appendLive(snap);
        // With the writer closed any database read fails or is refused; memory must still answer.
        StorageTestHooks.closeWriter(writer);
        long end = Instant.now().getEpochSecond() + 60;
        JsonObject window = ((MemoryWindowSource) store).memoryWindowBefore(end, 10);
        assertTrue(window.has("mspt"), window.toString());
        assertTrue(window.getAsJsonObject("mspt").getAsJsonArray("points").size() > 0, window.toString());
    }
}
