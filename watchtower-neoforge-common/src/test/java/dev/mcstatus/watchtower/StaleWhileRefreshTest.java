package dev.mcstatus.watchtower;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared stale-while-refresh cache that nine scan caches now sit on (R42 review I1, M1). */
class StaleWhileRefreshTest {

    // R49 T4a: refreshes queue on a hand-run executor; runQueued() replaces the sleep-and-poll wait.
    private final java.util.ArrayDeque<Runnable> queued = new java.util.ArrayDeque<>();
    private final TestJobExecutors exec = new TestJobExecutors();
    private final Jobs jobs = JobsTestKit.jobs(exec);

    private StaleWhileRefresh<String> cache() {
        return new StaleWhileRefresh<>((java.util.concurrent.Executor) queued::add, UnaryOperator.identity());
    }

    private void runQueued() {
        while (!queued.isEmpty()) {
            queued.poll().run();
        }
    }

    private StaleWhileRefresh<String> onJobs() {
        return new StaleWhileRefresh<>(() -> jobs, "watchtower-test-stale-refresh", UnaryOperator.identity());
    }

    @org.junit.jupiter.api.AfterEach
    void stopJobs() {
        jobs.stopAll(java.time.Duration.ofSeconds(5));
    }

    @Test
    void firstReadScansOnTheRequestThenServesStoredWhileRefreshing() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        AtomicInteger runs = new AtomicInteger();
        StaleWhileRefresh.Source<String> source = () -> "v" + runs.incrementAndGet();
        StaleWhileRefresh.Result<String> first = cache.get("k", null, source);
        assertEquals("v1", first.value());
        assertFalse(first.refreshing());
        StaleWhileRefresh.Result<String> second = cache.get("k", null, source);
        assertEquals("v1", second.value());
        assertTrue(second.refreshing());
        runQueued();
        assertEquals("v2", cache.stored("k"));
    }

    @Test
    void scanNowAnswersWithTheNewScanEvenWhenSomethingIsStored() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        cache.get("k", null, () -> "old");
        String fresh = cache.scanNow("k", null, () -> "new");
        assertEquals("new", fresh);
        assertEquals("new", cache.stored("k"));
    }

    @Test
    void invalidateDropsTheStoredCopyAndALateRefreshCannotPutItBack() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        cache.get("k", null, () -> "before");
        // The invalidate lands while the refresh is running: the refresh's own load triggers it.
        cache.get("k", null, () -> {
            cache.invalidate("k");
            assertNull(cache.stored("k"));
            return "stale-refresh";
        });
        runQueued();
        assertFalse(cache.running("k"));
        assertNull(cache.stored("k"), "a refresh that began before the invalidate must not restore old data");
        assertEquals("after", cache.get("k", null, () -> "after").value());
    }

    @Test
    void changedTokenScansOnTheRequest() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        cache.get("k", "a", () -> "one");
        StaleWhileRefresh.Result<String> changed = cache.get("k", "b", () -> "two");
        assertEquals("two", changed.value());
        assertFalse(changed.refreshing());
        assertEquals("b", cache.token("k"));
    }

    @Test
    void nullResultIsNotStored() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        StaleWhileRefresh.Result<String> none = cache.get("k", null, () -> null);
        assertNull(none.value());
        assertNull(cache.stored("k"));
    }

    @Test
    void rejectedExecutorLeavesTheSlotFreeToTryAgain() throws Exception {
        ExecutorService shut = Executors.newSingleThreadExecutor();
        shut.shutdownNow();
        StaleWhileRefresh<String> cache = new StaleWhileRefresh<>(shut, UnaryOperator.identity());
        cache.get("k", null, () -> "v1");
        StaleWhileRefresh.Result<String> again = cache.get("k", null, () -> "v2");
        assertEquals("v1", again.value());
        assertFalse(again.refreshing(), "a refused refresh answers not refreshing (D10)");
        assertFalse(cache.running("k"), "a rejected refresh must not leave the slot marked running");
    }

    @Test
    void refreshAfterAWorldStopAnswersNotRefreshing() throws Exception {
        StaleWhileRefresh<String> cache = onJobs();
        cache.get("k", null, () -> "v1");
        jobs.stopWorld(java.time.Duration.ofSeconds(1));
        StaleWhileRefresh.Result<String> again = cache.get("k", null, () -> "v2");
        assertEquals("v1", again.value());
        assertFalse(again.refreshing(), "Jobs refused the refresh, so nothing is refreshing (D10)");
        assertFalse(cache.running("k"));
        assertEquals(0, exec.pending());
    }

    @Test
    void refreshRunsAsAWorldJobNamedForTheCache() throws Exception {
        StaleWhileRefresh<String> cache = onJobs();
        cache.get("k", null, () -> "v1");
        cache.get("k", null, () -> "v2");
        // One thread per cache, as before (the scan-cache tests pin the same thread across refreshes).
        assertTrue(exec.events().contains("thread:watchtower-test-stale-refresh"), exec.events().toString());
        assertTrue(jobs.status().stream().anyMatch(st -> st.name().equals("test-stale-refresh")
                && st.owner() == dev.mcstatus.watchtower.runtime.Owner.WORLD));
    }

    @Test
    void failedRefreshKeepsTheStoredCopy() throws Exception {
        StaleWhileRefresh<String> cache = cache();
        cache.get("k", null, () -> "good");
        cache.get("k", null, () -> {
            throw new IllegalStateException("boom");
        });
        runQueued();
        assertFalse(cache.running("k"));
        assertEquals("good", cache.stored("k"));
    }
}
