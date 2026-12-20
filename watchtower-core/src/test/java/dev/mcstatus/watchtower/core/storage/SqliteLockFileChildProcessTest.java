package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** I1: the real "another process holds the OS lock" branch, with a second JVM holding the lock. */
class SqliteLockFileChildProcessTest {

    /** Child JVM entry point: take the lock, then hold it until stdin closes or the parent kills us. */
    public static final class Holder {
        public static void main(String[] args) throws Exception {
            SqliteLockFile lock = SqliteLockFile.tryAcquire(Path.of(args[0]));
            if (lock == null) {
                System.exit(3);
            }
            System.in.read();
            lock.close();
        }
    }

    @Test
    void anotherProcessHoldingTheLockIsRefusedAtOnceAndNamed(@TempDir Path dir) throws Exception {
        Path lockPath = dir.resolve("l");
        String javaBin = ProcessHandle.current().info().command().orElse(null);
        assumeTrue(javaBin != null, "no java binary for a child JVM");
        Process child;
        try {
            child = new ProcessBuilder(List.of(javaBin, "-cp", System.getProperty("java.class.path"),
                    Holder.class.getName(), lockPath.toString()))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            assumeTrue(false, "child JVM could not start: " + e);
            return;
        }
        try {
            long childPid = child.pid();
            long giveUp = System.nanoTime() + 8_000_000_000L;
            while (!readsPid(lockPath, childPid)) {
                if (!child.isAlive()) {
                    fail("child JVM exited early with " + child.exitValue());
                }
                assertTrue(System.nanoTime() < giveUp, "child never wrote its lock line");
                Thread.sleep(50);
            }
            long start = System.nanoTime();
            SqliteLockFile.Attempt second = SqliteLockFile.acquire(lockPath, null);
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertFalse(second.acquired());
            assertNull(second.lock());
            assertNull(second.error(), "a held lock is not a file error");
            assertEquals(childPid, second.holderPid());
            assertTrue(ms < 3_000, "a held lock refuses at once, took " + ms + " ms");
        } finally {
            child.destroyForcibly();
            child.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static boolean readsPid(Path lockPath, long pid) {
        try {
            return Files.readString(lockPath).startsWith("pid=" + pid + " ");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
