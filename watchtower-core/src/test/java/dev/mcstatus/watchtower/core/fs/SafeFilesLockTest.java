package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeFilesLockTest {

    @TempDir
    Path temp;

    private void waitFor(Path ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.exists(ready)) {
            assertTrue(System.nanoTime() < end, "holder never took the lock");
            Thread.sleep(20);
        }
    }

    /** Another JVM holds the lock for 1.5 s; the write here waits, then lands. */
    @Test
    void lockWaitsThenWrites() throws Exception {
        Path target = temp.resolve("ops-cache.json");
        Path ready = temp.resolve("ready.flag");
        Process holder = LockHolderMain.spawn(List.of(), "hold", target.toString(), "1500", ready.toString());
        try {
            waitFor(ready);
            long t0 = System.nanoTime();
            try (SafeFiles.Lock lock = SafeFiles.lock(target, Duration.ofSeconds(20))) {
                long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                assertTrue(waitedMs >= 300, "waited for the other process, " + waitedMs + " ms");
                SafeFiles.writeString(target, "after-wait");
            }
        } finally {
            holder.destroyForcibly();
        }
        assertEquals("after-wait", Files.readString(target));
    }

    /** The other direction: a second JVM writes under the lock while this JVM holds it, and lands after release. */
    @Test
    void otherProcessWaitsForUs() throws Exception {
        Path target = temp.resolve("state.json");
        Process child;
        try (SafeFiles.Lock lock = SafeFiles.lock(target, Duration.ofSeconds(5))) {
            child = LockHolderMain.spawn(List.of(), "write", target.toString(), "child-wrote");
            Thread.sleep(2500);
            assertTrue(!Files.exists(target), "child is still waiting");
        }
        assertTrue(child.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, child.exitValue());
        assertEquals("child-wrote", Files.readString(target));
    }

    @Test
    void lockTimesOut() throws Exception {
        Path target = temp.resolve("rollups.json");
        try (SafeFiles.Lock first = SafeFiles.lock(target, Duration.ofSeconds(5))) {
            long t0 = System.nanoTime();
            IOException e = assertThrows(IOException.class, () -> SafeFiles.lock(target, Duration.ofMillis(300)));
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertTrue(ms >= 250 && ms < 5000, "waited about the asked time: " + ms);
            assertTrue(e.getMessage().contains(target.getFileName().toString()), e.getMessage());
        }
        // free again after close
        try (SafeFiles.Lock again = SafeFiles.lock(target, Duration.ofMillis(300))) {
            assertTrue(Files.exists(temp), "second lock taken after the first closed");
        }
    }

    /**
     * I1: a second thread that times out must not drop the first thread's lock for other processes (on Linux,
     * closing any channel on the file drops the JVM's fcntl locks). Only a Linux run can show red.
     */
    @Test
    void timedOutSecondCallerKeepsTheFirstLock() throws Exception {
        Path target = temp.resolve("keep.json");
        try (SafeFiles.Lock first = SafeFiles.lock(target, Duration.ofSeconds(5))) {
            java.util.concurrent.CompletableFuture<Throwable> other =
                    java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        try (SafeFiles.Lock never = SafeFiles.lock(target, Duration.ofMillis(300))) {
                            return null;
                        } catch (Throwable t) {
                            return t;
                        }
                    });
            assertTrue(other.get(30, TimeUnit.SECONDS) instanceof IOException, "second thread timed out");
            Process child = LockHolderMain.spawn(List.of(), "trylock", target.toString(), "400");
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(3, child.exitValue(), "the other process still cannot take the lock");
        }
        Process after = LockHolderMain.spawn(List.of(), "trylock", target.toString(), "2000");
        assertTrue(after.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, after.exitValue(), "free after close");
    }

    /** A filesystem that cannot lock degrades to the in-JVM lock instead of throwing. */
    @Test
    void lockWithoutFilesystemSupportDegrades() throws Exception {
        Path target = temp.resolve("nolock.json");
        SafeFiles.TryLocker unsupported = ch -> {
            throw new IOException("Operation not supported");
        };
        try (SafeFiles.Lock first = SafeFiles.lock(target, Duration.ofSeconds(5), unsupported)) {
            assertThrows(IOException.class, () -> SafeFiles.lock(target, Duration.ofMillis(200), unsupported));
        }
        try (SafeFiles.Lock again = SafeFiles.lock(target, Duration.ofMillis(300), unsupported)) {
            assertTrue(Files.exists(temp));
        }
    }
}
