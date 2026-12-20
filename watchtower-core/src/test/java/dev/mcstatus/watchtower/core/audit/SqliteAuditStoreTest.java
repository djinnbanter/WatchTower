package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteAuditStoreTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;
    private final List<SqliteAuditStore> opened = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
    }

    @AfterEach
    void tearDown() throws Exception {
        for (SqliteAuditStore store : opened) {
            store.close();
        }
        if (fixture != null) {
            fixture.close();
        }
    }

    private SqliteAuditStore open(long retryIntervalMs) throws Exception {
        SqliteAuditStore store = SqliteAuditStore.open(fixture.writer(), retryIntervalMs, dev.mcstatus.watchtower.core.storage.StorageTestHooks.threadJobs());
        opened.add(store);
        return store;
    }

    private static AuditEvent event(String detail) {
        return AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER, "POST /api/crashes/scan", detail,
                "10.0.0.4", "ok");
    }

    @Test
    void appendWhileWriterBlockedReturnsAndSavesInOrder() throws Exception {
        SqliteAuditStore store = open(60_000);
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.writer().submitJob(() -> {
            blocked.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        try {
            long start = System.nanoTime();
            for (int i = 0; i < 10; i++) {
                store.append(event("n=" + i));
            }
            long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(tookMs < 50, "ten appends took " + tookMs + " ms");

            List<AuditEvent> shown = store.recent(0);
            assertEquals(10, shown.size());
            for (int i = 0; i < 10; i++) {
                assertEquals("n=" + (9 - i), shown.get(i).detail());
            }
            assertEquals(0, rowCount());
        } finally {
            release.countDown();
        }
        awaitTrue(() -> store.pendingCountForTest() == 0);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            expected.add("n=" + i);
        }
        assertEquals(expected, detailsInIdOrder());
    }

    @Test
    void failedCommitKeepsEntriesAndRetries() throws Exception {
        SqliteAuditStore store = open(50);
        AtomicInteger drains = new AtomicInteger();
        store.setBeforeDrainForTest(() -> {
            if (drains.incrementAndGet() == 1) {
                throw new java.sql.SQLException("disk I/O error");
            }
        });
        store.append(event("a"));
        store.append(event("b"));
        store.append(event("c"));
        assertEquals(3, store.recent(0).size());

        awaitTrue(() -> store.pendingCountForTest() == 0);
        assertTrue(drains.get() >= 2, "the failed drain was retried");
        assertEquals(List.of("a", "b", "c"), detailsInIdOrder());
        assertEquals(List.of("c", "b", "a"), store.recent(0).stream().map(AuditEvent::detail).toList());

        Thread.sleep(200);
        assertEquals(3, rowCount());
    }

    @Test
    void retryRunsWithoutAnotherAppend() throws Exception {
        SqliteAuditStore store = open(50);
        AtomicInteger drains = new AtomicInteger();
        store.setBeforeDrainForTest(() -> {
            if (drains.incrementAndGet() <= 2) {
                throw new java.sql.SQLException("database is locked");
            }
        });
        store.append(event("only"));

        awaitTrue(() -> store.pendingCountForTest() == 0);
        assertEquals(List.of("only"), detailsInIdOrder());
    }

    @Test
    void failuresWarnAtMostOnceAMinute() throws Exception {
        SqliteAuditStore store = open(20);
        AtomicInteger drains = new AtomicInteger();
        store.setBeforeDrainForTest(() -> {
            drains.incrementAndGet();
            throw new java.sql.SQLException("disk I/O error");
        });
        List<String> warnings = captureWarnings(() -> {
            store.append(event("x"));
            awaitTrue(() -> drains.get() >= 5);
        });
        assertEquals(1, warnings.size(), warnings.toString());
        assertEquals(1, store.pendingCountForTest());
    }

    @Test
    void capAppliesInTransaction() throws Exception {
        String staleAt = Instant.now().minus(91, ChronoUnit.DAYS).toString();
        fixture.writer().submitJob(() -> {
            try (PreparedStatement ps = fixture.writer().connectionOnWriter().prepareStatement(
                    "INSERT INTO audit_log(at, event, payload) VALUES (?, 'login_ok', '{}')")) {
                ps.setString(1, staleAt);
                ps.executeUpdate();
            }
            return null;
        }).await(10_000, 10_000);
        assertEquals(1, rowCount());

        SqliteAuditStore store = open(60_000);
        for (int i = 0; i < AuditLog.MAX_ENTRIES + 5; i++) {
            store.append(event("n=" + i));
        }
        awaitTrue(() -> store.pendingCountForTest() == 0);

        assertEquals(AuditLog.MAX_ENTRIES, rowCount());
        List<String> details = detailsInIdOrder();
        assertEquals("n=5", details.get(0));
        assertEquals("n=" + (AuditLog.MAX_ENTRIES + 4), details.get(details.size() - 1));
        try (Connection c = fixture.readConnection();
                PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM audit_log WHERE at = ?")) {
            ps.setString(1, staleAt);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
        assertEquals(AuditLog.MAX_ENTRIES, store.recent(0).size());
        assertEquals("n=" + (AuditLog.MAX_ENTRIES + 4), store.recent(1).get(0).detail());
    }

    @Test
    void stopDrainSavesWhatItCanAndLogsCount() throws Exception {
        SqliteAuditStore saved = open(60_000);
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.writer().submitJob(() -> {
            blocked.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        saved.append(event("kept-1"));
        saved.append(event("kept-2"));
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            release.countDown();
        });
        releaser.start();
        List<String> quiet = captureWarnings(saved::close);
        releaser.join(5_000);
        assertEquals(List.of(), quiet);
        assertEquals(List.of("kept-1", "kept-2"), detailsInIdOrder());

        SqliteAuditStore failing = open(60_000);
        failing.setBeforeDrainForTest(() -> {
            throw new java.sql.SQLException("disk I/O error");
        });
        failing.append(event("lost-1"));
        failing.append(event("lost-2"));
        failing.append(event("lost-3"));
        List<String> warnings = captureWarnings(failing::close);
        assertTrue(warnings.contains("3 audit entries could not be saved before stop."), warnings.toString());
        assertEquals(2, rowCount());
    }

    @Test
    void uncleanCloseWordsTheCountAsMaybe() throws Exception {
        SqliteAuditStore failing = open(60_000);
        failing.setBeforeDrainForTest(() -> {
            throw new java.sql.SQLException("disk I/O error");
        });
        failing.append(event("maybe-1"));
        List<String> warnings = captureWarnings(() -> failing.close(false));
        assertTrue(warnings.contains("1 audit entries may not have been saved before stop."), warnings.toString());
        assertFalse(warnings.contains("1 audit entries could not be saved before stop."), warnings.toString());
    }

    @Test
    void payloadEqualsAuditLogLine() throws Exception {
        AuditEvent full = AuditEvent.of("settings_changed", "ella", "acc_1", AccountRole.OWNER, "tps_warn",
                "19.5 -> 18.5 \"quoted\" <b>", "10.0.0.4", "ok");
        AuditEvent sparse = new AuditEvent(Instant.now().toString(), "login_failed", "unknown", null, null, null,
                null, "10.0.0.9", "denied");
        Path file = dir.resolve("audit-log.jsonl");
        AuditLog.append(file, full);
        AuditLog.append(file, sparse);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());

        SqliteAuditStore store = open(60_000);
        store.append(full);
        store.append(sparse);
        awaitTrue(() -> store.pendingCountForTest() == 0);

        List<AuditEvent> events = List.of(full, sparse);
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT at, event, actor, actor_id, role, target, detail, ip, result,"
                        + " payload FROM audit_log ORDER BY id")) {
            for (int i = 0; i < 2; i++) {
                assertTrue(rs.next());
                AuditEvent e = events.get(i);
                assertEquals(e.at(), rs.getString("at"));
                assertEquals(e.event(), rs.getString("event"));
                assertEquals(e.actor(), rs.getString("actor"));
                assertEquals(e.actorId(), rs.getString("actor_id"));
                assertEquals(e.role(), rs.getString("role"));
                assertEquals(e.target(), rs.getString("target"));
                assertEquals(e.detail(), rs.getString("detail"));
                assertEquals(e.ip(), rs.getString("ip"));
                assertEquals(e.result(), rs.getString("result"));
                assertEquals(lines.get(i), rs.getString("payload"));
            }
            assertFalse(rs.next());
        }
    }

    @Test
    void reopenLoadsSavedRowsNewestFirst() throws Exception {
        SqliteAuditStore first = open(60_000);
        first.append(event("one"));
        first.append(event("two"));
        first.close();

        SqliteAuditStore second = open(60_000);
        assertEquals(List.of("two", "one"), second.recent(0).stream().map(AuditEvent::detail).toList());
        assertEquals(List.of("two"), second.recent(1).stream().map(AuditEvent::detail).toList());
    }

    @Test
    void concurrentAppendsLandInTheOrderRecentShows() throws Exception {
        SqliteAuditStore store = open(60_000);
        int threads = 4;
        int each = 250;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> started = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int id = t;
            Thread thread = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < each; i++) {
                        store.append(event("t" + id + "-" + i));
                    }
                } catch (InterruptedException | java.io.IOException e) {
                    return;
                }
            });
            thread.start();
            started.add(thread);
        }
        go.countDown();
        for (Thread thread : started) {
            thread.join(10_000);
        }
        awaitTrue(() -> store.pendingCountForTest() == 0);

        List<String> oldestFirst = new ArrayList<>(store.recent(0).stream().map(AuditEvent::detail).toList());
        java.util.Collections.reverse(oldestFirst);
        assertEquals(threads * each, oldestFirst.size());
        assertEquals(oldestFirst, detailsInIdOrder());
    }

    @Test
    void appendAfterCloseKeptInMemoryNoFile() throws Exception {
        SqliteAuditStore store = open(20);
        store.close();
        List<String> warnings = captureWarnings(() -> {
            assertDoesNotThrow(() -> store.append(event("late-1")));
            assertDoesNotThrow(() -> store.append(event("late-2")));
        });
        assertEquals(1, warnings.size(), warnings.toString());
        Thread.sleep(150);

        assertEquals(List.of("late-2", "late-1"), store.recent(0).stream().map(AuditEvent::detail).toList());
        assertEquals(0, rowCount());
        try (Stream<Path> files = Files.walk(dir)) {
            assertEquals(List.of(), files.filter(p -> p.getFileName().toString().startsWith("audit-log")).toList());
        }
    }

    @Test
    void beginStopQueuesTheLastDrainForTheWritersFinish() throws Exception {
        SqliteAuditStore store = open(60_000);
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.writer().submitJob(() -> {
            blocked.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        store.append(event("last-1"));
        store.append(event("last-2"));

        long start = System.nanoTime();
        store.beginStop();
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(tookMs < 50, "beginStop took " + tookMs + " ms");
        assertEquals(0, rowCount());

        release.countDown();
        assertTrue(fixture.writer().finish(10_000));
        List<String> warnings = captureWarnings(store::close);
        assertEquals(List.of(), warnings);
        assertEquals(List.of("last-1", "last-2"), detailsInIdOrder());
    }

    @Test
    void entriesTheWritersFinishCouldNotSaveAreCountedOnceAtClose() throws Exception {
        SqliteAuditStore store = open(60_000);
        store.setBeforeDrainForTest(() -> {
            throw new java.sql.SQLException("disk I/O error");
        });
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.writer().submitJob(() -> {
            blocked.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        store.append(event("lost-1"));
        store.append(event("lost-2"));
        store.beginStop();
        release.countDown();
        fixture.writer().finish(10_000);

        long start = System.nanoTime();
        List<String> warnings = captureWarnings(() -> {
            store.close();
            store.close();
        });
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(tookMs < 1_000, "close after the writer finished took " + tookMs + " ms");
        assertEquals(List.of("2 audit entries could not be saved before stop."), warnings);
        assertEquals(0, rowCount());
    }

    @Test
    void nullEventIgnored() throws Exception {
        SqliteAuditStore store = open(60_000);
        assertDoesNotThrow(() -> store.append(null));
        assertEquals(List.of(), store.recent(0));
        assertEquals(0, store.pendingCountForTest());
        Thread.sleep(50);
        assertEquals(0, rowCount());
    }

    @Test
    void eventWithoutNameIsIgnoredAsTheFileReadDropsIt() throws Exception {
        String at = Instant.now().toString();
        onWriter("INSERT INTO audit_log(at, event, payload) VALUES ('" + at + "', '', '{\"at\":\"" + at + "\"}')");
        onWriter("INSERT INTO audit_log(at, event, payload) VALUES ('" + at + "', 'login_ok',"
                + " '{\"at\":\"" + at + "\",\"event\":\"login_ok\"}')");

        SqliteAuditStore store = open(60_000);
        assertEquals(List.of("login_ok"), store.recent(0).stream().map(AuditEvent::event).toList());

        store.append(new AuditEvent(at, null, "ella", null, null, null, "nameless", null, "ok"));
        assertEquals(1, store.recent(0).size());
        assertEquals(0, store.pendingCountForTest());
        Thread.sleep(50);
        assertEquals(2, rowCount());
    }

    @Test
    void failureInsideTheTransactionRollsBackAndRetrySavesOnce() throws Exception {
        fixture.writer().submitJob(() -> {
            try (PreparedStatement ps = fixture.writer().connectionOnWriter().prepareStatement(
                    "INSERT INTO audit_log(at, event, detail, payload) VALUES (?, 'api_write', ?, '{}')")) {
                String now = Instant.now().toString();
                for (int i = 0; i < AuditLog.MAX_ENTRIES; i++) {
                    ps.setString(1, now);
                    ps.setString(2, "old-" + i);
                    ps.executeUpdate();
                }
            }
            return null;
        }).await(30_000, 30_000);
        onWriter("CREATE TRIGGER t BEFORE DELETE ON audit_log BEGIN SELECT RAISE(ABORT, 'x'); END");

        SqliteAuditStore store = open(50);
        AtomicInteger drains = new AtomicInteger();
        store.setBeforeDrainForTest(drains::incrementAndGet);
        store.append(event("new-1"));
        store.append(event("new-2"));
        awaitTrue(() -> drains.get() >= 2);

        assertEquals(2, store.pendingCountForTest());
        assertEquals(AuditLog.MAX_ENTRIES, rowCount());

        onWriter("DROP TRIGGER t");
        awaitTrue(() -> store.pendingCountForTest() == 0);
        assertEquals(AuditLog.MAX_ENTRIES, rowCount());
        assertEquals(1, countDetail("new-1"));
        assertEquals(1, countDetail("new-2"));
    }

    private void onWriter(String sql) throws Exception {
        fixture.writer().submitJob(() -> {
            try (Statement st = fixture.writer().connectionOnWriter().createStatement()) {
                st.execute(sql);
            }
            return null;
        }).await(10_000, 10_000);
    }

    private int countDetail(String detail) throws Exception {
        try (Connection c = fixture.readConnection();
                PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM audit_log WHERE detail = ?")) {
            ps.setString(1, detail);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private int rowCount() throws Exception {
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM audit_log")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private List<String> detailsInIdOrder() throws Exception {
        List<String> out = new ArrayList<>();
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT detail FROM audit_log ORDER BY id")) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met within 10 s");
            }
            Thread.sleep(10);
        }
    }

    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    private static List<String> captureWarnings(Body body) throws Exception {
        List<String> messages = java.util.Collections.synchronizedList(new ArrayList<>());
        Logger logger = Logger.getLogger(SqliteAuditStore.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    messages.add(new java.text.MessageFormat(r.getMessage()).format(r.getParameters()));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            body.run();
        } finally {
            logger.removeHandler(handler);
        }
        return new ArrayList<>(messages);
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        SqliteAuditStore store = open(60_000);
        store.append(event("first"));
        store.append(event("second"));
        InMemoryAuditStore copy = store.toMemory();
        assertEquals(store.recent(0), copy.recent(0));
        assertEquals(store.recent(1), copy.recent(1));
        assertEquals(2, copy.recent(0).size());
    }
}
