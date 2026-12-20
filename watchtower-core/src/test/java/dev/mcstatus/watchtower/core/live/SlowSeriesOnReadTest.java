package dev.mcstatus.watchtower.core.live;


import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Host memory and disk are read every 15 seconds; chart history gets one point per reading. */
class SlowSeriesOnReadTest {

    private static final List<String> SLOW = List.of("mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct");

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong();

    private LiveHistoryStore store() {
        LiveHistoryStore s = new LiveHistoryStore();
        s.configure(1, 24, 30, dir.resolve("live-history.json"));
        s.setClockForTest(clock::get);
        s.setFlushListener(() -> { });
        return s;
    }

    private static JsonObject snapshot(int i, boolean withSlow) {
        JsonObject o = new JsonObject();
        o.addProperty("mspt", 2.0 + (i % 5));
        o.addProperty("tps", 20.0);
        o.addProperty("players_online", 1);
        if (withSlow) {
            o.addProperty("mem_available_gb", 8.0 + i);
            o.addProperty("mem_used_gb", 4.0 + i);
            o.addProperty("mem_total_gb", 16.0);
            o.addProperty("disk_use_pct", 40.0 + i);
        }
        return o;
    }

    /** 600 one-second snapshots ending just before now; a slow reading every 15 seconds if asked. */
    private void run(LiveHistoryStore s, boolean readings) {
        long start = Instant.now().getEpochSecond() - 600;
        for (int i = 0; i < 600; i++) {
            clock.set(start + i);
            s.append(snapshot(i, true));
            if (readings && i % 15 == 0) {
                s.appendSystemBasics(start + i, 8.0 + i, 4.0 + i, 16.0, 40.0 + i);
            }
        }
    }

    @Test
    void slowSeriesGetOnePointPerReading() {
        LiveHistoryStore s = store();
        run(s, true);
        JsonObject samples = s.getSamplesForMinutes(15, 5000);
        for (String name : SLOW) {
            assertEquals(40, samples.getAsJsonArray(name).size(), name);
        }
        // 600 one-second readings in 5 second buckets: 120, or 121 when the run straddles a bucket edge.
        int msptBuckets = samples.getAsJsonArray("mspt").size();
        assertTrue(msptBuckets == 120 || msptBuckets == 121, "mspt buckets: " + msptBuckets);
        assertEquals(5, samples.get("bucket_sec").getAsInt());
    }

    @Test
    void latestStillCarriesTheFourEverySecond() {
        LiveHistoryStore s = store();
        run(s, true);
        JsonObject latest = s.getLatestWithMeta().getAsJsonObject("latest");
        assertEquals(8.0 + 599, latest.get("mem_available_gb").getAsDouble(), 1e-9);
        assertEquals(4.0 + 599, latest.get("mem_used_gb").getAsDouble(), 1e-9);
        assertEquals(16.0, latest.get("mem_total_gb").getAsDouble(), 1e-9);
        assertEquals(40.0 + 599, latest.get("disk_use_pct").getAsDouble(), 1e-9);
    }

    @Test
    void nullValueAddsNoPoint() {
        LiveHistoryStore s = store();
        long now = Instant.now().getEpochSecond() - 10;
        s.appendSystemBasics(now, null, 5.0, null, 30.0);
        JsonObject samples = s.getSamplesForMinutes(15, 5000);
        assertEquals(0, samples.getAsJsonArray("mem_available_gb").size());
        assertEquals(1, samples.getAsJsonArray("mem_used_gb").size());
        assertEquals(0, samples.getAsJsonArray("mem_total_gb").size());
        assertEquals(1, samples.getAsJsonArray("disk_use_pct").size());
    }

    @Test
    void appendNoLongerStoresTheFour() {
        LiveHistoryStore s = store();
        run(s, false);
        JsonObject samples = s.getSamplesForMinutes(15, 5000);
        for (String name : SLOW) {
            assertEquals(0, samples.getAsJsonArray(name).size(), name);
        }
        int msptBuckets = samples.getAsJsonArray("mspt").size();
        assertTrue(msptBuckets == 120 || msptBuckets == 121, "mspt buckets: " + msptBuckets);
    }
}
