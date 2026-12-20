package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R51 T4 (D12): storage threads are made by the factory the handle was given, so the owner can name and count them. */
class StorageThreadFactoryTest {

    @TempDir
    Path dir;

    /** Records every thread it makes, and still makes real daemon threads. */
    private static final class Recording implements ThreadFactory {
        final List<Thread> made = new CopyOnWriteArrayList<>();

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r);
            t.setDaemon(true);
            made.add(t);
            return t;
        }

        boolean madeNamed(String name) {
            return made.stream().anyMatch(t -> name.equals(t.getName()));
        }
    }

    @Test
    void writerAndWatchdogComeFromTheFactory() throws Exception {
        Recording threads = new Recording();
        Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver, threads);
        try {
            writer.start();
            assertTrue(threads.madeNamed("watchtower-storage-writer"), "writer thread names: " + threads.made);
            assertTrue(threads.madeNamed("watchtower-storage-watchdog"), "watchdog thread names: " + threads.made);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** m7: the factory makes the beater thread, and the thread still carries its own name. */
    @Test
    void lockBeaterComesFromTheFactoryUnderItsOwnName() throws Exception {
        Recording threads = new Recording();
        SqliteLockFile.Attempt attempt = SqliteLockFile.acquire(dir.resolve("db.lock"), threads);
        try {
            assertTrue(threads.madeNamed("watchtower-storage-lock"), "beater thread names: " + threads.made);
        } finally {
            if (attempt.lock() != null) {
                attempt.lock().close();
            }
        }
    }

    @Test
    void quickCheckCapTimerComesFromTheFactory() throws Exception {
        Recording threads = new Recording();
        SqliteOpenRequest req = SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
        StorageOpenResult res = SqliteEngine.open(req, threads);
        try {
            assertTrue(res.isOpen(), String.valueOf(res.message()));
            assertTrue(threads.madeNamed("watchtower-quick-check-cap"), "engine thread names: " + threads.made);
        } finally {
            if (res.engine() != null) {
                res.engine().close();
            }
        }
    }
}
