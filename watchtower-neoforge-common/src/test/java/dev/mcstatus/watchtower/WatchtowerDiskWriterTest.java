package dev.mcstatus.watchtower;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerDiskWriterTest {

    @AfterEach
    void tearDown() {
        WatchtowerDiskWriter.stop();
        WatchtowerDiskWriter.start();
    }

    @Test
    void submitRunsTaskOffTheCallingThreadOnANamedDaemon() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> threadName = new AtomicReference<>();
        AtomicReference<Boolean> daemon = new AtomicReference<>();
        String caller = Thread.currentThread().getName();

        WatchtowerDiskWriter.submit("unit", () -> {
            threadName.set(Thread.currentThread().getName());
            daemon.set(Thread.currentThread().isDaemon());
            done.countDown();
        });

        assertTrue(done.await(5, TimeUnit.SECONDS), "task must run");
        assertEquals("watchtower-disk-writer", threadName.get());
        assertNotEquals(caller, threadName.get(), "must not run on the calling thread");
        assertEquals(Boolean.TRUE, daemon.get(), "writer thread must be a daemon");
    }

    @Test
    void submitSwallowsTaskFailuresSoTheWriterSurvives() throws Exception {
        CountDownLatch second = new CountDownLatch(1);
        WatchtowerDiskWriter.submit("boom", () -> {
            throw new IllegalStateException("expected");
        });
        WatchtowerDiskWriter.submit("after", second::countDown);
        assertTrue(second.await(5, TimeUnit.SECONDS),
                "a failing task must not kill the writer thread");
    }

    @Test
    void stopDrainsQueuedWrites() throws Exception {
        Path temp = Files.createTempDirectory("wt-disk-writer");
        Path target = temp.resolve("drained.txt");
        WatchtowerDiskWriter.submit("drain", () -> Files.writeString(target, "ok", StandardCharsets.UTF_8));
        WatchtowerDiskWriter.stop();
        assertTrue(Files.isRegularFile(target), "queued writes must complete before stop returns");
        assertEquals("ok", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(WatchtowerDiskWriter.isRunning());
    }

    @Test
    void submitAfterStopIsRefusedUntilStart() throws Exception {
        // R49 T4a (spec 3.2, inventory row 31): named rewrite of submitAfterStopRestartsTheWriter. stop() now means
        // stop: a later submit is refused instead of bringing the thread back, until the next start().
        WatchtowerDiskWriter.stop();
        CountDownLatch done = new CountDownLatch(1);
        assertFalse(WatchtowerDiskWriter.submit("late", done::countDown), "a stopped writer must not restart");
        assertFalse(WatchtowerDiskWriter.isRunning());
        WatchtowerDiskWriter.start();
        assertTrue(WatchtowerDiskWriter.submit("restart", done::countDown));
        assertTrue(done.await(5, TimeUnit.SECONDS), "writer runs again after start()");
    }
}
