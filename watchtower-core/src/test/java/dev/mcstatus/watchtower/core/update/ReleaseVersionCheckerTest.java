package dev.mcstatus.watchtower.core.update;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReleaseVersionCheckerTest {

    /** Other test classes reach check() through OverviewMetaBuilder and can leave a cached or failed answer behind. */
    @BeforeEach
    void clean() {
        ReleaseVersionChecker.resetCacheForTests();
    }

    @AfterEach
    void reset() {
        ReleaseVersionChecker.resetCacheForTests();
    }

    @Test
    void comparesLetterSuffixVersions() {
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.0.1a", "1.0.1") > 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.0.2", "1.0.1a") > 0);
        assertEquals(0, ReleaseVersionChecker.compareWatchtowerVersions("1.0.1", "1.0.1"));
    }

    @Test
    void versionSchemeSortsDevAlphaBetaRcRelease() {
        // The 6 Dec 2026 scheme: a dev build (+dev.<commit>) is the number before it, then alpha, beta, rc, release.
        String[] order = {"0.0.1-alpha.9", "1.0.0-alpha.1", "1.0.0-alpha.2", "1.0.0-beta.1", "1.0.0-rc.1", "1.0.0",
                "1.0.1", "1.1.0-alpha.1", "1.1.0"};
        for (int i = 1; i < order.length; i++) {
            assertTrue(ReleaseVersionChecker.compareWatchtowerVersions(order[i], order[i - 1]) > 0,
                    order[i] + " after " + order[i - 1]);
        }
        assertEquals(0, ReleaseVersionChecker.compareWatchtowerVersions("1.0.0-alpha.1+dev.3c2faf62", "1.0.0-alpha.1"));
        assertEquals(0, ReleaseVersionChecker.compareWatchtowerVersions("1.0.0-alpha.1+dev.local", "1.0.0-alpha.1"));
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.0.0-alpha.2", "1.0.0-alpha.1+dev.3c2faf62") > 0);
    }

    @Test
    void disabledCheckReturnsNoUpdate() {
        JsonObject out = ReleaseVersionChecker.check("1.0.1a", false);
        assertFalse(out.get("update_available").getAsBoolean());
        assertFalse(out.get("enabled").getAsBoolean());
    }

    @Test
    void aFailedLookupIsNotRetriedOnEveryPoll() {
        int[] calls = {0};
        ReleaseVersionChecker.setFetcherForTests(() -> {
            calls[0]++;
            throw new java.io.IOException("no route to host");
        });
        JsonObject first = ReleaseVersionChecker.check("1.0.1a", true);
        JsonObject second = ReleaseVersionChecker.check("1.0.1a", true);
        assertEquals(1, calls[0]);
        assertFalse(first.get("update_available").getAsBoolean());
        assertEquals("no route to host", second.get("error").getAsString());
        assertFalse(second.get("update_available").getAsBoolean());
        assertEquals("1.0.1a", second.get("current").getAsString());
    }

    @Test
    void concurrentFirstPollsShareOneLookup() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ReleaseVersionChecker.setFetcherForTests(() -> {
            calls.incrementAndGet();
            entered.countDown();
            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            throw new java.io.IOException("no route to host");
        });
        int n = 3;
        JsonObject[] got = new JsonObject[n];
        Thread[] workers = new Thread[n];
        for (int i = 0; i < n; i++) {
            int idx = i;
            workers[i] = new Thread(() -> got[idx] = ReleaseVersionChecker.check("1.0.1a", true));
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
            if (blocked == n - 1) {
                break;
            }
            Thread.sleep(5);
        }
        release.countDown();
        for (Thread w : workers) {
            w.join(5_000);
            assertFalse(w.isAlive());
        }
        assertEquals(1, calls.get());
        for (JsonObject o : got) {
            assertEquals("no route to host", o.get("error").getAsString());
        }
    }

    @Test
    void usesCachedResultWhenSeeded() {
        JsonObject seeded = new JsonObject();
        seeded.addProperty("update_available", true);
        seeded.addProperty("latest_version", "9.9.9");
        seeded.addProperty("enabled", true);
        ReleaseVersionChecker.seedCacheForTests(seeded);
        JsonObject out = ReleaseVersionChecker.check("1.0.1a", true);
        assertTrue(out.get("update_available").getAsBoolean());
        assertEquals("9.9.9", out.get("latest_version").getAsString());
    }

    @Test
    void releaseIsNewerThanRc() {
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("2.0.0", "2.0.0-rc.1") > 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("2.0.0-rc.1", "2.0.0") < 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("2.0.0-rc.10", "2.0.0-rc.9") > 0,
                "rc.10 is newer than rc.9");
    }

    @Test
    void betaJarIsOfferedRelease() {
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.2.0", "1.2.0-beta.2") > 0);
        JsonObject latest = new JsonObject();
        latest.addProperty("version", "1.2.0");
        latest.addProperty("published_at", "2026-11-01T00:00:00Z");
        latest.add("urls", new JsonObject());
        ReleaseVersionChecker.setFetcherForTests(() -> latest);
        JsonObject out = ReleaseVersionChecker.check("1.2.0-beta.2", true);
        assertTrue(out.get("update_available").getAsBoolean(),
                "a 1.2.0-beta.2 jar is told 1.2.0 is available");
    }

    @Test
    void preReleaseLadder() {
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.2.0-beta.2", "1.2.0-alpha.9") > 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.2.0-rc.1", "1.2.0-beta.9") > 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("1.2.0", "1.2.0-rc.1") > 0);
        assertTrue(ReleaseVersionChecker.compareWatchtowerVersions("v1.2.0", "1.2.0-beta.2") > 0, "a v tag prefix is ignored");
        assertEquals(0, ReleaseVersionChecker.compareWatchtowerVersions("1.2.0-beta.2", "1.2.0-beta.2"));
        assertEquals(0, ReleaseVersionChecker.compareWatchtowerVersions("garbage", "1.2.0"), "unknown is not newer");
    }
}
