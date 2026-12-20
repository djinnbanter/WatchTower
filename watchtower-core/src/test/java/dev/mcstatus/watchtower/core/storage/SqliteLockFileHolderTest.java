package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D-70: a held lock refuses at once and names the holder's PID. */
class SqliteLockFileHolderTest {

    private static final long FOREIGN_PID = TestPids.deadPid();

    private static final SqliteLockFile.Timing T = new SqliteLockFile.Timing(5_000, 400, 300, 25);

    private static final class FakeTime implements SqliteLockFile.Clock, SqliteLockFile.Pause {
        long now = System.currentTimeMillis();
        int pauses;
        java.util.function.Consumer<FakeTime> onPause;

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public void sleepMs(long ms) {
            if (onPause != null) {
                onPause.accept(this);
            }
            now += ms;
            pauses++;
        }
    }

    @Test
    void heldOsLockReturnsHolderPidWithoutWaiting(@TempDir Path dir) {
        Path lock = dir.resolve("l");
        SqliteLockFile held = SqliteLockFile.tryAcquire(lock, T);
        assertNotNull(held);
        try {
            FakeTime fake = new FakeTime();
            SqliteLockFile.Attempt second = SqliteLockFile.acquire(lock, T, fake, fake, null);
            assertFalse(second.acquired());
            assertNull(second.lock());
            assertEquals(ProcessHandle.current().pid(), second.holderPid());
            assertEquals(0, fake.pauses, "an OS-held lock never waits");
        } finally {
            held.close();
        }
    }

    @Test
    void unreadableLineGivesUnknownPid(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        SqliteLockFile held = SqliteLockFile.tryAcquire(lock, T);
        assertNotNull(held);
        try {
            Files.writeString(lock, "not a heartbeat line");
            SqliteLockFile.Attempt second = SqliteLockFile.acquire(lock, T, System::currentTimeMillis,
                    Thread::sleep, null);
            assertFalse(second.acquired());
            assertEquals(SqliteLockFile.UNKNOWN_PID, second.holderPid());
        } finally {
            held.close();
        }
    }

    private static SqliteLockFile.Attempt secondOpenWithLineOnDisk(Path lock, String line) throws Exception {
        SqliteLockFile held = SqliteLockFile.tryAcquire(lock, T);
        assertNotNull(held);
        try {
            Files.writeString(lock, line);
            return SqliteLockFile.acquire(lock, T, System::currentTimeMillis, Thread::sleep, null);
        } finally {
            held.close();
        }
    }

    @Test
    void emptyLineGivesUnknownPid(@TempDir Path dir) throws Exception {
        SqliteLockFile.Attempt a = secondOpenWithLineOnDisk(dir.resolve("l"), "");
        assertFalse(a.acquired());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void negativePidGivesUnknownPid(@TempDir Path dir) throws Exception {
        SqliteLockFile.Attempt a = secondOpenWithLineOnDisk(dir.resolve("l"), "pid=-5 boot=00000000deadbeef beat=123");
        assertFalse(a.acquired());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void zeroPidGivesUnknownPid(@TempDir Path dir) throws Exception {
        SqliteLockFile.Attempt a = secondOpenWithLineOnDisk(dir.resolve("l"), "pid=0 boot=00000000deadbeef beat=123");
        assertFalse(a.acquired());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void leftoverLineWithBeatZeroIsNotNamed(@TempDir Path dir) throws Exception {
        // a closed or crashed holder leaves beat=0; its PID may now belong to an unrelated process
        SqliteLockFile.Attempt a = secondOpenWithLineOnDisk(dir.resolve("l"), "pid=" + FOREIGN_PID + " boot=00000000deadbeef beat=0");
        assertFalse(a.acquired());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void aFileErrorIsNotReportedAsHeld(@TempDir Path dir) throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "a file, not a folder");
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(blocker.resolve("l"), null);
        assertFalse(a.acquired());
        assertNotNull(a.error());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void aFolderWhereTheLockFileShouldBeIsAFileError(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        Files.createDirectory(lock);
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(lock, null);
        assertFalse(a.acquired());
        assertNotNull(a.error());
    }

    @Test
    void windowsSharingViolationCountsAsHeldButPermissionDeniedDoesNot() {
        assertTrue(SqliteLockFile.isHeldByOther(new java.nio.file.FileSystemException("l", null,
                "The process cannot access the file because it is being used by another process")));
        assertTrue(SqliteLockFile.isHeldByOther(new java.io.IOException(
                "The process cannot access the file because another process has locked a portion of the file")));
        assertFalse(SqliteLockFile.isHeldByOther(new java.nio.file.AccessDeniedException("l")));
        assertFalse(SqliteLockFile.isHeldByOther(new java.io.IOException("There is not enough space on the disk")));
    }

    @Test
    void freshForeignBeatStillWaitsThenNamesThatPid(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", fake.now - 10).format());
        // a live holder keeps beating while we wait
        fake.onPause = f -> {
            try {
                Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", f.now).format());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(lock, T, fake, fake, null);
        assertFalse(a.acquired());
        assertEquals(FOREIGN_PID, a.holderPid());
        assertTrue(fake.pauses > 0, "the Linux fresh-beat case still waits");
    }

    @Test
    void aFreshBeatThatNeverChangesIsTakenAfterTheWait(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", fake.now - 10).format());
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(lock, T, fake, fake, null);
        assertTrue(a.acquired());
        a.lock().close();
        assertTrue(fake.pauses > 0);
    }

    @Test
    void staleForeignBeatIsTakenAndSuccessHasNoPid(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", fake.now - 5_000).format());
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(lock, T, fake, fake, null);
        assertTrue(a.acquired());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
        a.lock().close();
        assertEquals(0, fake.pauses);
    }

    @Test
    void beaterThreadComesFromTheGivenFactory(@TempDir Path dir) {
        AtomicInteger made = new AtomicInteger();
        ThreadFactory counting = r -> {
            made.incrementAndGet();
            Thread t = new Thread(r, "test-lock-beater");
            t.setDaemon(true);
            return t;
        };
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(dir.resolve("l"), T, System::currentTimeMillis,
                Thread::sleep, counting);
        assertTrue(a.acquired());
        a.lock().close();
        assertEquals(1, made.get());
    }
}
