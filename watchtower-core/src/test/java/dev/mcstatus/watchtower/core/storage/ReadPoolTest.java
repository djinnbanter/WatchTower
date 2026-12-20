package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R51 T4: the read pool hands out read-only connections and never waits forever. */
class ReadPoolTest {

    @TempDir
    Path dir;

    private String prepareDb(Driver driver) throws Exception {
        Path file = dir.resolve("pool.db");
        try (Connection c = SqliteTestSupport.openFile(file); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (x INTEGER)");
        }
        return "jdbc:sqlite:" + file.toAbsolutePath();
    }

    @Test
    void queryOnly() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        SqliteReadPool pool = new SqliteReadPool(prepareDb(driver), driver);
        try {
            Connection c = pool.borrow();
            try (Statement s = c.createStatement()) {
                try (ResultSet rs = s.executeQuery("PRAGMA query_only")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1), "a pooled connection must be query_only");
                }
                assertThrows(SQLException.class, () -> s.execute("INSERT INTO t(x) VALUES (1)"));
            } finally {
                pool.release(c);
            }
        } finally {
            pool.close();
        }
    }

    @Test
    void borrowTimesOut() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        SqliteReadPool pool = new SqliteReadPool(prepareDb(driver), driver, 300);
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                held.add(pool.borrow());
            }
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            long[] tookMs = new long[1];
            Thread t = new Thread(() -> {
                long start = System.nanoTime();
                try {
                    pool.borrow();
                } catch (Throwable e) {
                    thrown.set(e);
                }
                tookMs[0] = (System.nanoTime() - start) / 1_000_000;
            }, "borrower");
            t.start();
            t.join(5_000);
            assertTrue(!t.isAlive(), "borrow must give up instead of waiting for ever");
            assertTrue(thrown.get() instanceof IllegalStateException, "got " + thrown.get());
            assertTrue(tookMs[0] < 3_000, "gave up after " + tookMs[0] + " ms");
        } finally {
            held.forEach(pool::release);
            pool.close();
        }
    }

    /** m9: an async rollup read must not park the writer thread while HTTP readers hold every connection. */
    @Test
    void asyncRollupReadDoesNotStallTheWriterWhenThePoolIsBusy() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        List<Connection> held = StorageTestHooks.holdReadConnections(writer, 4);
        try {
            writer.readRollupsAsync(0, Long.MAX_VALUE / 2, rows -> { });
            long start = System.nanoTime();
            writer.submitJob(() -> null).await(10_000, 10_000);
            long tookMs = (System.nanoTime() - start) / 1_000_000;
            assertTrue(tookMs < 2_000, "the writer was held up for " + tookMs + " ms by a busy read pool");
        } finally {
            StorageTestHooks.releaseReadConnections(writer, held);
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void borrowDuringCloseFails() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        SqliteReadPool pool = new SqliteReadPool(prepareDb(driver), driver, 30_000);
        List<Connection> held = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            held.add(pool.borrow());
        }
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread t = new Thread(() -> {
            waiting.countDown();
            try {
                pool.borrow();
            } catch (Throwable e) {
                thrown.set(e);
            }
        }, "borrower");
        t.start();
        assertTrue(waiting.await(2, TimeUnit.SECONDS));
        Thread.sleep(100);
        pool.close();
        t.join(3_000);
        assertTrue(!t.isAlive(), "a close must wake a waiting borrower");
        assertTrue(thrown.get() instanceof IllegalStateException, "got " + thrown.get());
        assertThrows(IllegalStateException.class, pool::borrow);
        for (Connection c : held) {
            pool.release(c);
        }
    }
}
