package dev.mcstatus.watchtower.core.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B1 at store level: the JSON engine and the SQLite engine answer a history read with clock-aligned buckets, the same
 * readings give the same buckets at two different "now" values inside one bucket width, and the two engines agree.
 */
class LiveBucketsStoreTest {

    /** A multiple of every bucket width in use, so the test knows where buckets start. */
    private static final long BASE = 1_800_000_000L - (1_800_000_000L % 3600L);

    @TempDir
    Path dir;

    private static JsonObject mspt(double v) {
        JsonObject s = new JsonObject();
        s.addProperty("mspt", v);
        return s;
    }

    /** 300 s of readings, one a second, mspt = (second % 10) + 10, so every 5 s bucket has a known average. */
    private static void feed(java.util.function.Consumer<JsonObject> append, AtomicLong clock) {
        for (int i = 0; i < 300; i++) {
            clock.set(BASE + i);
            append.accept(mspt((i % 10) + 10));
        }
    }

    private static JsonArray series(JsonObject samples) {
        return samples.getAsJsonArray("mspt");
    }

    private static void assertBuckets(JsonObject samples) {
        assertEquals(5, samples.get("bucket_sec").getAsInt());
        JsonArray a = series(samples);
        assertTrue(a.size() >= 59, "one bucket per 5 s, got " + a.size());
        JsonObject first = a.get(0).getAsJsonObject();
        assertEquals(0, Instant.parse(first.get("t").getAsString()).getEpochSecond() % 5, "starts on a 5 s multiple");
        // seconds 0..4 of every 10 hold 10..14 (avg 12, max 14); seconds 5..9 hold 15..19 (avg 17, max 19)
        for (int i = 0; i < a.size(); i++) {
            JsonObject b = a.get(i).getAsJsonObject();
            long start = Instant.parse(b.get("t").getAsString()).getEpochSecond();
            boolean low = (start - BASE) % 10 == 0;
            assertEquals(low ? 12.0 : 17.0, b.get("avg").getAsDouble(), 1e-9, "avg at " + start);
            assertEquals(b.get("avg").getAsDouble(), b.get("v").getAsDouble(), 1e-9);
            assertEquals(low ? 14.0 : 19.0, b.get("max").getAsDouble(), 1e-9, "max at " + start);
        }
    }

    @Test
    void jsonEngineBucketsAreStableAcrossNow() {
        AtomicLong clock = new AtomicLong(BASE);
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, dir.resolve("live-history.json"));
        store.setClockForTest(clock::get);
        feed(store::append, clock);

        store.setWindowClockForTest(() -> BASE + 301);
        JsonObject early = store.getSamplesForMinutes(10, 2000);
        store.setWindowClockForTest(() -> BASE + 304);
        JsonObject late = store.getSamplesForMinutes(10, 2000);

        assertEquals(early, late, "now moved 3 s inside one 5 s bucket: nothing may change");
        assertBuckets(early);
    }

    @Test
    void jsonEngineSkipsEmptyBuckets() {
        AtomicLong clock = new AtomicLong(BASE);
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, dir.resolve("live-history.json"));
        store.setClockForTest(clock::get);
        clock.set(BASE + 10);
        store.append(mspt(10));
        clock.set(BASE + 200);
        store.append(mspt(30));
        store.setWindowClockForTest(() -> BASE + 301);
        assertEquals(2, series(store.getSamplesForMinutes(10, 2000)).size());
    }

    @Test
    void sqliteEngineBucketsAreStableAcrossNowAndMatchJson() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        try {
            AtomicLong clock = new AtomicLong(BASE);
            SqliteMetricsStore sqlite = new SqliteMetricsStore(writer);
            sqlite.configureLive(1, 24, 30, dir.resolve("live-history.json"));
            sqlite.setClockForTest(clock::get);
            feed(sqlite::appendLive, clock);
            StorageTestHooks.flush(writer);

            clock.set(BASE + 301);
            JsonObject early = sqlite.liveSamplesForMinutes(10, 2000);
            clock.set(BASE + 304);
            JsonObject late = sqlite.liveSamplesForMinutes(10, 2000);
            assertEquals(early, late, "now moved 3 s inside one 5 s bucket: nothing may change");
            assertBuckets(early);

            // the same readings in the JSON engine give the same answer for the same series
            LiveHistoryStore json = new LiveHistoryStore();
            json.configure(1, 24, 30, dir.resolve("json-history.json"));
            AtomicLong jclock = new AtomicLong(BASE);
            json.setClockForTest(jclock::get);
            feed(json::append, jclock);
            json.setWindowClockForTest(() -> BASE + 304);
            assertEquals(series(json.getSamplesForMinutes(10, 2000)), series(late));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }
}
