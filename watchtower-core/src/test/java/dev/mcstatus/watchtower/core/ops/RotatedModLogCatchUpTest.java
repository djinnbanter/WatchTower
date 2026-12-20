package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mod errors in rotated logs inside the lookback window reach the live mod error rows under the same key as a
 * {@code latest.log} row, each file once, with a per-file record in state. A report no longer writes those rows.
 */
class RotatedModLogCatchUpTest {

    private static final DateTimeFormatter LOG_TS = DateTimeFormatter.ofPattern("dMMMyyyy HH:mm:ss", Locale.ENGLISH);
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(RulebookService.builtinBook());
    private static final long FILE_CAP = 32L << 20;
    private static final long TOTAL_CAP = 128L << 20;

    @TempDir
    Path dir;

    private Path server;
    private Path logs;
    private Path state;
    private OpsStore store;
    private SqliteStoreFixture fixture;
    private LocalDateTime now;
    private long nowMs;

    @BeforeEach
    void setUp() throws Exception {
        RotatedModLogCatchUp.resetForTest();
        server = Files.createDirectories(dir.resolve("server"));
        logs = Files.createDirectories(server.resolve("logs"));
        state = dir.resolve("state.json");
        store = new JsonOpsStore(dir.resolve("ops-cache.json"), state);
        now = LocalDateTime.now(ZoneId.systemDefault());
        nowMs = System.currentTimeMillis();
    }

    @AfterEach
    void tearDown() throws Exception {
        RotatedModLogCatchUp.resetForTest();
        StateStores.unbind(state);
        if (fixture != null) {
            fixture.close();
        }
    }

    private static String errorLine(LocalDateTime at, String mod) {
        return "[" + at.format(LOG_TS) + "] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: "
                + "Access transformer file META-INF/accesstransformer.cfg provided by mod " + mod + " does not exist!";
    }

    private static long epoch(LocalDateTime at) {
        return at.atZone(ZoneId.systemDefault()).toEpochSecond();
    }

