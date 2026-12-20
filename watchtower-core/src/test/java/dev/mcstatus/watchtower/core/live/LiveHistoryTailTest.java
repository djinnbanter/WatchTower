package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.TestFolderFault;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pending list, the tail append and the ten-minute full rewrite. */
class LiveHistoryTailTest {

    @TempDir
    Path dir;

    /** Seconds since the epoch the test clock reads. Starts about five and a half hours in the past. */
    private final AtomicLong clock = new AtomicLong(Instant.now().getEpochSecond() - 20_000);

    private Path main() {
        return dir.resolve("live-history.json");
    }

    private Path tail() {
        return LiveHistoryFiles.tailOf(main());
    }

    /** A store on the temp folder, driven by the test clock, with a listener so append never writes inline. */
    private LiveHistoryStore store() {
        LiveHistoryStore s = new LiveHistoryStore();
        s.configure(1, 24, 30, main());
        s.setClockForTest(clock::get);
        s.setFlushListener(() -> { });
        return s;
    }

    private static JsonObject snap(double mspt, double tps) {
        JsonObject o = new JsonObject();
        o.addProperty("mspt", mspt);
        o.addProperty("tps", tps);
        return o;
    }

    /** One append through each path, each at a new second. */
    private void appendRound(LiveHistoryStore s, double v) {
        clock.incrementAndGet();
        s.append(snap(v, 20.0));
        long t = clock.incrementAndGet();
        s.appendThermal(t, v + 40.0, v + 10.0);
        t = clock.incrementAndGet();
        s.appendIoMetrics(t, v + 1.0, v + 2.0, v + 3.0, v + 4.0);
    }

    private LiveHistoryStore reload() throws IOException {
        LiveHistoryStore fresh = new LiveHistoryStore();
        fresh.configure(1, 24, 30, main());
        fresh.loadFromDisk();
        return fresh;
    }

    private static Map<String, List<LiveSeriesRetention.Point>> series(LiveHistoryStore s) {
        return s.snapshotForFlush().series();
    }

    private static int totalPoints(LiveHistoryStore s) {
        int n = 0;
        for (List<LiveSeriesRetention.Point> list : series(s).values()) {
            n += list.size();
        }
        return n;
    }

