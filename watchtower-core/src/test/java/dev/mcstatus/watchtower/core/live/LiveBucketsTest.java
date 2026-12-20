package dev.mcstatus.watchtower.core.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** B1: buckets sit on the clock, not on the moment the page asked. */
class LiveBucketsTest {

    @Test
    void widthFollowsTheWindow() {
        assertEquals(5, LiveBuckets.widthSec(5 * 60, 2000));
        assertEquals(5, LiveBuckets.widthSec(60 * 60, 2000));
        assertEquals(10, LiveBuckets.widthSec(2 * 3600, 2000));
        assertEquals(30, LiveBuckets.widthSec(6 * 3600, 2000));
        assertEquals(60, LiveBuckets.widthSec(12 * 3600, 2000));
        assertEquals(120, LiveBuckets.widthSec(24 * 3600, 2000));
        // asking for fewer points widens the bucket, never thins by index
        assertEquals(15, LiveBuckets.widthSec(5 * 60, 20));
    }

    @Test
    void widthDoesNotDependOnNow() {
        assertEquals(LiveBuckets.widthSec(3600, 2000), LiveBuckets.widthSec(3600, 2000));
    }

    @Test
    void bucketStartIsAClockMultiple() {
        assertEquals(1_000_000_005L, LiveBuckets.bucketStart(1_000_000_007L, 5));
        assertEquals(1_000_000_000L, LiveBuckets.bucketStart(1_000_000_004L, 5));
        assertEquals(1_000_000_000L, LiveBuckets.bucketStart(1_000_000_000L, 5));
        assertEquals(999_999_990L, LiveBuckets.bucketStart(999_999_999L, 30));
    }

    @Test
    void cutoffIsAlignedSoTwoNowsInOneBucketAgree() {
        long a = LiveBuckets.alignedCutoff(1_000_000_001L, 600, 10);
        long b = LiveBuckets.alignedCutoff(1_000_000_009L, 600, 10);
        assertEquals(a, b);
        assertEquals(0, a % 10);
    }

    @Test
    void averageAndPeakPerBucket() {
        LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(10);
        acc.addRaw(100, 20.0);
        acc.addRaw(103, 10.0);
        acc.addRaw(109, 15.0);
        acc.addRaw(111, 5.0);
        JsonArray out = acc.toJson();
        assertEquals(2, out.size());
        JsonObject first = out.get(0).getAsJsonObject();
        assertEquals(Instant.ofEpochSecond(100).toString(), first.get("t").getAsString());
        assertEquals(15.0, first.get("avg").getAsDouble(), 1e-9);
        assertEquals(15.0, first.get("v").getAsDouble(), 1e-9, "v repeats avg for old readers");
        assertEquals(20.0, first.get("max").getAsDouble(), 1e-9);
        JsonObject second = out.get(1).getAsJsonObject();
        assertEquals(Instant.ofEpochSecond(110).toString(), second.get("t").getAsString());
        assertEquals(5.0, second.get("avg").getAsDouble(), 1e-9);
    }

    @Test
    void emptyBucketsAreSkipped() {
        LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(5);
        acc.addRaw(100, 1.0);
        acc.addRaw(130, 2.0);
        assertEquals(2, acc.toJson().size(), "nothing is invented for the 25 empty seconds between");
    }

    @Test
    void aggregateFromTheDatabaseMergesWithRawPoints() {
        LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(10);
        acc.addAggregate(100, 30.0, 2, 20.0); // two stored points 10 and 20
        acc.addRaw(107, 30.0);               // a queued one in the same bucket
        JsonObject b = acc.toJson().get(0).getAsJsonObject();
        assertEquals(20.0, b.get("avg").getAsDouble(), 1e-9);
        assertEquals(30.0, b.get("max").getAsDouble(), 1e-9);
        assertTrue(acc.toJson().size() == 1);
    }
}
