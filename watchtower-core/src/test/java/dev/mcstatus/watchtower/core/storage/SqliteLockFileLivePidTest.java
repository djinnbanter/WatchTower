package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T3b m1: "held" is decided by a live other PID in the lock file, not only by English Windows text. */
class SqliteLockFileLivePidTest {

    @TempDir
    Path dir;

    private Path lockPath() {
        return dir.resolve("watchtower.db.lock");
    }

    private void writeLine(long pid, long beat) throws IOException {
        Files.writeString(lockPath(), "pid=" + pid + " boot=abcd beat=" + beat);
    }

    private static IOException odd() {
        return new IOException("Der Prozess kann nicht auf die Datei zugreifen");
    }

    @Test
    void unknownMessageWithLiveOtherPidIsHeld() throws Exception {
        ProcessHandle other = ProcessHandle.current().parent().orElse(null);
        Assumptions.assumeTrue(other != null && other.isAlive());
        writeLine(other.pid(), System.currentTimeMillis());
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(odd(), lockPath());
        assertNull(a.lock());
        assertNull(a.error(), "held, not a broken file");
        assertEquals(other.pid(), a.holderPid());
    }

    @Test
    void englishMessageStillCounts() throws Exception {
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(
                new IOException("The process cannot access the file because another process has locked a portion"
                        + " of the file"),
                lockPath());
        assertNull(a.error());
        assertEquals(SqliteLockFile.UNKNOWN_PID, a.holderPid());
    }

    @Test
    void ownPidIsNotHeld() throws Exception {
        writeLine(ProcessHandle.current().pid(), System.currentTimeMillis());
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(odd(), lockPath());
        assertNull(a.lock(), "a line naming this JVM does not make another holder");
        assertEquals(-1L, a.holderPid());
        assertEquals(odd().getMessage(), a.error());
    }

    /** m2: an old line is not proof; a live PID with a beat from a minute ago is not named as a holder. */
    @Test
    void staleLineWithLiveOtherPidIsNotHeld() throws Exception {
        ProcessHandle other = ProcessHandle.current().parent().orElse(null);
        Assumptions.assumeTrue(other != null && other.isAlive());
        writeLine(other.pid(), System.currentTimeMillis() - 60_000L);
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(odd(), lockPath());
        assertNull(a.lock());
        assertNotNull(a.error(), "a stale line does not name a holder");
    }

    @Test
    void deadPidIsNotHeld() throws Exception {
        writeLine(Integer.MAX_VALUE - 7L, System.currentTimeMillis());
        assertFalse(ProcessHandle.of(Integer.MAX_VALUE - 7L).isPresent());
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(odd(), lockPath());
        assertNotNull(a.error());
    }

    @Test
    void closedHoldersLineIsNotHeld() throws Exception {
        ProcessHandle other = ProcessHandle.current().parent().orElse(null);
        Assumptions.assumeTrue(other != null && other.isAlive());
        writeLine(other.pid(), 0);
        SqliteLockFile.Attempt a = SqliteLockFile.classifyOpenFailure(odd(), lockPath());
        assertNull(a.lock());
        assertEquals(-1L, a.holderPid());
        assertEquals(odd().getMessage(), a.error());
    }

    @Test
    void freshBeatFromLiveOtherPidRefusesAtOnce() throws Exception {
        ProcessHandle other = ProcessHandle.current().parent().orElse(null);
        Assumptions.assumeTrue(other != null && other.isAlive());
        writeLine(other.pid(), System.currentTimeMillis());
        long t0 = System.nanoTime();
        SqliteLockFile.Attempt a = SqliteLockFile.acquire(lockPath(), null);
        assertTrue((System.nanoTime() - t0) / 1_000_000L < 1_500L);
        assertNull(a.lock());
        assertEquals(other.pid(), a.holderPid());
    }
}
