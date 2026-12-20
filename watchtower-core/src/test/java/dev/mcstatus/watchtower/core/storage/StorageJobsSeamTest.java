package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.audit.SqliteAuditStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R51 T4d (D24): the daily backup, the one-off backup and the audit retry run as jobs handed in through
 * {@link StorageJobs}, not on threads of their own. A stop cancels them.
 */
class StorageJobsSeamTest {

    @TempDir
    Path dir;

    /** Records what was scheduled and never runs it on its own. */
    private static final class Recording implements StorageJobs {
        final List<String> repeats = new ArrayList<>();
        final List<String> onces = new ArrayList<>();
        final List<Runnable> onceTasks = new ArrayList<>();
        final AtomicInteger cancels = new AtomicInteger();
        final AtomicInteger waits = new AtomicInteger();

        private Handle handle() {
            return new Handle() {
                @Override
                public void cancel() {
                    cancels.incrementAndGet();
                }

                @Override
                public boolean awaitDone(long waitMs) {
                    waits.incrementAndGet();
                    return true;
                }
            };
        }

        @Override
        public Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task) {
            repeats.add(name);
            return handle();
        }

        @Override
        public Handle once(String name, Runnable task) {
            onces.add(name);
            onceTasks.add(task);
            return handle();
        }
    }

    @Test
    void dailyBackupIsOneJobAndStopCancelsIt() throws Exception {
        Recording jobs = new Recording();
        SqliteOpenRequest req = SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
        StorageOpenResult res = SqliteEngine.open(req);
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            SqliteWriter writer = new SqliteWriter(res.engine().connection(), res.engine().driver());
            writer.start();
            SqliteBackup backup = new SqliteBackup(res.engine(), writer, dir.resolve("backups"), () -> false, jobs);
            backup.start(1_000, 1_000);
            assertEquals(List.of("storage-backup"), jobs.repeats, "Jobs adds the watchtower- prefix itself");
            backup.cleanStopBackup();
            assertEquals(List.of("watchtower-storage-stop-backup"), jobs.onces, "the stop backup has its own thread name, not the daily job name");
            assertEquals(1, jobs.waits.get(), "the stop waits for the one-off run");
            backup.stop();
            assertEquals(1, jobs.cancels.get(), "stop cancels the daily job");
            StorageTestHooks.closeWriter(writer);
        } finally {
            res.engine().close();
        }
    }

    @Test
    void auditRetryIsAJobAndCloseCancelsIt() throws Exception {
        Recording jobs = new Recording();
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        try {
            SqliteAuditStore store = SqliteAuditStore.open(fixture.writer(), jobs);
            assertEquals(List.of("storage-audit-retry"), jobs.repeats);
            store.close();
            assertEquals(1, jobs.cancels.get());
        } finally {
            fixture.close();
        }
    }
}
