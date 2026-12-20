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

class UpdateCheckCacheTest {

    private static final String CHECK_THREAD = "watchtower-update-check";

    @TempDir
    Path servers;

    @BeforeEach
    void reset() {
        UpdateCheckCache.resetForTests();
    }

    @Test
    @Timeout(20)
    void coldGetRunsOnTheCallerAndRefreshingIsFalse() throws Exception {
        Path dir = servers.resolve("cold");
        JsonObject supplied = check("current", "1.2.0");
        AtomicInteger entered = new AtomicInteger();
        AtomicReference<Thread> caller = new AtomicReference<>();
        UpdateCheckCache.Answer opened = UpdateCheckCache.get(dir.toString(), "1.2.0", () -> {
            entered.incrementAndGet();
            caller.set(Thread.currentThread());
            return supplied;
        });
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), caller.get());
        assertEquals(1, entered.get());
        assertEquals("1.2.0", opened.body().get("current").getAsString());
        assertNotNull(UpdateCheckCache.storedForTests(dir.toString(), "1.2.0"));
        assertEquals("1.2.0", UpdateCheckCache.storedForTests(dir.toString(), "1.2.0").get("current").getAsString());
        assertFalse(UpdateCheckCache.checkRunningForTests(dir.toString(), "1.2.0"));
    }

    @Test
    @Timeout(20)
    void returnedObjectIsNotTheStoredObject() throws Exception {
        Path dir = servers.resolve("copy");
        JsonObject supplied = new JsonObject();
        supplied.addProperty("current", "1.2.0");
        JsonObject urls = new JsonObject();
        urls.addProperty("github", "https://example.test/1.2.0");
        supplied.add("urls", urls);
        UpdateCheckCache.Answer opened = UpdateCheckCache.get(dir.toString(), "1.2.0", () -> supplied);
        assertFalse(opened.refreshing());
        JsonObject stored = UpdateCheckCache.storedForTests(dir.toString(), "1.2.0");
        assertNotNull(stored);
        assertNotSame(supplied, stored);
        assertNotSame(stored, opened.body());
        assertNotSame(supplied, opened.body());
        assertNotSame(urls, stored.getAsJsonObject("urls"));
        assertNotSame(stored.getAsJsonObject("urls"), opened.body().getAsJsonObject("urls"));
        assertEquals("1.2.0", opened.body().get("current").getAsString());
        assertEquals("https://example.test/1.2.0", opened.body().getAsJsonObject("urls").get("github").getAsString());

        opened.body().addProperty("current", "changed-by-caller");
        opened.body().getAsJsonObject("urls").addProperty("github", "changed-by-caller");
        supplied.addProperty("current", "supplier-mutated");
        urls.addProperty("github", "supplier-mutated");
        assertEquals("1.2.0", stored.get("current").getAsString());
        assertEquals("https://example.test/1.2.0", stored.getAsJsonObject("urls").get("github").getAsString());

        BlockingSupplier checks = new BlockingSupplier();
        checks.next.set(check("current", "1.3.0"));
        checks.arm();
        try {
            UpdateCheckCache.Answer next = UpdateCheckCache.get(dir.toString(), "1.2.0", checks::check);
            assertTrue(next.refreshing());
            assertEquals("1.2.0", next.body().get("current").getAsString());
            assertEquals("https://example.test/1.2.0", next.body().getAsJsonObject("urls").get("github").getAsString());
            assertNotSame(stored, next.body());
            assertNotSame(stored.getAsJsonObject("urls"), next.body().getAsJsonObject("urls"));
            assertNotSame(opened.body(), next.body());
            assertEquals("1.2.0", UpdateCheckCache.storedForTests(dir.toString(), "1.2.0").get("current").getAsString());
            assertEquals(
                    "https://example.test/1.2.0",
                    UpdateCheckCache.storedForTests(dir.toString(), "1.2.0").getAsJsonObject("urls").get("github").getAsString());
            assertTrue(checks.awaitEntry());
        } finally {
            checks.release();
        }
        assertTrue(checks.awaitReturned());
        waitUntil(() -> !UpdateCheckCache.checkRunningForTests(dir.toString(), "1.2.0"));
    }

    @Test
    @Timeout(20)
    void aSecondKeyDoesNotShareTheSlot() throws Exception {
        Path alpha = servers.resolve("alpha");
        Path beta = servers.resolve("beta");
        JsonObject alphaCheck = check("current", "1.2.0");
        UpdateCheckCache.Answer opened = UpdateCheckCache.get(alpha.toString(), "1.2.0", () -> alphaCheck);
        assertFalse(opened.refreshing());
        JsonObject stored = UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0");
        assertNotNull(stored);
        assertNotSame(alphaCheck, stored);
        String unnormalized = alpha.toString() + java.io.File.separator + ".."
                + java.io.File.separator + alpha.getFileName();
        assertSame(stored, UpdateCheckCache.storedForTests(unnormalized, "1.2.0"));
        assertNull(UpdateCheckCache.storedForTests(beta.toString(), "1.2.0"));
        assertNull(UpdateCheckCache.storedForTests(alpha.toString(), "9.9.9"));

        JsonObject otherVersion = check("current", "9.9.9");
        UpdateCheckCache.Answer versioned = UpdateCheckCache.get(alpha.toString(), "9.9.9", () -> otherVersion);
        assertFalse(versioned.refreshing());
        assertEquals("9.9.9", versioned.body().get("current").getAsString());
        JsonObject versionStored = UpdateCheckCache.storedForTests(alpha.toString(), "9.9.9");
        assertNotNull(versionStored);
        assertNotSame(stored, versionStored);
        assertNotSame(otherVersion, versionStored);
        assertNotSame(versionStored, versioned.body());
        assertEquals("1.2.0", UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0").get("current").getAsString());
        assertEquals("9.9.9", versionStored.get("current").getAsString());
        assertSame(stored, UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"));

        JsonObject betaCheck = check("current", "beta");
        UpdateCheckCache.Answer other = UpdateCheckCache.get(beta.toString(), "1.2.0", () -> betaCheck);
        assertFalse(other.refreshing());
        assertEquals("beta", other.body().get("current").getAsString());
        JsonObject betaStored = UpdateCheckCache.storedForTests(beta.toString(), "1.2.0");
        assertNotNull(betaStored);
        assertNotSame(stored, betaStored);
        assertNotSame(betaCheck, betaStored);
        assertNotSame(betaStored, other.body());
        assertEquals("1.2.0", UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0").get("current").getAsString());
        assertEquals("beta", betaStored.get("current").getAsString());
        assertSame(stored, UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"));
    }

    @Test
    @Timeout(20)
    void laterGetsReturnTheStoredObjectWhileTheNextCheckIsBlocked() throws Exception {
        Path alpha = servers.resolve("alpha");
        JsonObject first = check("current", "1.2.0");
        JsonObject newer = check("current", "1.3.0");
        JsonObject after = check("current", "1.4.0");
        BlockingSupplier checks = new BlockingSupplier();
        checks.next.set(first);
        UpdateCheckCache.Answer opened = UpdateCheckCache.get(alpha.toString(), "1.2.0", checks::check);
        assertFalse(opened.refreshing());
        assertSame(Thread.currentThread(), checks.caller);
        assertEquals(1, checks.entered.get());
        assertEquals("1.2.0", opened.body().get("current").getAsString());
        assertNotSame(first, opened.body());
        assertNotSame(UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"), opened.body());

        checks.next.set(newer);
        checks.arm();
        UpdateCheckCache.Answer second;
        try {
            second = UpdateCheckCache.get(alpha.toString(), "1.2.0", checks::check);
            assertTrue(second.refreshing());
            assertEquals("1.2.0", second.body().get("current").getAsString());
            assertNotSame(UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"), second.body());
            assertNotSame(opened.body(), second.body());
            assertTrue(checks.awaitEntry());
            assertEquals(2, checks.entered.get());
            assertTrue(checks.thread.isDaemon());
            assertEquals(CHECK_THREAD, checks.thread.getName());
            assertNotSame(Thread.currentThread(), checks.thread);
            assertTrue(UpdateCheckCache.checkRunningForTests(alpha.toString(), "1.2.0"));
            Thread checkThread = checks.thread;

            UpdateCheckCache.Answer third = UpdateCheckCache.get(alpha.toString(), "1.2.0", checks::check);
            assertTrue(third.refreshing());
            assertEquals("1.2.0", third.body().get("current").getAsString());
            assertNotSame(second.body(), third.body());
            assertNotSame(UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"), third.body());
            assertEquals(2, checks.entered.get());

            UpdateCheckCache.Answer fourth = UpdateCheckCache.get(alpha.toString(), "1.2.0", checks::check);
            assertTrue(fourth.refreshing());
            assertEquals("1.2.0", fourth.body().get("current").getAsString());
            assertNotSame(third.body(), fourth.body());
            assertNotSame(UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"), fourth.body());
            assertEquals(2, checks.entered.get());

            checks.expectReturn();
            checks.release();
            assertTrue(checks.awaitReturned());
            waitUntil(() -> storedCurrent(alpha, "1.2.0", "1.3.0")
                    && !UpdateCheckCache.checkRunningForTests(alpha.toString(), "1.2.0"));
            assertNotSame(newer, UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"));
            newer.addProperty("current", "supplier-mutated");
            assertEquals("1.3.0", UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0").get("current").getAsString());

            checks.next.set(after);
            checks.arm();
            UpdateCheckCache.Answer again = UpdateCheckCache.get(alpha.toString(), "1.2.0", checks::check);
            assertTrue(again.refreshing());
            assertEquals("1.3.0", again.body().get("current").getAsString());
            assertNotSame(UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"), again.body());
            assertTrue(checks.awaitEntry());
            assertEquals(3, checks.entered.get());
            assertSame(checkThread, checks.thread);
        } finally {
            checks.release();
        }
        assertTrue(checks.awaitReturned());
        waitUntil(() -> storedCurrent(alpha, "1.2.0", "1.4.0")
                && !UpdateCheckCache.checkRunningForTests(alpha.toString(), "1.2.0"));
        assertNotSame(after, UpdateCheckCache.storedForTests(alpha.toString(), "1.2.0"));
    }

    @Test
    @Timeout(20)
    void aBackgroundSupplierThatThrowsKeepsTheStoredObject() throws Exception {
        Path dir = servers.resolve("throw-check");
        BlockingSupplier checks = new BlockingSupplier();
        JsonObject kept = check("current", "kept");
        checks.next.set(kept);
        UpdateCheckCache.Answer first = UpdateCheckCache.get(dir.toString(), "1.2.0", checks::check);
        assertFalse(first.refreshing());
        JsonObject stored = UpdateCheckCache.storedForTests(dir.toString(), "1.2.0");
        assertNotNull(stored);

        checks.fail.set(true);
        checks.expectReturn();
        UpdateCheckCache.Answer second = UpdateCheckCache.get(dir.toString(), "1.2.0", checks::check);
        assertTrue(second.refreshing());
        assertEquals("kept", second.body().get("current").getAsString());
        assertNotSame(stored, second.body());
        assertTrue(checks.awaitReturned());
        assertEquals(2, checks.entered.get());
        waitUntil(() -> !UpdateCheckCache.checkRunningForTests(dir.toString(), "1.2.0"));
        assertSame(stored, UpdateCheckCache.storedForTests(dir.toString(), "1.2.0"));
        assertEquals("kept", stored.get("current").getAsString());

        JsonObject rebuilt = check("current", "rebuilt");
        checks.fail.set(false);
        checks.next.set(rebuilt);
        checks.expectReturn();
        UpdateCheckCache.Answer third = UpdateCheckCache.get(dir.toString(), "1.2.0", checks::check);
        assertTrue(third.refreshing());
        assertEquals("kept", third.body().get("current").getAsString());
        assertTrue(checks.awaitReturned());
        assertEquals(3, checks.entered.get());
        waitUntil(() -> storedCurrent(dir, "1.2.0", "rebuilt")
                && !UpdateCheckCache.checkRunningForTests(dir.toString(), "1.2.0"));
        assertNotSame(stored, UpdateCheckCache.storedForTests(dir.toString(), "1.2.0"));
        assertEquals("rebuilt", UpdateCheckCache.storedForTests(dir.toString(), "1.2.0").get("current").getAsString());
    }

    private static JsonObject check(String key, String value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static boolean storedCurrent(Path dir, String version, String current) {
        JsonObject stored = UpdateCheckCache.storedForTests(dir.toString(), version);
        return stored != null && stored.has("current") && current.equals(stored.get("current").getAsString());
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
        private volatile boolean block;
        private volatile CountDownLatch enteredBlock = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(1);
        private volatile CountDownLatch returned = new CountDownLatch(1);
        private volatile Thread thread;
        private volatile Thread caller;

        JsonObject check() throws Exception {
            int n = entered.incrementAndGet();
            Thread current = Thread.currentThread();
            thread = current;
            if (n == 1) {
                caller = current;
            }
            try {
                if (fail.get()) {
                    enteredBlock.countDown();
                    throw new IOException("check failed");
                }
                if (block) {
                    enteredBlock.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("check was not released");
                    }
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