    @Test
    void firstPersistIsAFullRewrite() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        assertTrue(Files.isRegularFile(main()));
        assertFalse(Files.exists(tail()));
        assertEquals(series(s), series(reload()));
    }

    @Test
    void persistWithinIntervalAppendsOnlyTheTail() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        byte[] mainBefore = Files.readAllBytes(main());

        long t0 = clock.get();
        appendRound(s, 2.25);
        s.persist();

        assertArrayEquals(mainBefore, Files.readAllBytes(main()));
        List<String> expected = List.of(
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("mspt", t0 + 1, 2.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("tps", t0 + 1, 20.0)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("thermal_package", t0 + 2, 42.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("thermal_ambient", t0 + 2, 12.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("net_rx_mbps", t0 + 3, 3.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("net_tx_mbps", t0 + 3, 4.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("disk_read_mb_s", t0 + 3, 5.25)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("disk_write_mb_s", t0 + 3, 6.25)));
        assertEquals(expected, Files.readAllLines(tail(), StandardCharsets.UTF_8));
        assertEquals(0, s.pendingCountForTest());
    }

    @Test
    void rewriteAfterIntervalDeletesTail() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        s.persist();
        assertTrue(Files.exists(tail()));
        byte[] mainBefore = Files.readAllBytes(main());

        clock.addAndGet(LiveHistoryStore.FULL_REWRITE_INTERVAL_SEC);
        appendRound(s, 3.5);
        s.persist();

        assertFalse(Files.exists(tail()));
        assertFalse(java.util.Arrays.equals(mainBefore, Files.readAllBytes(main())));
        assertEquals(series(s), series(reload()));
    }

    @Test
    void crashAfterTailAppendKeepsEveryPoint() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        s.persist();
        appendRound(s, 3.5);
        s.persist();
        assertTrue(Files.exists(tail()));

        // No stop write: the process is gone. A new store sees main plus tail.
        assertEquals(series(s), series(reload()));
    }

    @Test
    void crashBetweenMoveAndTailDeleteGivesNoDuplicates() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        s.persist();
        appendRound(s, 3.5);
        clock.addAndGet(LiveHistoryStore.FULL_REWRITE_INTERVAL_SEC);
        s.setAfterMainMoveForTest(() -> {
            throw new IllegalStateException("crash after the move");
        });

        assertThrows(IllegalStateException.class, s::persist);
        assertTrue(Files.exists(tail()), "the tail is kept when the rewrite does not finish");

        Map<String, List<LiveSeriesRetention.Point>> original = series(s);
        Map<String, List<LiveSeriesRetention.Point>> reloaded = series(reload());
        for (String name : original.keySet()) {
            assertEquals(original.get(name).size(), reloaded.get(name).size(), name);
        }
        assertEquals(original, reloaded);
    }

    @Test
    void crashBeforeFirstRewriteKeepsTailPoints() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        // The rewrite cannot create its temp file, so the first full rewrite fails after the tail append.
        // The tail file already exists, so the folder can refuse new files without refusing the append.
        Files.createFile(tail());
        try (TestFolderFault fault = TestFolderFault.denyNewFiles(dir)) {
            assertThrows(IOException.class, s::persist);
        }
        assertFalse(Files.exists(main()));
        assertTrue(Files.isRegularFile(tail()));
        assertTrue(Files.size(tail()) > 0, "the pending points are in the tail");

        LiveHistoryStore fresh = reload();
        assertEquals(series(s), series(fresh));
        assertEquals(8, totalPoints(fresh));
    }

    @Test
    void pointsAppendedDuringRewriteAreNotDoubled() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        clock.addAndGet(LiveHistoryStore.FULL_REWRITE_INTERVAL_SEC);
        // One point lands while the rewrite thins (it reaches the main file and the pending list),
        // and one after the move (pending list only).
        s.setBeforePruneForTest(() -> s.append(snap(7.0, 19.0)));
        s.setAfterMainMoveForTest(() -> {
            clock.incrementAndGet();
            s.append(snap(8.0, 18.0));
        });
        s.persist();
        s.setBeforePruneForTest(null);
        s.setAfterMainMoveForTest(null);
        clock.incrementAndGet();
        s.persist();
        assertTrue(Files.exists(tail()));

        LiveHistoryStore fresh = reload();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : series(fresh).entrySet()) {
            Set<Long> seen = new HashSet<>();
            for (LiveSeriesRetention.Point p : e.getValue()) {
                assertTrue(seen.add(p.epochSec()), e.getKey() + " has epoch " + p.epochSec() + " twice");
            }
        }
        assertEquals(series(s), series(fresh));
    }

    @Test
    void rewriteStillDueAfterClockGoesBack() throws IOException {
        long base = clock.get();
        LiveHistoryStore s = store();
        clock.set(base + 10_000);
        appendRound(s, 1.5);
        s.persist();
        assertFalse(Files.exists(tail()));

        // The clock steps back (NTP correction). The next persist must not wait for it to catch up.
        clock.set(base + 9_000);
        appendRound(s, 2.5);
        s.persist();
        assertFalse(Files.exists(tail()), "a clock that went back must give a full rewrite");
        assertEquals(series(s), series(reload()));
    }

    @Test
    void failedTailAppendKeepsPointsAndForcesRewrite() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        int pending = s.pendingCountForTest();
        assertEquals(8, pending);
        Files.createDirectories(tail());

        assertThrows(IOException.class, s::persist);
        assertEquals(pending, s.pendingCountForTest());

        Files.delete(tail());
        s.persist();
        assertFalse(Files.exists(tail()), "after a failed append the next persist is a full rewrite");
        assertEquals(0, s.pendingCountForTest());
        assertEquals(series(s), series(reload()));
    }

    @Test
    void pendingOverflowForcesRewriteAndKeepsMemory() throws IOException {
        LiveHistoryStore s = store();
        s.setFullRewriteIntervalForTest(86_400);
        LiveHistoryStore reference = new LiveHistoryStore();
        reference.configure(1, 24, 30, null);
        s.persist();
        assertFalse(Files.exists(tail()));

        // 50,000 I/O readings of four points each, then one thermal point: PENDING_CAP + 1 points.
        long start = Instant.now().getEpochSecond() - 60_000;
        int readings = LiveHistoryStore.PENDING_CAP / 4;
        for (int i = 0; i < readings; i++) {
            long t = start + i;
            double v = i % 100;
            s.appendIoMetrics(t, v, v + 1, v + 2, v + 3);
            reference.appendIoMetrics(t, v, v + 1, v + 2, v + 3);
        }
        s.appendThermal(start + readings, 50.0, null);
        reference.appendThermal(start + readings, 50.0, null);
        assertEquals(1, s.pendingCountForTest());

        s.persist();
        assertFalse(Files.exists(tail()), "an overflowed pending list forces a full rewrite");
        reference.compactForFlush();
        Path expected = dir.resolve("reference.json");
        LiveHistoryStore.writeSnapshot(expected, reference.snapshotForFlush());
        assertArrayEquals(Files.readAllBytes(expected), Files.readAllBytes(main()));
        assertEquals(LiveHistoryStore.PENDING_CAP + 1, totalPoints(reload()));
    }

    @Test
    void stopWriteDeletesTail() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        s.persist();
        assertTrue(Files.exists(tail()));
        appendRound(s, 3.5);

        s.persistFull();
        assertFalse(Files.exists(tail()));
        assertEquals(0, s.pendingCountForTest());
        LiveHistoryStore fresh = reload();
        assertEquals(series(s), series(fresh));
        assertEquals(24, totalPoints(fresh));
    }

    @Test
    void failedStopWriteKeepsPendingPointsInTheTail() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        assertFalse(Files.exists(tail()));
        appendRound(s, 2.5);
        assertEquals(8, s.pendingCountForTest());
        // The stop rewrite cannot create its temp file. The tail file exists first, so the append still works.
        Files.createFile(tail());
        try (TestFolderFault fault = TestFolderFault.denyNewFiles(dir)) {
            assertThrows(IOException.class, s::persistFull);
        }
        assertTrue(Files.isRegularFile(tail()), "the stop write appends pending points before it rewrites");
        assertTrue(Files.size(tail()) > 0, "the pending points are in the tail");

        LiveHistoryStore fresh = reload();
        assertEquals(series(s), series(fresh));
        assertEquals(16, totalPoints(fresh));
    }

    @Test
    void inMemoryStoreRecordsNoPending() {
        LiveHistoryStore s = new LiveHistoryStore();
        s.configure(1, 24, 30, null);
        s.setClockForTest(clock::get);
        appendRound(s, 1.5);
        appendRound(s, 2.5);
        assertEquals(0, s.pendingCountForTest());
        assertEquals(16, totalPoints(s));
        List<String> none = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.forEach(p -> none.add(p.toString()));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        assertEquals(List.of(), none);
    }

    @Test
    void failedAppendLeavesNoPartialLines() throws IOException {
        LiveHistoryStore s = store();
        appendRound(s, 1.5);
        s.persist();
        appendRound(s, 2.5);
        s.persist();
        byte[] tailBefore = Files.readAllBytes(tail());
        appendRound(s, 3.5);
        // The disk fills after three of the eight lines are written.
        s.setTailLineHookForTest(n -> {
            if (n == 3) {
                throw new IOException("disk full after three lines");
            }
        });

        assertThrows(IOException.class, s::persist);
        assertArrayEquals(tailBefore, Files.readAllBytes(tail()), "a failed append leaves the tail as it was");
        assertEquals(8, s.pendingCountForTest());

        // The retry is a full rewrite. Its own rewrite fails here, so the lines it appended stay to be read.
        s.setTailLineHookForTest(null);
        try (TestFolderFault fault = TestFolderFault.denyNewFiles(dir)) {
            assertThrows(IOException.class, s::persist);
        }
        List<String> lines = Files.readAllLines(tail(), StandardCharsets.UTF_8);
        assertEquals(16, lines.size());
        assertEquals(16, new HashSet<>(lines).size(), "each point is in the tail once");

        LiveHistoryStore fresh = reload();
        assertEquals(series(s), series(fresh));
        assertEquals(24, totalPoints(fresh));
    }

    @Test
    void inlineWriteResetsTheRewriteTimer() throws IOException {
        LiveHistoryStore s = new LiveHistoryStore();
        s.configure(1, 24, 30, main());
        s.setClockForTest(clock::get);
        // No listener: the first append writes the main file on the caller's thread.
        clock.incrementAndGet();
        s.append(snap(1.5, 20.0));
        assertTrue(Files.isRegularFile(main()));
        assertEquals(0, s.pendingCountForTest());
        byte[] mainBefore = Files.readAllBytes(main());

        long t = clock.incrementAndGet();
        s.append(snap(2.5, 19.0));
        s.persist();

        assertArrayEquals(mainBefore, Files.readAllBytes(main()), "the inline write counts as the last full rewrite");
        assertEquals(List.of(
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("mspt", t, 2.5)),
                LiveHistoryFiles.tailLine(new LiveHistoryFiles.TailPoint("tps", t, 19.0))),
                Files.readAllLines(tail(), StandardCharsets.UTF_8));
    }

    @Test
    void sameSecondReadingReplacesThePoint() throws IOException {
        LiveHistoryStore s = store();
        long t = clock.incrementAndGet();
        // The bind-time reading and the first live reading land in the same second.
        s.appendSystemBasics(t, 10.0, 6.0, 16.0, 40.0);
        s.appendSystemBasics(t, 11.0, 5.0, 16.0, 41.0);

        Map<String, List<LiveSeriesRetention.Point>> m = series(s);
        assertEquals(List.of(new LiveSeriesRetention.Point(t, 11.0)), m.get("mem_available_gb"));
        assertEquals(List.of(new LiveSeriesRetention.Point(t, 5.0)), m.get("mem_used_gb"));
        assertEquals(List.of(new LiveSeriesRetention.Point(t, 16.0)), m.get("mem_total_gb"));
        assertEquals(List.of(new LiveSeriesRetention.Point(t, 41.0)), m.get("disk_use_pct"));
        assertEquals(4, s.pendingCountForTest(), "the queued tail point is replaced, not added again");

        s.persist();
        long t2 = clock.incrementAndGet();
        s.appendSystemBasics(t2, 12.0, 4.0, 16.0, 42.0);
        s.appendSystemBasics(t2, 13.0, 3.0, 16.0, 43.0);
        s.persist();
        assertEquals(4, Files.readAllLines(tail(), StandardCharsets.UTF_8).size());
        assertEquals(series(s), series(reload()));
    }
}
