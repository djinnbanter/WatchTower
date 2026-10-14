package dev.mcstatus.watchtower.core.live;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveSeriesRetentionTest {

    @Test
    void pruneRemovesPointsOutsideRetentionWindow() {
        long now = Instant.now().getEpochSecond();
        List<LiveSeriesRetention.Point> points = new ArrayList<>();
        points.add(new LiveSeriesRetention.Point(now - 48 * 3600, 1.0));
        points.add(new LiveSeriesRetention.Point(now - 3600, 2.0));
        points.add(new LiveSeriesRetention.Point(now - 60, 3.0));

        List<LiveSeriesRetention.Point> pruned = LiveSeriesRetention.pruneAndDownsample(points, 24, 150_000);

        assertEquals(2, pruned.size());
        assertTrue(pruned.get(0).epochSec() >= now - 24 * 3600);
    }

    @Test
    void downsampleBucketsOlderThanOneDay() {
        long now = Instant.now().getEpochSecond();
        List<LiveSeriesRetention.Point> points = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            long t = now - 2 * 24 * 3600 + i * 30L;
            points.add(new LiveSeriesRetention.Point(t, i));
        }

        List<LiveSeriesRetention.Point> out = LiveSeriesRetention.downsample(points, now);

        assertTrue(out.size() < points.size());
        assertTrue(out.size() >= 1);
    }

    @Test
    void appendPointCapsAtMaxPoints() {
        long now = Instant.now().getEpochSecond();
        List<LiveSeriesRetention.Point> series = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            LiveSeriesRetention.appendPoint(series, now - i, i, 24, 50);
        }
        assertTrue(series.size() <= 50);
    }

    @Test
    void appendWithoutCompactSkipsDownsampleAndKeepsRawPoints() {
        List<LiveSeriesRetention.Point> series = new ArrayList<>();
        long base = java.time.Instant.now().getEpochSecond() - 40;
        for (int i = 0; i < 40; i++) {
            LiveSeriesRetention.appendPoint(series, base + i, i, 24, 150_000, false);
        }
        assertEquals(40, series.size(), "non-compacting appends must keep every raw point");
        for (int i = 1; i < series.size(); i++) {
            assertTrue(series.get(i - 1).epochSec() <= series.get(i).epochSec(),
                    "series must stay in chronological order");
        }
    }

    @Test
    void appendWithoutCompactStillPrunesWhenOverMaxPoints() {
        List<LiveSeriesRetention.Point> series = new ArrayList<>();
        long base = java.time.Instant.now().getEpochSecond() - 20;
        for (int i = 0; i < 20; i++) {
            LiveSeriesRetention.appendPoint(series, base + i, i, 24, 10, false);
        }
        assertTrue(series.size() <= 10,
                "maxPoints is a hard ceiling even when compaction is deferred, got " + series.size());
    }

    @Test
    void appendOutOfOrderPointLandsInChronologicalPosition() {
        List<LiveSeriesRetention.Point> series = new ArrayList<>();
        long base = java.time.Instant.now().getEpochSecond() - 10;
        LiveSeriesRetention.appendPoint(series, base, 1.0, 24, 150_000, false);
        LiveSeriesRetention.appendPoint(series, base + 2, 3.0, 24, 150_000, false);
        LiveSeriesRetention.appendPoint(series, base + 1, 2.0, 24, 150_000, false);

        assertEquals(3, series.size());
        assertEquals(base, series.get(0).epochSec());
        assertEquals(base + 1, series.get(1).epochSec());
        assertEquals(base + 2, series.get(2).epochSec());
        assertEquals(2.0, series.get(1).value());
    }

    @Test
    void insertionIndexFindsPositionAfterEqualTimestamps() {
        List<LiveSeriesRetention.Point> series = List.of(
                new LiveSeriesRetention.Point(100, 1),
                new LiveSeriesRetention.Point(200, 2),
                new LiveSeriesRetention.Point(200, 3),
                new LiveSeriesRetention.Point(300, 4));
        assertEquals(0, LiveSeriesRetention.insertionIndex(series, 50));
        assertEquals(1, LiveSeriesRetention.insertionIndex(series, 100));
        assertEquals(3, LiveSeriesRetention.insertionIndex(series, 200));
        assertEquals(4, LiveSeriesRetention.insertionIndex(series, 999));
    }
}
