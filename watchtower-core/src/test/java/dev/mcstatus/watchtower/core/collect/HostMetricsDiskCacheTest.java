package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostMetricsDiskCacheTest {

    private static final long MINUTE = 60_000_000_000L;
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicLong clock = new AtomicLong(1_000);
    private final List<Runnable> queued = new ArrayList<>();
    private volatile java.util.concurrent.CountDownLatch gate;
    private final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);

    @BeforeEach
    void hooks() {
        HostMetricsCollector.useDiskCacheHooksForTests(dir -> {
            JsonObject d = new JsonObject();
            d.addProperty("disk_available", true);
            d.addProperty("disk_use_pct", reads.incrementAndGet());
            java.util.concurrent.CountDownLatch g = gate;
            if (g != null) {
                entered.countDown();
                try {
                    g.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return d;
        }, clock::get, queued::add);
    }

    @AfterEach
    void reset() {
        HostMetricsCollector.resetDiskCacheHooksForTests();
    }

    @Test
    void callsWithinAMinuteRunDfOnce() {
        HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        clock.addAndGet(MINUTE - 1);
        JsonObject second = HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        assertEquals(1, reads.get());
        assertEquals(1, second.get("disk_use_pct").getAsInt());
        assertTrue(queued.isEmpty());
    }

    @Test
    void anOldEntryIsReturnedAtOnceAndRefreshedInTheBackground() {
        HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        clock.addAndGet(MINUTE);
        JsonObject stale = HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        assertEquals(1, stale.get("disk_use_pct").getAsInt());
        assertEquals(1, queued.size());
        assertEquals(1, reads.get());
        HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        assertEquals(1, queued.size());
        queued.get(0).run();
        assertEquals(2, reads.get());
        assertEquals(2, HostMetricsCollector.cachedDiskSpaceForTests("/srv").get("disk_use_pct").getAsInt());
    }

    @Test
    void aFailedDfKeepsTheUnavailableShape() {
        HostMetricsCollector.useDiskCacheHooksForTests(dir -> {
            JsonObject d = new JsonObject();
            d.addProperty("disk_available", false);
            return d;
        }, clock::get, queued::add);
        JsonObject out = HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        assertFalse(out.get("disk_available").getAsBoolean());
    }

    @Test
    void anEntryOlderThanFiveMinutesIsReadAgainInTheRequest() {
        HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        clock.addAndGet(5 * MINUTE);
        JsonObject out = HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        assertEquals(2, reads.get());
        assertEquals(2, out.get("disk_use_pct").getAsInt());
        assertTrue(queued.isEmpty());
    }

    @Test
    void oneSlowPathDoesNotHoldBackTheRefreshOfAnotherPath() {
        HostMetricsCollector.cachedDiskSpaceForTests("/a");
        HostMetricsCollector.cachedDiskSpaceForTests("/b");
        clock.addAndGet(MINUTE);
        HostMetricsCollector.cachedDiskSpaceForTests("/a");
        HostMetricsCollector.cachedDiskSpaceForTests("/b");
        assertEquals(2, queued.size());
        HostMetricsCollector.cachedDiskSpaceForTests("/a");
        assertEquals(2, queued.size());
    }

    @Test
    void concurrentRequestsPastTheCapShareOneRead() throws Exception {
        HostMetricsCollector.cachedDiskSpaceForTests("/srv");
        clock.addAndGet(5 * MINUTE);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        gate = release;
        Thread[] workers = new Thread[3];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Thread(() -> HostMetricsCollector.cachedDiskSpaceForTests("/srv"));
            workers[i].setDaemon(true);
            workers[i].start();
        }
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < deadline) {
            int blocked = 0;
            for (Thread w : workers) {
                if (w.getState() == Thread.State.BLOCKED) {
                    blocked++;
                }
            }
            if (blocked == workers.length - 1) {
                break;
            }
            Thread.sleep(5);
        }
        release.countDown();
        for (Thread w : workers) {
            w.join(5_000);
            assertFalse(w.isAlive());
        }
        assertEquals(2, reads.get());
    }
}
