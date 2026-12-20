package dev.mcstatus.watchtower.core.storage;

import java.sql.SQLException;
import java.util.function.LongSupplier;

/**
 * The one door tests use to reach storage controls that production code must not offer. It lives in a
 * test-only source set, so none of these names ship in the mod jar.
 */
public final class StorageTestHooks {

    private StorageTestHooks() {}

    // ---- writer ----

    public static void closeWriter(SqliteWriter w) throws SQLException, InterruptedException {
        w.closeAndWait();
    }

    public static void flush(SqliteWriter w) {
        w.flushNow();
    }

    public static void pause(SqliteWriter w) {
        w.pauseJobs();
    }

    public static void resume(SqliteWriter w) {
        w.resumeJobs();
    }

    public static void wake(SqliteWriter w) {
        w.wake();
    }

    public static void fail(SqliteWriter w, Throwable t) {
        w.injectFailure(t);
    }

    public static void failNextWrite(SqliteWriter w) {
        w.failNextWrite();
    }

    public static void throwOnceInWriteBatch(SqliteWriter w) {
        w.throwOnceInWriteBatch();
    }

    public static void throwOnceInWriteRollups(SqliteWriter w) {
        w.throwOnceInWriteRollups();
    }

    public static void throwOnceInWriteRollups(SqliteWriter w, Throwable t) {
        w.throwOnceInWriteRollups(t);
    }

    public static void throwOnRollupRow(SqliteWriter w, int index) {
        w.throwOnRollupRow(index);
    }

    public static void setClock(SqliteWriter w, LongSupplier epochSec) {
        w.useClock(epochSec);
    }

    public static void thin(SqliteWriter w, long nowSec, int rawHours, int retentionHours, int rollupRetentionDays) {
        w.thinNow(nowSec, rawHours, retentionHours, rollupRetentionDays);
    }

    public static void setThinChunkObserver(SqliteWriter w, java.util.function.IntConsumer observer) {
        w.thinChunkObserver = observer;
    }

    public static void setThinFault(SqliteWriter w, java.util.function.BooleanSupplier fault) {
        w.thinFault = fault;
    }

    public static long busyAgeMs(SqliteWriter w) {
        return w.busyAgeMs();
    }

    public static void armPauseAfterBatchDrain(SqliteWriter w) {
        w.armPauseAfterBatchDrain();
    }

    public static void awaitBatchDrained(SqliteWriter w) throws InterruptedException {
        w.awaitBatchDrained();
    }

    public static void resumeBatchWrite(SqliteWriter w) {
        w.resumeBatchWrite();
    }

    public static boolean finishWithin(SqliteWriter w, long timeoutMs) {
        return w.finishWithin(timeoutMs);
    }

    public static boolean writerThreadAlive(SqliteWriter w) {
        return w.writerThreadAlive();
    }

    public static void setHungLimitMs(SqliteWriter w, long ms) {
        w.setHungLimitMs(ms);
    }

    public static void setWatchdogPeriodMs(SqliteWriter w, long ms) {
        w.setWatchdogPeriodMs(ms);
    }

    public static void setRollupQueueCap(SqliteWriter w, int cap) {
        w.setRollupQueueCap(cap);
    }

    // ---- engine ----

    public static StorageOpenResult openWithEndlessCheck(SqliteOpenRequest r) {
        return SqliteEngine.openWithEndlessCheck(r);
    }

    public static int releaseCalls(SqliteEngine e) {
        return e.releaseCalls();
    }

    public static boolean connectionClosed(SqliteEngine e) {
        return e.connectionClosed();
    }

    public static void abandon(SqliteEngine e) {
        e.abandon();
    }

    // ---- backup and health ----

    /** Takes {@code n} connections from the writer's read pool and keeps them, as busy HTTP readers would. */
    public static java.util.List<java.sql.Connection> holdReadConnections(SqliteWriter w, int n) {
        java.util.List<java.sql.Connection> held = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            held.add(w.readPool().borrow());
        }
        return held;
    }

    public static void releaseReadConnections(SqliteWriter w, java.util.List<java.sql.Connection> held) {
        held.forEach(w.readPool()::release);
    }

    public static void resetBackupState() {
        SqliteBackup.resetState();
    }

    public static void resetHealth(StorageHealth h) {
        h.resetCounters();
    }

    /**
     * A {@link StorageJobs} that runs on its own daemon threads, for tests with no Jobs registry. {@code cancel}
     * interrupts a run in progress, as a Jobs stop does.
     */
    public static StorageJobs threadJobs() {
        return new StorageJobs() {
            @Override
            public Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task) {
                java.util.concurrent.ScheduledExecutorService ex =
                        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> daemon(name, r));
                java.util.concurrent.ScheduledFuture<?> f = ex.scheduleWithFixedDelay(() -> {
                    try {
                        task.run();
                    } catch (RuntimeException ignored) {
                        // a failed run does not end the schedule
                    }
                }, initialDelayMs, periodMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                return new Handle() {
                    @Override
                    public void cancel() {
                        f.cancel(true);
                        ex.shutdownNow();
                    }

                    @Override
                    public boolean awaitDone(long waitMs) {
                        try {
                            return ex.awaitTermination(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                };
            }

            @Override
            public Handle once(String name, Runnable task) {
                Thread t = daemon(name, task);
                t.start();
                return new Handle() {
                    @Override
                    public void cancel() {
                        t.interrupt();
                    }

                    @Override
                    public boolean awaitDone(long waitMs) {
                        try {
                            t.join(waitMs);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return !t.isAlive();
                    }
                };
            }

            private Thread daemon(String name, Runnable r) {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            }
        };
    }
}
