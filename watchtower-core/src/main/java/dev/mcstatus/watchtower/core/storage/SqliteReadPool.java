package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.util.ServerThread;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.ArrayDeque;
import java.util.Deque;

/** Up to four read connections for chart and rollup queries. */
public final class SqliteReadPool {

    private static final int CAP = 4;
    private static final int BUSY_TIMEOUT_MS = 5_000;

    private final Deque<Connection> idle = new ArrayDeque<>();
    private final Object lock = new Object();
    private final long borrowTimeoutMs;
    private boolean closed;

    public SqliteReadPool(String jdbcUrl, Driver driver) throws SQLException {
        this(jdbcUrl, driver, BUSY_TIMEOUT_MS);
    }

    SqliteReadPool(String jdbcUrl, Driver driver, long borrowTimeoutMs) throws SQLException {
        this.borrowTimeoutMs = borrowTimeoutMs;
        Properties props = new Properties();
        for (int i = 0; i < CAP; i++) {
            Connection c = driver.connect(jdbcUrl, props);
            if (c == null) {
                throw new SQLException("driver returned null for " + jdbcUrl);
            }
            try (Statement s = c.createStatement()) {
                s.execute("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MS);
                s.execute("PRAGMA query_only = ON");
            }
            idle.addLast(c);
        }
    }

    public Connection borrow() {
        if (ServerThread.isCurrent()) {
            throw new IllegalStateException("Server thread must not run storage SQL");
        }
        synchronized (lock) {
            if (closed) {
                throw new IllegalStateException("read pool is closed");
            }
            long deadline = System.nanoTime() + borrowTimeoutMs * 1_000_000L;
            while (idle.isEmpty()) {
                long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (leftMs <= 0) {
                    throw new IllegalStateException("no read connection free within " + borrowTimeoutMs + " ms");
                }
                try {
                    lock.wait(leftMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted waiting for a read connection", e);
                }
                if (closed) {
                    throw new IllegalStateException("read pool is closed");
                }
            }
            return idle.removeFirst();
        }
    }

    public void release(Connection connection) {
        synchronized (lock) {
            if (closed) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
                return;
            }
            idle.addLast(connection);
            lock.notifyAll();
        }
    }

    public void close() {
        synchronized (lock) {
            closed = true;
            for (Connection c : idle) {
                try {
                    c.close();
                } catch (SQLException ignored) {
                }
            }
            idle.clear();
            lock.notifyAll();
        }
    }
}
