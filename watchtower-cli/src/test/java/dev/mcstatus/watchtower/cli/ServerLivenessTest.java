package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.cli.ServerLiveness.Liveness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerLivenessTest {

    @TempDir
    Path server;

    private Path lockIn(String worldName) throws IOException {
        Path world = server.resolve(worldName);
        Files.createDirectories(world);
        Path lock = world.resolve("session.lock");
        Files.writeString(lock, "☃", StandardCharsets.UTF_8);
        return lock;
    }

    @Test
    void stoppedWhenLockFree() throws Exception {
        lockIn("world");
        assertEquals(Liveness.STOPPED, ServerLiveness.probe(server));
    }

    @Test
    void runningWhenLockHeld() throws Exception {
        Path lock = lockIn("world");
        Process holder = startHolder(lock);
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("locked", reader.readLine());
            assertEquals(Liveness.RUNNING, ServerLiveness.probe(server));
        } finally {
            holder.destroy();
            assertTrue(holder.waitFor(10, TimeUnit.SECONDS), "lock holder did not exit");
        }
        assertStoppedSoon();
    }

    /** The OS frees a dead process's lock a moment after the process ends, so give it a short time. */
    private void assertStoppedSoon() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Liveness seen = ServerLiveness.probe(server);
        while (seen != Liveness.STOPPED && System.nanoTime() < deadline) {
            Thread.sleep(50);
            seen = ServerLiveness.probe(server);
        }
        assertEquals(Liveness.STOPPED, seen);
    }

    @Test
    void runningWhenThisJvmHoldsTheLock() throws Exception {
        Path lock = lockIn("world");
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
             var held = channel.tryLock()) {
            assertEquals(Liveness.RUNNING, ServerLiveness.probe(server));
        }
    }

    @Test
    void unknownWithoutWorld() {
        assertEquals(Liveness.UNKNOWN, ServerLiveness.probe(server));
    }

    @Test
    void unknownWithWorldButNoLockFile() throws Exception {
        Files.createDirectories(server.resolve("world"));
        assertEquals(Liveness.UNKNOWN, ServerLiveness.probe(server));
        assertEquals(false, Files.exists(server.resolve("world").resolve("session.lock")), "probe must not create it");
    }

    @Test
    void levelNameWithSpace() throws Exception {
        Files.writeString(server.resolve("server.properties"), "motd=hi\nlevel-name=My World\n");
        lockIn("My World");
        assertEquals(Liveness.STOPPED, ServerLiveness.probe(server));
        Process holder = startHolder(server.resolve("My World").resolve("session.lock"));
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("locked", reader.readLine());
            assertEquals(Liveness.RUNNING, ServerLiveness.probe(server));
        } finally {
            holder.destroy();
            holder.waitFor(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void probeLeavesFileUnchanged() throws Exception {
        Path lock = lockIn("world");
        Files.setLastModifiedTime(lock, FileTime.fromMillis(1_700_000_000_000L));
        byte[] before = Files.readAllBytes(lock);
        FileTime mtime = Files.getLastModifiedTime(lock);
        ServerLiveness.probe(server);
        assertArrayEquals(before, Files.readAllBytes(lock));
        assertEquals(mtime, Files.getLastModifiedTime(lock));
    }

    @Test
    void javaRunningValues() {
        assertEquals("true", Liveness.RUNNING.javaRunningValue());
        assertEquals("false", Liveness.STOPPED.javaRunningValue());
        assertEquals("unknown", Liveness.UNKNOWN.javaRunningValue());
    }

    private static Process startHolder(Path lock) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                LockHolder.class.getName(), lock.toString()).redirectErrorStream(true).start();
    }
}