    private static void gz(Path file, String... lines) throws Exception {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void age(Path file, Duration ago) throws Exception {
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - ago.toMillis()));
    }

    private static JsonObject row(JsonObject cache, String mod) {
        if (!cache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
            return null;
        }
        JsonArray entries = cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS)
                .getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES);
        JsonObject found = null;
        for (JsonElement e : entries) {
            if (mod.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                assertNull(found, "one row per mod and category in these tests");
                found = e.getAsJsonObject();
            }
        }
        return found;
    }

    private int total(String mod) throws Exception {
        JsonObject r = row(store.readDocument(), mod);
        return r == null ? 0 : r.get("total").getAsInt();
    }

    private RotatedModLogCatchUp.Result run() throws Exception {
        return RotatedModLogCatchUp.catchUp(store, state, server.toString(), 24, 5, LIMITS);
    }

    private RotatedModLogCatchUp.Result run(OpsStore with, long at) throws Exception {
        return RotatedModLogCatchUp.catchUp(with, state, server.toString(), 24, 5, LIMITS, FILE_CAP, TOTAL_CAP, at);
    }

    private void tailScan() throws Exception {
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        OpsCacheWriter.applyOpsLogScanResult(store, dir.resolve("no-rollups.json"), scan, null, null, null, LIMITS);
    }

    private static final class StateManagerCursorHolder {
        static boolean hasCursor(Path state) throws IOException {
            return dev.mcstatus.watchtower.core.report.state.StateManager.getOpsLogOffset(state).has("file");
        }
    }

    /** Collects what the catch-up logs. */
    private static final class Capture extends Handler {
        final List<LogRecord> seen = new ArrayList<>();
        private final Logger log = Logger.getLogger(RotatedModLogCatchUp.class.getName());
        private Level old;

        Capture start() {
            old = log.getLevel();
            log.setLevel(Level.ALL);
            log.addHandler(this);
            return this;
        }

        void stop() {
            log.removeHandler(this);
            log.setLevel(old);
        }

        @Override public void publish(LogRecord r) {
            seen.add(r);
        }

        @Override public void flush() { }

        @Override public void close() { }
    }

    @Test
    void jsonEngineReadsEachRotatedFileOnce() throws Exception {
        gz(logs.resolve("2026-11-20-1.log.gz"),
                errorLine(now.minusHours(2), "pride"), errorLine(now.minusHours(2), "pride"));
        gz(logs.resolve("2026-10-01-1.log.gz"), errorLine(now.minusDays(60), "oldmod"));
        age(logs.resolve("2026-10-01-1.log.gz"), Duration.ofHours(4));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        // No tail cursor yet, so the newest archive is read in full like the others.
        gz(logs.resolve("2026-11-21-1.log.gz"), errorLine(now.minusHours(1), "newest"));
        Files.writeString(logs.resolve("latest.log"), errorLine(now, "pride") + "\n");
        // Same order as the scheduled job: the catch-up first (no tail cursor yet, so a fresh install), then the tail.
        RotatedModLogCatchUp.Result first = run();
        assertTrue(first.ran());
        assertEquals(2, total("pride"), "the two rotated lines");
        tailScan();
        assertEquals(3, total("pride"), "1 live line + 2 rotated lines, one row");
        assertEquals(1, total("newest"));
        assertNull(row(store.readDocument(), "oldmod"), "lines older than the window are skipped");
        assertFalse(store.readDocument().getAsJsonObject(OpsCacheSchema.MOD_ISSUES)
                .getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES).isEmpty(), "mod issue peek rebuilt");

        assertFalse(run().ran(), "nothing new: nothing read");
        assertEquals(3, total("pride"));
    }

    @Test
    void sqliteStateRecordThroughARealSqliteHandle() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
        StateStores.bind(state, SqliteStateStore.open(fixture.writer()));
        store = SqliteOpsStore.open(fixture.writer(), state);
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        assertTrue(run().ran());
        assertEquals(1, total("pride"));
        JsonObject record = SqliteStateStore.open(fixture.writer()).read()
                .getAsJsonObject(RotatedModLogCatchUp.STATE_KEY).getAsJsonObject("files");
        assertTrue(record.has("2026-11-20-1.log.gz"), "the record lives in the database state");
        assertFalse(Files.exists(state), "and not in a JSON file");
        RotatedModLogCatchUp.resetForTest();
        assertFalse(run().ran(), "a fresh process reads the record back and reads nothing");
        assertEquals(1, total("pride"));
    }

    @Test
    void fileFilterDropsAnArchiveWithAnOldModifiedTime() throws Exception {
        gz(logs.resolve("old.log.gz"), errorLine(now.minusHours(1), "oldfile"));
        age(logs.resolve("old.log.gz"), Duration.ofDays(3));
        gz(logs.resolve("new.log.gz"), errorLine(now.minusHours(1), "newfile"));
        assertTrue(run().ran());
        assertEquals(0, total("oldfile"));
        assertEquals(1, total("newfile"));
    }

    @Test
    void perFileCapIsHard() throws Exception {
        String[] lines = new String[50];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = errorLine(now.minusHours(1), "bulky");
        }
        gz(logs.resolve("big.log.gz"), lines);
        long lineLen = lines[0].length() + 1;
        RotatedModLogCatchUp.Result r = RotatedModLogCatchUp.catchUp(store, state, server.toString(), 24, 5, LIMITS,
                lineLen * 10L, TOTAL_CAP, nowMs);
        assertTrue(r.ran());
        int counted = total("bulky");
        assertTrue(counted >= 9 && counted <= 10, "counted " + counted);
    }

    @Test
    void totalCapLeavesTheRestForALaterPass() throws Exception {
        String line = errorLine(now.minusHours(1), "capped");
        gz(logs.resolve("a.log.gz"), line, line, line, line, line);
        gz(logs.resolve("b.log.gz"), line, line, line, line, line);
        age(logs.resolve("a.log.gz"), Duration.ofMinutes(10));
        long oneFile = 5L * (line.length() + 1);
        RotatedModLogCatchUp.Result r = RotatedModLogCatchUp.catchUp(store, state, server.toString(), 24, 5, LIMITS,
                oneFile, oneFile, nowMs);
        assertEquals(1, r.files(), "the total cap held the second file back");
        assertEquals(5, total("capped"));
        run();
        assertEquals(10, total("capped"), "the held-back file is read next pass, the first is not read twice");
    }

    @Test
    void aHugeLineIsCutAndCountedAgainstTheCap() throws Exception {
        String huge = "[" + now.minusHours(1).format(LOG_TS) + "] [main/INFO] " + "x".repeat(300_000);
        gz(logs.resolve("huge.log.gz"), huge, errorLine(now.minusHours(1), "after"));
        assertTrue(run().ran());
        assertEquals(1, total("after"), "the line after a huge one is still read");
        RotatedModLogCatchUp.resetForTest();
        Files.delete(logs.resolve("huge.log.gz"));
        gz(logs.resolve("huge2.log.gz"), huge, errorLine(now.minusHours(1), "never"));
        RotatedModLogCatchUp.catchUp(store, state, server.toString(), 24, 5, LIMITS, 1000L, 1000L, nowMs);
        assertEquals(0, total("never"), "the cap ended inside the huge line");
    }

    @Test
    void aDamagedArchiveIsSkippedRecordedAndLogged() throws Exception {
        Files.write(logs.resolve("broken.log.gz"), new byte[] {0x1f, (byte) 0x8b, 8, 0, 1, 2, 3, 4, 5, 6, 7, 8});
        gz(logs.resolve("fine.log.gz"), errorLine(now.minusHours(1), "fine"));
        age(logs.resolve("fine.log.gz"), Duration.ofMinutes(5));
        Capture capture = new Capture().start();
        try {
            assertTrue(run().ran());
        } finally {
            capture.stop();
        }
        assertEquals(1, total("fine"));
        assertTrue(capture.seen.stream().anyMatch(r -> r.getMessage().contains("broken.log.gz")),
                "the file name is logged");
        assertFalse(run().ran(), "the damaged file is not read again");
    }

    /** Counts saves and can fail them. */
    private static final class FlakyStore implements OpsStore {
        final OpsStore inner;
        final AtomicInteger saves = new AtomicInteger();
        boolean fail = true;

        FlakyStore(OpsStore inner) {
            this.inner = inner;
        }

        @Override public JsonObject readDocument() throws IOException {
            return inner.readDocument();
        }

        @Override public JsonElement readSection(String s) throws IOException {
            return inner.readSection(s);
        }

        @Override public JsonObject save(OpsChange change) throws IOException {
            saves.incrementAndGet();
            if (fail) {
                throw new IOException("disk full");
            }
            return inner.save(change);
        }

        @Override public void flush() throws IOException {
            inner.flush();
        }

        @Override public void close() throws IOException {
            inner.close();
        }
    }

    @Test
    void writeRecordKeepsAnotherProcessWrite() throws Exception {
        gz(logs.resolve("a.log.gz"), errorLine(now.minusHours(1), "pride"));
        Path raceState = dir.resolve("race").resolve("state.json");
        com.google.gson.JsonObject doc = dev.mcstatus.watchtower.core.report.StateWriteRace
                .keepsOtherProcessWrite(raceState, p -> RotatedModLogCatchUp.catchUp(
                        new JsonOpsStore(dir.resolve("ops-race.json"), p), p, server.toString(), 24, 5, LIMITS));
        StateStores.unbind(raceState);
        assertTrue(doc.has("other_process"));
        assertTrue(doc.has(RotatedModLogCatchUp.STATE_KEY), "the catch-up record is there: " + doc.keySet());
    }

    @Test
    void aFailureWarnsOnceAndBacksOffInsteadOfReadingAgain() throws Exception {
        gz(logs.resolve("a.log.gz"), errorLine(now.minusHours(1), "pride"));
        FlakyStore flaky = new FlakyStore(store);
        Capture capture = new Capture().start();
        try {
            assertFalse(run(flaky, nowMs).ran());
            assertEquals(1, flaky.saves.get());
            run(flaky, nowMs + 60_000L);
            run(flaky, nowMs + 120_000L);
            assertEquals(1, flaky.saves.get(), "backing off: no read, no write");
            run(flaky, nowMs + 11 * 60_000L);
            assertEquals(2, flaky.saves.get(), "tried again after the back-off");
        } finally {
            capture.stop();
        }
        long warnings = capture.seen.stream().filter(r -> r.getLevel().intValue() >= Level.WARNING.intValue()).count();
        assertEquals(1, warnings, "warned once, then quiet");
        flaky.fail = false;
        run(flaky, nowMs + 7L * 3_600_000L);
        assertEquals(1, total("pride"), "the file was put back out of the record and read after recovery");
    }

    @Test
    void aQuietPassTouchesNeitherTheStoreNorTheFiles() throws Exception {
        gz(logs.resolve("a.log.gz"), errorLine(now.minusHours(1), "pride"));
        FlakyStore counting = new FlakyStore(store);
        counting.fail = false;
        run(counting, nowMs);
        int afterFirst = counting.saves.get();
        run(counting, nowMs + 1000L);
        run(counting, nowMs + 2000L);
        assertEquals(afterFirst, counting.saves.get());
    }

    @Test
    void rowTimeIsTheLineTimeNotNow() throws Exception {
        LocalDateTime early = now.minusHours(5).withNano(0);
        LocalDateTime late = now.minusHours(3).withNano(0);
        gz(logs.resolve("a.log.gz"), errorLine(early, "pride"), errorLine(late, "pride"));
        run();
        JsonObject r = row(store.readDocument(), "pride");
        assertNotNull(r);
        assertEquals(epoch(late), r.get("last_seen_epoch").getAsLong(), "the newest line time for the key");
    }

    @Test
    void aLineWithoutATimeFallsBackToTheFileTime() throws Exception {
        gz(logs.resolve("a.log.gz"),
                "[main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file "
                        + "META-INF/accesstransformer.cfg provided by mod untimed does not exist!");
        Path f = logs.resolve("a.log.gz");
        age(f, Duration.ofHours(4));
        long mtimeSec = Files.getLastModifiedTime(f).toMillis() / 1000L;
        run();
        JsonObject r = row(store.readDocument(), "untimed");
        assertNotNull(r);
        assertEquals(mtimeSec, r.get("last_seen_epoch").getAsLong());
    }

    private void seedRow(String mod, int total, String source) throws Exception {
        store.save(s -> {
            JsonObject doc = s.document();
            JsonObject block = doc.has(OpsCacheSchema.MOD_LOG_ERRORS)
                    ? doc.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS) : new JsonObject();
            JsonArray entries = block.has(OpsCacheSchema.MOD_LOG_ENTRIES)
                    ? block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES) : new JsonArray();
            JsonObject e = new JsonObject();
            e.addProperty("mod_id", mod);
            e.addProperty("top_category", "mod_corrupt");
            e.addProperty("total", total);
            e.addProperty("last_seen_epoch", System.currentTimeMillis() / 1000L);
            if (source != null) {
                e.addProperty("source", source);
            }
            entries.add(e);
            block.add(OpsCacheSchema.MOD_LOG_ENTRIES, entries);
            doc.add(OpsCacheSchema.MOD_LOG_ERRORS, block);
        });
    }

    @Test
    void upgradeReplacesTheReportRowsOnceAndDoesNotDouble() throws Exception {
        seedRow("pride", 40, "report");
        gz(logs.resolve("a.log.gz"), errorLine(now.minusHours(1), "pride"), errorLine(now.minusHours(1), "pride"));
        assertTrue(run().ran());
        assertEquals(2, total("pride"), "report row dropped, rotated lines counted once");
        assertFalse(run().ran());
        assertEquals(2, total("pride"));
    }

    @Test
    void upgradeWithNothingToReadStillDropsReportRowsOnlyOnce() throws Exception {
        seedRow("pride", 40, "report");
        assertTrue(run().ran());
        assertEquals(0, total("pride"));
        seedRow("later", 5, "report");
        run();
        assertEquals(5, total("later"), "after the first pass a report-sourced row is left alone");
    }

    @Test
    void newestRotationIsReadFromTheTailOffsetOnly() throws Exception {
        String l1 = errorLine(now.minusMinutes(30), "pride");
        String l2 = errorLine(now.minusMinutes(29), "pride");
        Files.writeString(logs.resolve("latest.log"), l1 + "\n" + l2 + "\n");
        tailScan();
        assertEquals(2, total("pride"), "the tail counted both");
        run(); // the record exists from here on, so the rotation below is not an upgrade
        String l3 = errorLine(now.minusMinutes(5), "pride");
        String l4 = errorLine(now.minusMinutes(4), "pride");
        gz(logs.resolve("2026-11-21-1.log.gz"), l1, l2, l3, l4);
        Files.writeString(logs.resolve("latest.log"), "[" + now.format(LOG_TS) + "] [main/INFO] new\n");
        assertTrue(run().ran());
        assertEquals(4, total("pride"), "only the two lines after the tail offset were added");
    }

    @Test
    void upgradeSeedsTheRecordWithoutReadingWhenTheTailHasRunBefore() throws Exception {
        String l1 = errorLine(now.minusHours(5), "pride");
        String l2 = errorLine(now.minusHours(5), "pride");
        // The tail already counted these two lines (an older session, now rotated into the archive below).
        Files.writeString(logs.resolve("latest.log"), l1 + "\n" + l2 + "\n");
        tailScan();
        assertEquals(2, total("pride"), "the tail counted both");
        // An older session the tail also counted, and the file the tail was reading, rotated just now.
        gz(logs.resolve("2026-11-19-1.log.gz"), l1, l2);
        age(logs.resolve("2026-11-19-1.log.gz"), Duration.ofHours(4));
        gz(logs.resolve("2026-11-20-1.log.gz"), l1, l2);
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        Files.writeString(logs.resolve("latest.log"), "[" + now.format(LOG_TS) + "] [main/INFO] next\n");
        run();
        assertEquals(2, total("pride"), "an upgraded server does not count the tail sessions twice");
        assertFalse(run().ran(), "the files are recorded as read");
        // A file that arrives after the upgrade is read as normal.
        // The newest rotation is only guessed at; the one before it is read in full.
        gz(logs.resolve("2026-11-21-1.log.gz"), errorLine(now.minusMinutes(20), "pride"));
        gz(logs.resolve("2026-11-22-1.log.gz"), errorLine(now.minusMinutes(10), "pride"));
        age(logs.resolve("2026-11-21-1.log.gz"), Duration.ofMinutes(15));
        run();
        assertEquals(3, total("pride"), "a later rotation is read");
    }

    /** A server that ran before but whose state file holds no tail cursor (the cursor sits in the other engine). */
    @Test
    void jsonUpgradeWithNoCursorButLiveMarksInTheOpsCacheReadsNothing() throws Exception {
        assertFalse(StateManagerCursorHolder.hasCursor(state), "no ops_log_offset in the state file");
        seedRow("pride", 3, null); // a live row: the tail counted these sessions
        store.save(sv -> sv.document().getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS)
                .addProperty(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, "2026-11-20T10:00:00"));
        gz(logs.resolve("2026-11-19-1.log.gz"), errorLine(now.minusHours(5), "pride"));
        age(logs.resolve("2026-11-19-1.log.gz"), Duration.ofHours(4));
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        run();
        assertEquals(3, total("pride"), "the live row is not counted again from the archives");
        assertFalse(run().ran(), "and the files are recorded as read");
    }

    @Test
    void jsonUpgradeWithOnlyALiveScanTimeAndNoRowsReadsNothing() throws Exception {
        seedRow("gone", 1, "report");
        store.save(sv -> sv.document().getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS)
                .addProperty(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, "2026-11-20T10:00:00"));
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        run();
        assertEquals(0, total("pride"));
        assertEquals(0, total("gone"), "report rows are still dropped");
    }

    @Test
    void aSqliteCursorReadThroughTheStateSeamMakesItAnUpgrade() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
        StateStores.bind(state, SqliteStateStore.open(fixture.writer()));
        store = SqliteOpsStore.open(fixture.writer(), state);
        JsonObject cursor = new JsonObject();
        cursor.addProperty("file", logs.resolve("latest.log").toString());
        cursor.addProperty("byte_offset", 9078);
        cursor.addProperty("size", 9078);
        dev.mcstatus.watchtower.core.report.state.StateManager.updateOpsLogOffset(state, cursor);
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        run();
        assertEquals(0, total("pride"), "cursor in the database state: nothing read");
    }

    @Test
    void aReportRowAloneIsNotASignThatTheTailRan() throws Exception {
        seedRow("pride", 40, "report");
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        run();
        assertEquals(1, total("pride"), "report row dropped, the file read");
    }

    @Test
    void upgradeStillDropsReportRowsWhenSeeding() throws Exception {
        seedRow("pride", 40, "report");
        Files.writeString(logs.resolve("latest.log"), errorLine(now.minusMinutes(3), "other") + "\n");
        tailScan();
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        assertTrue(run().ran());
        assertEquals(0, total("pride"), "report row dropped, nothing read from the seeded file");
        assertEquals(1, total("other"), "the tail row stays");
    }


    /** A fresh install: a route-path tail scan before the first job pass must not make it look like an upgrade. */
    @Test
    void aTailScanInThisProcessBeforeTheFirstCatchUpDoesNotMakeItAnUpgrade() throws Exception {
        RotatedModLogCatchUp.noteStart(store, state);
        Files.writeString(logs.resolve("latest.log"), errorLine(now.minusMinutes(5), "pride") + "\n");
        tailScan();
        assertTrue(StateManagerCursorHolder.hasCursor(state), "the tail left a cursor");
        // The newest rotation is only guessed at when a cursor exists; the older one is read in full.
        gz(logs.resolve("2026-11-19-1.log.gz"), errorLine(now.minusHours(5), "pride"));
        age(logs.resolve("2026-11-19-1.log.gz"), Duration.ofHours(4));
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        assertTrue(run().ran());
        assertEquals(2, total("pride"), "the live line and the older archive: the archive was read");
    }

    /** An upgrade: the signs were already there when this process started, so the archives are not read again. */
    @Test
    void signsPresentAtStartStillMakeItAnUpgrade() throws Exception {
        Files.writeString(logs.resolve("latest.log"), errorLine(now.minusMinutes(5), "pride") + "\n");
        tailScan();
        RotatedModLogCatchUp.noteStart(store, state);
        tailScan();
        gz(logs.resolve("2026-11-19-1.log.gz"), errorLine(now.minusHours(5), "pride"));
        age(logs.resolve("2026-11-19-1.log.gz"), Duration.ofHours(4));
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        run();
        assertEquals(1, total("pride"), "the archives were recorded, not read");
    }

    /** Non-tail writers (discovery report, CLI, lag and spike writers) set the activity scan time. */
    @Test
    void anActivityScanTimeWithAReportEventAloneIsNotASignThatTheTailRan() throws Exception {
        store.save(sv -> {
            JsonObject activity = new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, "2026-11-20T10:00:00");
            JsonArray events = new JsonArray();
            JsonObject event = new JsonObject();
            event.addProperty(OpsCacheSchema.EVENT_SOURCE, "report");
            events.add(event);
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, events);
            sv.document().add(OpsCacheSchema.ACTIVITY, activity);
        });
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        assertTrue(run().ran());
        assertEquals(1, total("pride"), "a fresh install: the archive was read");
    }
    @Test
    void freshInstallWithNoTailCursorReadsTheRotatedFiles() throws Exception {
        gz(logs.resolve("2026-11-20-1.log.gz"), errorLine(now.minusHours(2), "pride"),
                errorLine(now.minusHours(2), "pride"));
        age(logs.resolve("2026-11-20-1.log.gz"), Duration.ofHours(3));
        gz(logs.resolve("2026-11-21-1.log.gz"), errorLine(now.minusHours(1), "pride"));
        assertTrue(run().ran());
        assertEquals(3, total("pride"), "no tail cursor: a fresh install reads every file in the window");
    }

    @Test
    void newestRotationIsReadFullyWhenTheTailNeverReadLatest() throws Exception {
        gz(logs.resolve("2026-11-21-1.log.gz"), errorLine(now.minusMinutes(5), "pride"),
                errorLine(now.minusMinutes(4), "pride"));
        assertTrue(run().ran());
        assertEquals(2, total("pride"));
    }

    @Test
    void newestRotationIsTreatedAsReadWhenTheCursorCannotTell() throws Exception {
        Files.writeString(logs.resolve("latest.log"), errorLine(now.minusMinutes(30), "pride") + "\n");
        tailScan();
        assertEquals(1, total("pride"));
        run(); // the record exists from here on, so the archive below is not an upgrade
        gz(logs.resolve("2026-11-21-1.log.gz"), errorLine(now.minusMinutes(5), "pride"));
        run();
        assertEquals(1, total("pride"), "latest.log did not rotate: nothing guessed, nothing counted twice");
        assertFalse(run().ran());
    }

    @Test
    void aLaterLookbackRaiseReadsTheNewlyInWindowFilesOnly() throws Exception {
        gz(logs.resolve("recent.log.gz"), errorLine(now.minusHours(2), "pride"));
        gz(logs.resolve("older.log.gz"), errorLine(now.minusHours(30), "pride"));
        age(logs.resolve("older.log.gz"), Duration.ofHours(30));
        age(logs.resolve("recent.log.gz"), Duration.ofHours(2));
        run();
        assertEquals(1, total("pride"), "24 hours: only the recent file");
        RotatedModLogCatchUp.Result r = RotatedModLogCatchUp.catchUp(store, state, server.toString(), 48, 5, LIMITS);
        assertTrue(r.ran());
        assertEquals(1, r.files(), "only the newly in-window file");
        assertEquals(2, total("pride"));
    }

    @Test
    void aFileThatLeftTheWindowLeavesTheRecord() throws Exception {
        gz(logs.resolve("a.log.gz"), errorLine(now.minusHours(2), "pride"));
        run();
        Files.delete(logs.resolve("a.log.gz"));
        run();
        JsonObject files = StateStores.at(state).read().getAsJsonObject(RotatedModLogCatchUp.STATE_KEY)
                .getAsJsonObject("files");
        assertEquals(0, files.size());
    }

    @Test
    void noLogsFolderIsQuiet() throws Exception {
        Files.delete(logs);
        assertEquals(0, run().files());
        assertEquals(0, total("pride"));
    }

    // MN1 task 6, fix round 1: the catch-up reads a client-class line's mod from the installed set and the next frame.
    @Test
    void clientLineInARotatedFileNamesTheInstalledMod() throws Exception {
        dev.mcstatus.watchtower.core.collect.mods.InstalledModIds.clearForTests();
        Path mods = Files.createDirectories(server.resolve("mods"));
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(mods.resolve("examplemod-1.0.jar")))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(("[[mods]]\nmodId=\"examplemod\"\nversion=\"1.0\"\n").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        String client = "[" + now.minusHours(2).format(LOG_TS) + "] [main/ERROR]: Attempted to load class "
                + "net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER";
        gz(logs.resolve("2026-11-20-1.log.gz"), client,
                "	at net.neoforged.fml.loading.Something.load(Something.java:1)",
                "	at com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        run();
        assertEquals(1, total("examplemod"));
        assertEquals(0, total("client_noise"));
    }
}
