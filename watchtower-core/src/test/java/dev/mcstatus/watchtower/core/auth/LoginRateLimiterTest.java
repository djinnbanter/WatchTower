package dev.mcstatus.watchtower.core.auth;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginRateLimiterTest {

    @Test
    void blocksAfterMaxFailures() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        String ip = "127.0.0.1";
        for (int i = 0; i < LoginRateLimiter.MAX_FAILURES - 1; i++) {
            limiter.recordFailure(ip, "boss");
            assertFalse(limiter.isBlocked(ip, "boss"));
        }
        limiter.recordFailure(ip, "boss");
        assertTrue(limiter.isBlocked(ip, "boss"));
        limiter.recordSuccess(ip, "boss");
        assertFalse(limiter.isBlocked(ip, "boss"));
    }

    @Test
    void viewerSuccessDoesNotClearOwnerFailures() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        String ip = "10.0.0.1";
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(ip, "owner");
        }
        limiter.recordSuccess(ip, "viewer");
        limiter.recordFailure(ip, "owner");
        assertTrue(limiter.isBlocked(ip, "owner"));
        // the shared address stays counted too: another name from the same address is held back
        assertTrue(limiter.isBlocked(ip, "someone-else"));
    }

    @Test
    void accountBlockedAcrossIps() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < LoginRateLimiter.MAX_FAILURES; i++) {
            limiter.recordFailure("10.0.0." + i, "Boss");
        }
        assertTrue(limiter.isBlocked("10.9.9.9", "boss"));
        assertTrue(limiter.isBlocked("10.9.9.9", "  BOSS "));
        assertFalse(limiter.isBlocked("10.9.9.9", "other"));
    }

    @Test
    void namesThatDoNotExistAreCountedToo() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < LoginRateLimiter.MAX_FAILURES; i++) {
            limiter.recordFailure("10.1.1." + i, "no-such-user");
        }
        assertTrue(limiter.isBlocked("10.2.2.2", "no-such-user"));
    }

    @Test
    void successClearsAnIpWhenOnlyThatNameFailedFromIt() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("10.0.0.5", "boss");
        }
        limiter.recordSuccess("10.0.0.5", "boss");
        limiter.recordFailure("10.0.0.5", "boss");
        assertFalse(limiter.isBlocked("10.0.0.5", "boss"));
        assertFalse(limiter.isBlocked("10.0.0.5", "other"));
    }

    @Test
    void concurrentFailuresDoNotThrow() throws Exception {
        LoginRateLimiter limiter = new LoginRateLimiter();
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> all = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            Thread thread = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 100; i++) {
                        limiter.recordFailure("192.168.0.1", "user" + (i % 3));
                        limiter.isBlocked("192.168.0.1", "user0");
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                } finally {
                    done.countDown();
                }
            });
            all.add(thread);
            thread.start();
        }
        start.countDown();
        done.await();
        assertNull(failure.get());
        assertTrue(limiter.isBlocked("192.168.0.1", "user0"));
    }

    @Test
    void sweepRemovesIdleKeys() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        limiter.recordFailure("10.0.0.1", "a");
        limiter.recordFailure("10.0.0.2", "b");
        assertEquals(2, limiter.ipKeyCount());
        assertEquals(2, limiter.accountKeyCount());
        long now = Instant.now().getEpochSecond();
        limiter.sweep(now);
        assertEquals(2, limiter.ipKeyCount());
        limiter.sweep(now + LoginRateLimiter.WINDOW_SECONDS + 5);
        assertEquals(0, limiter.ipKeyCount());
        assertEquals(0, limiter.accountKeyCount());
    }

    @Test
    void mapCapped() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        for (int i = 0; i <= LoginRateLimiter.MAX_KEYS; i++) {
            limiter.recordFailure("ip-" + i, "user-" + i);
        }
        assertEquals(LoginRateLimiter.MAX_KEYS, limiter.ipKeyCount());
        assertEquals(LoginRateLimiter.MAX_KEYS, limiter.accountKeyCount());
    }

    @Test
    void newestKeySurvivesTheCapWhenManyShareASecond() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        // every failure lands in the same second, so all keys tie on age
        for (int i = 0; i < LoginRateLimiter.MAX_KEYS; i++) {
            limiter.recordFailure("ip-" + i, "user-" + i);
        }
        limiter.recordFailure("ip-newest", "user-newest");
        assertEquals(LoginRateLimiter.MAX_KEYS, limiter.ipKeyCount());
        assertEquals(LoginRateLimiter.MAX_KEYS, limiter.accountKeyCount());
        for (int i = 0; i < LoginRateLimiter.MAX_FAILURES - 1; i++) {
            limiter.recordFailure("ip-newest", "user-newest");
        }
        assertTrue(limiter.isBlocked("ip-newest", "other"), "the newest address kept its failures");
        assertTrue(limiter.isBlocked("other-ip", "user-newest"), "the newest account kept its failures");
    }

    @Test
    void longNamesAreCutBeforeTheyAreKept() {
        LoginRateLimiter limiter = new LoginRateLimiter();
        String huge = "x".repeat(5000);
        for (int i = 0; i < LoginRateLimiter.MAX_FAILURES; i++) {
            limiter.recordFailure("10.0.0." + i, huge + i);
        }
        assertTrue(limiter.isBlocked("10.9.9.9", huge));
    }
}
