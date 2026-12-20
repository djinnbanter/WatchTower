package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverviewMetaCacheTest {

    private static final long S = 1_000_000_000L;
    private final AtomicInteger builds = new AtomicInteger();
    private final AtomicLong clock = new AtomicLong(0);
    private final List<Runnable> queued = new ArrayList<>();
    private final OverviewMetaCache cache = new OverviewMetaCache(() -> {
        JsonObject o = new JsonObject();
        o.addProperty("n", builds.incrementAndGet());
        return o;
    }, clock::get, queued::add, 5 * S, 60 * S);

    @Test
    void theFirstCallBuildsAndLaterCallsInsideTheWindowReuseIt() {
        assertEquals(1, cache.get().get("n").getAsInt());
        clock.set(4 * S);
        assertEquals(1, cache.get().get("n").getAsInt());
        assertEquals(1, builds.get());
        assertTrue(queued.isEmpty());
    }

    @Test
    void anOlderAnswerIsServedAtOnceWhileOneRefreshRuns() {
        cache.get();
        clock.set(6 * S);
        assertEquals(1, cache.get().get("n").getAsInt());
        assertEquals(1, cache.get().get("n").getAsInt());
        assertEquals(1, queued.size());
        assertEquals(1, builds.get());
        queued.get(0).run();
        assertEquals(2, cache.get().get("n").getAsInt());
    }

    @Test
    void anAnswerOlderThanTheLimitIsRebuiltInTheRequest() {
        cache.get();
        clock.set(61 * S);
        assertEquals(2, cache.get().get("n").getAsInt());
        assertTrue(queued.isEmpty());
    }

    @Test
    void aFailedRefreshKeepsTheOldAnswerAndAllowsAnotherTry() {
        OverviewMetaCache failing = new OverviewMetaCache(new java.util.function.Supplier<>() {
            int calls;

            @Override
            public JsonObject get() {
                if (++calls == 2) {
                    throw new IllegalStateException("boom");
                }
                JsonObject o = new JsonObject();
                o.addProperty("n", calls);
                return o;
            }
        }, clock::get, queued::add, 5 * S, 60 * S);
        failing.get();
        clock.set(6 * S);
        failing.get();
        queued.remove(0).run();
        assertEquals(1, failing.get().get("n").getAsInt());
        assertEquals(1, queued.size());
    }

    @Test
    void anInvalidatedAnswerIsRebuiltAtOnceEvenInsideTheWindow() {
        assertEquals(1, cache.get().get("n").getAsInt());
        clock.set(1 * S);
        cache.invalidate();
        assertEquals(2, cache.get().get("n").getAsInt());
        assertTrue(queued.isEmpty());
    }

    @Test
    void aRefreshStartedBeforeAnInvalidateDoesNotPutTheOldAnswerBack() {
        cache.get();
        clock.set(6 * S);
        cache.get();
        Runnable refresh = queued.remove(0);
        cache.invalidate();
        refresh.run();
        assertEquals(3, cache.get().get("n").getAsInt());
    }

    @Test
    void aSlowOlderRefreshDoesNotOverwriteANewerAnswer() {
        List<Runnable> later = new ArrayList<>();
        OverviewMetaCache[] holder = new OverviewMetaCache[1];
        AtomicInteger calls = new AtomicInteger();
        holder[0] = new OverviewMetaCache(() -> {
            int n = calls.incrementAndGet();
            if (n == 2) {
                // the background refresh is still running when an idle tab asks again
                clock.set(70 * S);
                holder[0].get();
            }
            JsonObject o = new JsonObject();
            o.addProperty("n", n);
            return o;
        }, clock::get, later::add, 5 * S, 60 * S);
        holder[0].get();
        clock.set(6 * S);
        holder[0].get();
        later.get(0).run();
        assertEquals(3, holder[0].get().get("n").getAsInt());
    }

    @Test
    void aClosedCacheRunsNoBackgroundBuild() {
        cache.get();
        clock.set(6 * S);
        cache.get();
        assertEquals(1, queued.size());
        cache.close();
        queued.get(0).run();
        assertEquals(1, builds.get());
    }

    @Test
    void aCloseDuringAStoreLeavesNoOldAnswerAfterReopen() throws Exception {
        boolean[] armed = {false};
        Thread[] closer = new Thread[1];
        AtomicInteger n = new AtomicInteger();
        OverviewMetaCache[] holder = new OverviewMetaCache[1];
        holder[0] = new OverviewMetaCache(() -> {
            armed[0] = true;
            JsonObject o = new JsonObject();
            o.addProperty("n", n.incrementAndGet());
            return o;
        }, () -> {
            if (armed[0]) {
                // the next clock read is inside store, after its checks have passed
                armed[0] = false;
                closer[0] = new Thread(holder[0]::close);
                closer[0].setDaemon(true);
                closer[0].start();
                try {
                    closer[0].join(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return 0L;
        }, ignored -> { }, 5 * S, 60 * S);
        holder[0].get();
        closer[0].join(5_000);
        holder[0].reopen();
        assertEquals(2, holder[0].get().get("n").getAsInt());
    }

    @Test
    void aBuildRunningAcrossACloseAndReopenIsNotStored() {
        AtomicInteger n = new AtomicInteger();
        OverviewMetaCache[] holder = new OverviewMetaCache[1];
        holder[0] = new OverviewMetaCache(() -> {
            int call = n.incrementAndGet();
            if (call == 1) {
                holder[0].close();
                holder[0].reopen();
            }
            JsonObject o = new JsonObject();
            o.addProperty("n", call);
            return o;
        }, clock::get, queued::add, 5 * S, 60 * S);
        assertEquals(1, holder[0].get().get("n").getAsInt());
        assertEquals(2, holder[0].get().get("n").getAsInt());
    }

    @Test
    void aClosedCacheDoesNotBuildInTheRequest() {
        cache.close();
        assertTrue(cache.get().entrySet().isEmpty());
        assertEquals(0, builds.get());
        cache.reopen();
        assertEquals(1, cache.get().get("n").getAsInt());
    }

    @Test
    void overviewSingleFlight() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JsonObject built = new JsonObject();
        built.addProperty("n", 1);
        OverviewMetaCache flight = new OverviewMetaCache(() -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("builder was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return built;
        }, () -> 0L, ignored -> { }, 5 * S, 60 * S);

        int callers = 3;
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);
        JsonObject[] got = new JsonObject[callers];
        Throwable[] failed = new Throwable[callers];
        Thread[] workers = new Thread[callers];
        for (int i = 0; i < callers; i++) {
            int index = i;
            workers[i] = new Thread(() -> {
                ready.countDown();
                try {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("callers were not started");
                    }
                    got[index] = flight.get();
                } catch (Throwable thrown) {
                    failed[index] = thrown;
                }
            });
            workers[i].setDaemon(true);
            workers[i].start();
        }
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(false, release.await(1, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
            release.countDown();
            for (Thread worker : workers) {
                worker.join(5_000);
                assertFalse(worker.isAlive());
            }
        } finally {
            release.countDown();
        }
        for (Throwable thrown : failed) {
            if (thrown != null) {
                throw new AssertionError(thrown);
            }
        }
        for (JsonObject meta : got) {
            assertSame(built, meta);
        }
        assertEquals(1, calls.get());
    }

    @Test
    void aFailingBuildIsReportedOnceUntilABuildSucceeds() {
        AtomicInteger reports = new AtomicInteger();
        AtomicInteger mode = new AtomicInteger(0); // 0 fail, 1 work
        OverviewMetaCache failing = new OverviewMetaCache(() -> {
            if (mode.get() == 0) {
                throw new IllegalStateException("boom");
            }
            return new JsonObject();
        }, clock::get, queued::add, 5 * S, 60 * S, e -> reports.incrementAndGet());
        for (int i = 0; i < 3; i++) {
            try {
                failing.get();
            } catch (IllegalStateException expected) {
                // the request path still throws
            }
        }
        assertEquals(1, reports.get());
        mode.set(1);
        failing.get();
        mode.set(0);
        clock.set(70 * S);
        try {
            failing.get();
        } catch (IllegalStateException expected) {
            // second failure after a success is reported again
        }
        assertEquals(1, reports.get() - 1);
    }

    @Test
    void aFailingBackgroundRefreshIsReportedOnceAndKeepsTheOlderAnswer() {
        AtomicInteger reports = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        OverviewMetaCache c = new OverviewMetaCache(() -> {
            if (calls.incrementAndGet() > 1) {
                throw new IllegalStateException("boom");
            }
            return new JsonObject();
        }, clock::get, queued::add, 5 * S, 60 * S, e -> reports.incrementAndGet());
        JsonObject first = c.get();
        clock.set(6 * S);
        assertSame(first, c.get());
        queued.get(0).run();
        clock.set(12 * S);
        assertSame(first, c.get());
        queued.get(1).run();
        assertEquals(1, reports.get());
    }
}
