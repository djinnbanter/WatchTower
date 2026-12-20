package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeeklyDigestCacheTest {

    private static final String BUILD_THREAD = "watchtower-weekly-digest";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        WeeklyDigestCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void coldGetRunsOnTheCallerAndRefreshingIsFalse() throws Exception {
        Path dir = servers.resolve("cold");
        JsonObject supplied = digest("week", "one");
        AtomicInteger entered = new AtomicInteger();
        AtomicReference<Thread> caller = new AtomicReference<>();
        WeeklyDigestCache.Answer opened = WeeklyDigestCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return supplied;
        });
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(1, entered.get());
        assertEquals("one", opened.digest().get("week").getAsString());
        assertNotNull(WeeklyDigestCache.storedForTests(dir.toString()));
        assertEquals("one", WeeklyDigestCache.storedForTests(dir.toString()).get("week").getAsString());
        assertFalse(WeeklyDigestCache.buildRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void returnedDigestIsNotTheStoredObject() throws Exception {
        Path dir = servers.resolve("copy");
        JsonObject supplied = new JsonObject();
        supplied.addProperty("week", "one");
        JsonObject score = new JsonObject();
        score.addProperty("grade", "B");
        supplied.add("score", score);
        WeeklyDigestCache.Answer opened = WeeklyDigestCache.get(dir.toString(), () -> supplied);
        assertFalse(opened.refreshing());
        JsonObject stored = WeeklyDigestCache.storedForTests(dir.toString());
        assertNotNull(stored);
        assertNotSame(supplied, stored);
        assertNotSame(stored, opened.digest());
        assertNotSame(supplied, opened.digest());
        assertNotSame(score, stored.getAsJsonObject("score"));
        assertNotSame(stored.getAsJsonObject("score"), opened.digest().getAsJsonObject("score"));
        assertEquals("one", opened.digest().get("week").getAsString());
        assertEquals("B", opened.digest().getAsJsonObject("score").get("grade").getAsString());

        opened.digest().addProperty("week", "changed-by-caller");
        opened.digest().getAsJsonObject("score").addProperty("grade", "F");
        supplied.addProperty("week", "supplier-mutated");
        score.addProperty("grade", "supplier-mutated");
        assertEquals("one", stored.get("week").getAsString());
        assertEquals("B", stored.getAsJsonObject("score").get("grade").getAsString());

        BlockingSupplier builds = new BlockingSupplier();
        builds.next.set(digest("week", "two"));
        builds.arm();
        try {
            WeeklyDigestCache.Answer next = WeeklyDigestCache.get(dir.toString(), builds::build);
            assertTrue(next.refreshing());
            assertEquals("one", next.digest().get("week").getAsString());
            assertEquals("B", next.digest().getAsJsonObject("score").get("grade").getAsString());
            assertNotSame(stored, next.digest());
            assertNotSame(stored.getAsJsonObject("score"), next.digest().getAsJsonObject("score"));
            assertNotSame(opened.digest(), next.digest());
            assertEquals("one", WeeklyDigestCache.storedForTests(dir.toString()).get("week").getAsString());
            assertEquals("B", WeeklyDigestCache.storedForTests(dir.toString()).getAsJsonObject("score").get("grade").getAsString());
            assertTrue(builds.awaitEntry());
        } finally {
            builds.release();
        }
        assertTrue(builds.awaitReturned());
        waitUntil(() -> !WeeklyDigestCache.buildRunningForTests(dir.toString()));
    }

    @Test
    @Timeout(20)
    void aSecondDirectoryDoesNotShareTheSlot() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        JsonObject alphaDigest = digest("server", "alpha");
        WeeklyDigestCache.Answer opened = WeeklyDigestCache.get(alpha.toString(), () -> alphaDigest);
        assertFalse(opened.refreshing());
        JsonObject stored = WeeklyDigestCache.storedForTests(alpha.toString());
        assertNotNull(stored);
        assertNotSame(alphaDigest, stored);
        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, WeeklyDigestCache.storedForTests(unnormalized));
        assertNull(WeeklyDigestCache.storedForTests(beta.toString()));

        AtomicInteger betaEntered = new AtomicInteger();
        AtomicReference<Thread> betaCaller = new AtomicReference<>();
        JsonObject betaDigest = digest("server", "beta");
        WeeklyDigestCache.Answer other = WeeklyDigestCache.get(beta.toString(), () -> {
            betaEntered.incrementAndGet();
            betaCaller.set(Thread.currentThread());
            return betaDigest;
        });
        assertFalse(other.refreshing());
        assertSame(Thread.currentThread(), betaCaller.get());
        assertEquals(1, betaEntered.get());
        assertEquals("beta", other.digest().get("server").getAsString());
        JsonObject betaStored = WeeklyDigestCache.storedForTests(beta.toString());
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaDigest, betaStored);
        assertNotSame(betaStored, other.digest());
        assertEquals("alpha", WeeklyDigestCache.storedForTests(alpha.toString()).get("server").getAsString());
        assertEquals("beta", betaStored.get("server").getAsString());
        assertSame(stored, WeeklyDigestCache.storedForTests(alpha.toString()));
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredDigestWhileTheNextBuildIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        JsonObject first = digest("week", "one");
        JsonObject newer = digest("week", "two");
        JsonObject after = digest("week", "three");
        BlockingSupplier builds = new BlockingSupplier();
        builds.next.set(first);
        WeeklyDigestCache.Answer opened = WeeklyDigestCache.get(alpha.toString(), builds::build);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), builds.caller);
        assertEquals(1, builds.entered.get());
        assertEquals("one", opened.digest().get("week").getAsString());
        assertNotSame(first, opened.digest());
        assertNotSame(WeeklyDigestCache.storedForTests(alpha.toString()), opened.digest());

        builds.next.set(newer);
        builds.arm();
        WeeklyDigestCache.Answer second;
        try {
            second = WeeklyDigestCache.get(alpha.toString(), builds::build);
            assertTrue(second.refreshing());
            assertEquals("one", second.digest().get("week").getAsString());
            assertNotSame(WeeklyDigestCache.storedForTests(alpha.toString()), second.digest());
            assertNotSame(opened.digest(), second.digest());
            assertTrue(builds.awaitEntry());
            assertEquals(2, builds.entered.get());
            assertTrue(builds.thread.isDaemon());
            assertEquals(BUILD_THREAD, builds.thread.getName());
            assertNotSame(Thread.currentThread(), builds.thread);
            assertTrue(WeeklyDigestCache.buildRunningForTests(alpha.toString()));
            Thread buildThread = builds.thread;

            WeeklyDigestCache.Answer third = WeeklyDigestCache.get(alpha.toString(), builds::build);
            assertTrue(third.refreshing());
            assertEquals("one", third.digest().get("week").getAsString());
            assertNotSame(second.digest(), third.digest());
            assertNotSame(WeeklyDigestCache.storedForTests(alpha.toString()), third.digest());
            assertEquals(2, builds.entered.get());

            WeeklyDigestCache.Answer fourth = WeeklyDigestCache.get(alpha.toString(), builds::build);
            assertTrue(fourth.refreshing());
            assertEquals("one", fourth.digest().get("week").getAsString());
            assertNotSame(third.digest(), fourth.digest());
            assertNotSame(WeeklyDigestCache.storedForTests(alpha.toString()), fourth.digest());
            assertEquals(2, builds.entered.get());

            builds.expectReturn();
            builds.release();
            assertTrue(builds.awaitReturned());
            waitUntil(() -> storedWeek(alpha, "two") && !WeeklyDigestCache.buildRunningForTests(alpha.toString()));
            assertNotSame(newer, WeeklyDigestCache.storedForTests(alpha.toString()));
            newer.addProperty("week", "supplier-mutated");
            assertEquals("two", WeeklyDigestCache.storedForTests(alpha.toString()).get("week").getAsString());

            builds.next.set(after);
            builds.arm();
            WeeklyDigestCache.Answer again = WeeklyDigestCache.get(alpha.toString(), builds::build);
            assertTrue(again.refreshing());
            assertEquals("two", again.digest().get("week").getAsString());
            assertNotSame(WeeklyDigestCache.storedForTests(alpha.toString()), again.digest());
            assertTrue(builds.awaitEntry());
            assertEquals(3, builds.entered.get());
            assertSame(buildThread, builds.thread);
        } finally {
            builds.release();
        }
        assertTrue(builds.awaitReturned());
        waitUntil(() -> storedWeek(alpha, "three") && !WeeklyDigestCache.buildRunningForTests(alpha.toString()));
        assertNotSame(after, WeeklyDigestCache.storedForTests(alpha.toString()));
    }

    @Test
    @Timeout(20)
    void aBackgroundSupplierThatReturnsNullKeepsTheStoredDigest() throws Exception {
        Path dir = servers.resolve("null-build");
        BlockingSupplier builds = new BlockingSupplier();
        JsonObject kept = digest("week", "kept");
        builds.next.set(kept);
        WeeklyDigestCache.Answer first = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertFalse(first.refreshing());
        assertEquals("kept", first.digest().get("week").getAsString());
        JsonObject stored = WeeklyDigestCache.storedForTests(dir.toString());
        assertNotNull(stored);
        assertNotSame(kept, stored);

        builds.returnNull.set(true);
        builds.expectReturn();
        WeeklyDigestCache.Answer second = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertTrue(second.refreshing());
        assertEquals("kept", second.digest().get("week").getAsString());
        assertNotSame(stored, second.digest());
        assertTrue(builds.awaitReturned());
        assertEquals(2, builds.entered.get());
        waitUntil(() -> !WeeklyDigestCache.buildRunningForTests(dir.toString()));
        assertSame(stored, WeeklyDigestCache.storedForTests(dir.toString()));
        assertEquals("kept", stored.get("week").getAsString());

        JsonObject rebuilt = digest("week", "rebuilt");
        builds.returnNull.set(false);
        builds.next.set(rebuilt);
        builds.expectReturn();
        WeeklyDigestCache.Answer third = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertTrue(third.refreshing());
        assertEquals("kept", third.digest().get("week").getAsString());
        assertNotSame(stored, third.digest());
        assertTrue(builds.awaitReturned());
        assertEquals(3, builds.entered.get());
        waitUntil(() -> storedWeek(dir, "rebuilt") && !WeeklyDigestCache.buildRunningForTests(dir.toString()));
        assertNotSame(stored, WeeklyDigestCache.storedForTests(dir.toString()));
        assertNotSame(rebuilt, WeeklyDigestCache.storedForTests(dir.toString()));
        rebuilt.addProperty("week", "supplier-mutated");
        assertEquals("rebuilt", WeeklyDigestCache.storedForTests(dir.toString()).get("week").getAsString());
    }

    @Test
    @Timeout(20)
    void aBackgroundSupplierThatThrowsKeepsTheStoredDigest() throws Exception {
        Path dir = servers.resolve("throw-build");
        BlockingSupplier builds = new BlockingSupplier();
        JsonObject kept = digest("week", "kept");
        builds.next.set(kept);
        WeeklyDigestCache.Answer first = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertFalse(first.refreshing());
        JsonObject stored = WeeklyDigestCache.storedForTests(dir.toString());
        assertNotNull(stored);

        builds.fail.set(true);
        builds.expectReturn();
        WeeklyDigestCache.Answer second = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertTrue(second.refreshing());
        assertEquals("kept", second.digest().get("week").getAsString());
        assertNotSame(stored, second.digest());
        assertTrue(builds.awaitReturned());
        assertEquals(2, builds.entered.get());
        waitUntil(() -> !WeeklyDigestCache.buildRunningForTests(dir.toString()));
        assertSame(stored, WeeklyDigestCache.storedForTests(dir.toString()));
        assertEquals("kept", stored.get("week").getAsString());

        JsonObject rebuilt = digest("week", "rebuilt");
        builds.fail.set(false);
        builds.next.set(rebuilt);
        builds.expectReturn();
        WeeklyDigestCache.Answer third = WeeklyDigestCache.get(dir.toString(), builds::build);
        assertTrue(third.refreshing());
        assertEquals("kept", third.digest().get("week").getAsString());
        assertTrue(builds.awaitReturned());
        assertEquals(3, builds.entered.get());
        waitUntil(() -> storedWeek(dir, "rebuilt") && !WeeklyDigestCache.buildRunningForTests(dir.toString()));
        assertNotSame(stored, WeeklyDigestCache.storedForTests(dir.toString()));
        assertEquals("rebuilt", WeeklyDigestCache.storedForTests(dir.toString()).get("week").getAsString());
    }

    @Test
    @Timeout(20)
    void aColdSupplierThatReturnsNullLeavesNothingStored() throws Exception {
        Path dir = servers.resolve("cold-null");
        AtomicInteger entered = new AtomicInteger();
        AtomicReference<Thread> caller = new AtomicReference<>();
        WeeklyDigestCache.Answer missing = WeeklyDigestCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return null;
        });
        assertNull(missing.digest());
        assertFalse(missing.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(1, entered.get());
        assertNull(WeeklyDigestCache.storedForTests(dir.toString()));
        assertFalse(WeeklyDigestCache.buildRunningForTests(dir.toString()));

        JsonObject made = digest("week", "one");
        WeeklyDigestCache.Answer opened = WeeklyDigestCache.get(dir.toString(), () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return made;
        });
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(2, entered.get());
        assertEquals("one", opened.digest().get("week").getAsString());
        JsonObject stored = WeeklyDigestCache.storedForTests(dir.toString());
        assertNotNull(stored);
        assertNotSame(made, stored);
        assertNotSame(stored, opened.digest());
        opened.digest().addProperty("week", "changed-by-caller");
        made.addProperty("week", "supplier-mutated");
        assertEquals("one", WeeklyDigestCache.storedForTests(dir.toString()).get("week").getAsString());
        assertFalse(WeeklyDigestCache.buildRunningForTests(dir.toString()));
    }

    private static JsonObject digest(String key, String value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static boolean storedWeek(Path dir, String week) {
        JsonObject stored = WeeklyDigestCache.storedForTests(dir.toString());
        return stored != null && stored.has("week") && week.equals(stored.get("week").getAsString());
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("timed out");
    }

    private static final class BlockingSupplier {
        private final AtomicInteger entered = new AtomicInteger();
        private final AtomicReference<JsonObject> next = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private final AtomicBoolean returnNull = new AtomicBoolean();
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        JsonObject build() throws Exception {
            int n = entered.incrementAndGet();
            Thread current = Thread.currentThread();
            thread = current;
            if (n == 1) {
                caller = current;
            }
            try {
                if (fail.get()) {
                    enteredBlock.countDown();
                    throw new IOException("digest failed");
                }
                if (block) {
                    enteredBlock.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("build was not released");
                    }
                }
                if (returnNull.get()) {
                    return null;
                }
                return next.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            } finally {
                returned.countDown();
            }
        }

        void arm() {
            block = true;
            enteredBlock = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }

        void expectReturn() {
            returned = new CountDownLatch(1);
        }

        void release() {
            release.countDown();
        }

        boolean awaitEntry() throws InterruptedException {
            return enteredBlock.await(5, TimeUnit.SECONDS);
        }

        boolean awaitReturned() throws InterruptedException {
            return returned.await(5, TimeUnit.SECONDS);
        }
    }
}
