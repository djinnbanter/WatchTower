package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LiveTierEquivalenceTest {

    private static final String ASSERT_MSG =
            "Clock: Instant.now() at the start of the test. Points sit at least 30 seconds inside each tier. "
                    + "Both stores were thinned once at that clock. Production JSON thins at each full rewrite, "
                    + "every 10 minutes. Production SQLite thins about once an hour on the writer.";

    @TempDir
    Path dir;

    @Test
    void sameClockMatchesAtOneHourThreeDaysAndThirtyDays() throws Exception {
        long now = Instant.now().getEpochSecond();
        long threeDays = 3L * 86_400;
        long thirtyDays = 30L * 86_400;
        long[][] pairs = {
                {now - 3600, now - 3590},
                {now - threeDays, now - threeDays + 10},
                {now - thirtyDays, now - thirtyDays + 10},
        };

        LiveHistoryStore live = new LiveHistoryStore();
        live.configure(1, 2160, 30, null);

        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        try {
            SqliteMetricsStore sqlite = new SqliteMetricsStore(writer);
            sqlite.configureLive(1, 2160, 30, dir.resolve("live-history.json"));
            sqlite.configureRawWindow(24);
            sqlite.configureRollups(dir.resolve("performance-rollups.json"), 90, true);

            double value = 1.0;
            for (long[] pair : pairs) {
                for (long epoch : pair) {
                    appendMspt(live, epoch, value);
                    writer.enqueueLive(LiveSeriesCodes.code("mspt"), epoch, value);
                    value += 1.0;
                }
            }
            StorageTestHooks.flush(writer);
            live.compactForFlush();
            StorageTestHooks.thin(writer, now, 24, 2160, 90);

            for (int hours : new int[] {1, 72, 720}) {
                JsonObject expected = live.getSamples(hours, 5000);
                JsonObject actual = sqlite.liveSamplesForHours(hours, 5000);
                assertEquals(expected, actual, ASSERT_MSG);
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static void appendMspt(LiveHistoryStore live, long epoch, double mspt) {
        live.setClockForTest(() -> epoch);
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", mspt);
        live.append(snap);
    }
}
