package dev.mcstatus.watchtower.core.live;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LiveRawWindowTest {

    @Test
    void jsonClampIsAlways24() {
        assertEquals(24, LiveRawWindow.clampJson(0));
        assertEquals(24, LiveRawWindow.clampJson(24));
        assertEquals(24, LiveRawWindow.clampJson(72));
        assertEquals(24, LiveRawWindow.clampJson(400));
    }

    @Test
    void sqliteClampIs24To336() {
        assertEquals(24, LiveRawWindow.clampSqlite(23));
        assertEquals(24, LiveRawWindow.clampSqlite(24));
        assertEquals(72, LiveRawWindow.clampSqlite(72));
        assertEquals(336, LiveRawWindow.clampSqlite(336));
        assertEquals(336, LiveRawWindow.clampSqlite(400));
    }

    @Test
    void twentyFourHoursMatchesTheOldDownsample() {
        long nowSec = 1_700_000_000L;
        List<LiveSeriesRetention.Point> points = List.of(
                new LiveSeriesRetention.Point(nowSec - 3600, 1.0),
                new LiveSeriesRetention.Point(nowSec - 7200, 2.0),
                new LiveSeriesRetention.Point(nowSec - 25 * 3600, 3.0)
        );
        List<LiveSeriesRetention.Point> twoArg = LiveSeriesRetention.downsample(points, nowSec);
        List<LiveSeriesRetention.Point> threeArg = LiveSeriesRetention.downsample(points, nowSec, 24);
        assertEquals(twoArg, threeArg);
    }

    @Test
    void seventyTwoHoursStartsTheMinuteTierThere() {
        long nowSec = 1_700_000_000L;
        long t73 = nowSec - 73L * 3600;
        List<LiveSeriesRetention.Point> points = List.of(
                new LiveSeriesRetention.Point(nowSec - 71L * 3600, 5.0),
                new LiveSeriesRetention.Point(t73, 2.0),
                new LiveSeriesRetention.Point(t73 + 10, 4.0)
        );
        List<LiveSeriesRetention.Point> out = LiveSeriesRetention.downsample(points, nowSec, 72);
        assertEquals(2, out.size());
        long bucketStart = (t73 / 60) * 60;
        assertEquals(bucketStart, out.get(0).epochSec());
        assertEquals(3.0, out.get(0).value(), 1e-9);
        assertEquals(nowSec - 71L * 3600, out.get(1).epochSec());
        assertEquals(5.0, out.get(1).value());
    }

    @Test
    void sevenDaysLeavesTheMinuteTierEmpty() {
        long nowSec = 1_700_000_000L;
        long t169 = nowSec - 169L * 3600;
        List<LiveSeriesRetention.Point> points = List.of(
                new LiveSeriesRetention.Point(nowSec - 167L * 3600, 1.0),
                new LiveSeriesRetention.Point(t169, 9.0)
        );
        List<LiveSeriesRetention.Point> out = LiveSeriesRetention.downsample(points, nowSec, 168);
        assertEquals(2, out.size());
        long bucketStart = (t169 / 300) * 300;
        assertEquals(bucketStart, out.get(0).epochSec());
        assertEquals(9.0, out.get(0).value(), 1e-9);
        assertEquals(nowSec - 167L * 3600, out.get(1).epochSec());
        assertEquals(1.0, out.get(1).value());
    }

    @Test
    void jsonAdapterStoresTheClampedWindow() {
        JsonMetricsStore json = new JsonMetricsStore();
        json.configureRawWindow(72);
        assertEquals(24, json.rawWindowHours());

        InMemoryMetricsStore mem = new InMemoryMetricsStore();
        mem.configureRawWindow(72);
        assertEquals(24, mem.rawWindowHours());
    }
}
