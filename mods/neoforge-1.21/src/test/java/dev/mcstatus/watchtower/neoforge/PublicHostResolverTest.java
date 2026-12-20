package dev.mcstatus.watchtower.neoforge;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicHostResolverTest {

    private static ExecutorService namedWorker() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "wt-host");
            t.setDaemon(true);
            return t;
        });
    }

    private static void drain(ExecutorService worker) throws Exception {
        worker.shutdown();
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void currentNeverCallsLocalHostOnTheCallingThread() throws Exception {
        ExecutorService worker = namedWorker();
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> seen = new AtomicReference<>();
        try {
            PublicHostResolver resolver = new PublicHostResolver(() -> null, () -> {
                seen.set(Thread.currentThread().getName());
                release.await();
                return "203.0.113.7";
            }, worker);
            long start = System.nanoTime();
            String first = resolver.current();
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertEquals("", first);
            assertTrue(ms < 500, "current() waited " + ms + " ms while the lookup was blocked");
            release.countDown();
            drain(worker);
            assertEquals("wt-host", seen.get());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void loopbackIsSkipped() throws Exception {
        ExecutorService worker = namedWorker();
        PublicHostResolver resolver = new PublicHostResolver(() -> null, () -> "127.0.1.1", worker);
        resolver.warm();
        drain(worker);
        assertEquals("", resolver.current());
        assertFalse(PublicHostResolver.usable("localhost"));
        assertFalse(PublicHostResolver.usable("::1"));
        assertFalse(PublicHostResolver.usable("127.0.0.1"));
        assertFalse(PublicHostResolver.usable(" "));
        assertTrue(PublicHostResolver.usable("203.0.113.7"));
    }

    @Test
    void loopbackResultIsLookedUpAgain() throws Exception {
        ExecutorService worker = namedWorker();
        AtomicInteger calls = new AtomicInteger();
        PublicHostResolver resolver = new PublicHostResolver(() -> null,
                () -> calls.incrementAndGet() == 1 ? "127.0.1.1" : "203.0.113.7", worker);
        resolver.warm();
        Thread.sleep(300);
        assertEquals("", resolver.current());
        Thread.sleep(300);
        assertEquals("203.0.113.7", resolver.current());
        assertEquals(2, calls.get());
        drain(worker);
    }

    @Test
    void resolvedHostIsCached() throws Exception {
        ExecutorService worker = namedWorker();
        AtomicInteger calls = new AtomicInteger();
        PublicHostResolver resolver = new PublicHostResolver(() -> null, () -> {
            calls.incrementAndGet();
            return "203.0.113.7";
        }, worker);
        resolver.warm();
        drain(worker);
        assertEquals("203.0.113.7", resolver.current());
        assertEquals("203.0.113.7", resolver.current());
        assertEquals(1, calls.get());
    }

    @Test
    void serverIpWinsWhenSet() throws Exception {
        ExecutorService worker = namedWorker();
        AtomicInteger calls = new AtomicInteger();
        PublicHostResolver resolver = new PublicHostResolver(() -> " play.example.net ", () -> {
            calls.incrementAndGet();
            return "203.0.113.7";
        }, worker);
        assertEquals("play.example.net", resolver.current());
        drain(worker);
        assertEquals(0, calls.get());
    }
}
