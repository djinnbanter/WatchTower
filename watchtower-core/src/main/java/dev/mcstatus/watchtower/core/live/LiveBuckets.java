package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;

/**
 * Clock-aligned buckets for the history route (B1).
 *
 * <p>The old route kept every Nth point from a start that moved with the clock, so each refresh picked other points
 * out of noisy data and the line reshaped itself. Here a bucket is {@code [k * width, (k + 1) * width)} in epoch
 * seconds, so the same readings give the same buckets whatever "now" is. Each bucket carries the average and the
 * peak; a bucket with no readings is left out. Both stores (JSON and SQLite) build their answer through this class so
 * one engine never differs from the other.
 */
public final class LiveBuckets {

    /** Widths in seconds, smallest first. The first five are the ones the Live page was built around. */
    private static final int[] LADDER = {5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 14400, 21600, 43200};

    /** About this many buckets for a window, unless the caller asked for fewer. */
    private static final int TARGET_BUCKETS = 720;

    private LiveBuckets() {
    }

    /** Bucket width for a window: the smallest ladder width that keeps the window under the bucket target. */
    public static int widthSec(long windowSec, int maxPoints) {
        int target = Math.max(1, Math.min(TARGET_BUCKETS, maxPoints));
        for (int w : LADDER) {
            if ((windowSec + w - 1) / w <= target) {
                return w;
            }
        }
        return LADDER[LADDER.length - 1];
    }

    /** Start of the bucket that holds {@code epochSec}. */
    public static long bucketStart(long epochSec, int widthSec) {
        return Math.floorDiv(epochSec, (long) widthSec) * widthSec;
    }

    /**
     * First second a window reads from: {@code now - window}, moved back to a bucket start, so the oldest bucket is
     * whole and its value does not change from one refresh to the next.
     */
    public static long alignedCutoff(long nowSec, long windowSec, int widthSec) {
        return bucketStart(nowSec - windowSec, widthSec);
    }

    /** Sums, counts and peaks per bucket start. */
    public static final class Accumulator {
        private final int widthSec;
        private final TreeMap<Long, double[]> buckets = new TreeMap<>(); // sum, count, max

        public Accumulator(int widthSec) {
            this.widthSec = widthSec;
        }

        public void addRaw(long epochSec, double value) {
            merge(bucketStart(epochSec, widthSec), value, 1, value);
        }

        /** A bucket another reader already summed (the database does this in SQL). */
        public void addAggregate(long bucketStartSec, double sum, long count, double max) {
            if (count > 0) {
                merge(bucketStart(bucketStartSec, widthSec), sum, count, max);
            }
        }

        private void merge(long start, double sum, long count, double max) {
            double[] b = buckets.get(start);
            if (b == null) {
                buckets.put(start, new double[] {sum, count, max});
            } else {
                b[0] += sum;
                b[1] += count;
                b[2] = Math.max(b[2], max);
            }
        }

        public boolean isEmpty() {
            return buckets.isEmpty();
        }

        /** {@code [{t, v, avg, max}]}, oldest first. {@code v} repeats {@code avg} for readers that know only {@code v}. */
        public JsonArray toJson() {
            JsonArray out = new JsonArray();
            for (Map.Entry<Long, double[]> e : buckets.entrySet()) {
                double avg = round2(e.getValue()[0] / e.getValue()[1]);
                JsonObject o = new JsonObject();
                o.addProperty("t", Instant.ofEpochSecond(e.getKey()).toString());
                o.addProperty("v", avg);
                o.addProperty("avg", avg);
                o.addProperty("max", round2(e.getValue()[2]));
                out.add(o);
            }
            return out;
        }
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
