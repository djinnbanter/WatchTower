package dev.mcstatus.watchtower.core.auth;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Wrong-code counting for 2FA sign-in, in memory. Five failures in 15 minutes on one session, or ten on one
 * account, trip a limit. Callers pass the time, so tests need no real clock. Memory stays bounded: old entries
 * are dropped as new failures arrive, and each map holds at most {@link #MAX_TRACKED} keys.
 */
public final class TotpAttempts {
    public static final long WINDOW_SECONDS = 15 * 60;
    public static final int SESSION_LIMIT = 5;
    public static final int ACCOUNT_LIMIT = 10;
    static final int MAX_TRACKED = 1024;

    private final Map<String, Deque<Long>> bySession = new HashMap<>();
    private final Map<String, Deque<Long>> byAccount = new HashMap<>();
    private final Map<String, Long> lockedUntil = new HashMap<>();

    public synchronized void recordFailure(String sessionId, String accountId, long now) {
        record(bySession, sessionId, now);
        record(byAccount, accountId, now);
        if (accountId != null && count(byAccount, accountId, now) >= ACCOUNT_LIMIT) {
            // Fixed lock: 15 minutes from the failure that tripped the limit.
            lockedUntil.put(accountId, now + WINDOW_SECONDS);
            byAccount.remove(accountId);
            if (lockedUntil.size() > MAX_TRACKED) {
                lockedUntil.values().removeIf(until -> until <= now);
            }
        }
    }

    public synchronized boolean sessionExhausted(String sessionId, long now) {
        return count(bySession, sessionId, now) >= SESSION_LIMIT;
    }

    public synchronized boolean accountLocked(String accountId, long now) {
        Long until = lockedUntil.get(accountId);
        if (until == null) {
            return false;
        }
        if (until <= now) {
            lockedUntil.remove(accountId);
            return false;
        }
        return true;
    }

    public synchronized void clear(String sessionId) {
        if (sessionId != null) {
            bySession.remove(sessionId);
        }
    }

    synchronized int trackedSessions() {
        return bySession.size();
    }

    synchronized int trackedAccounts() {
        return byAccount.size();
    }

    private static void record(Map<String, Deque<Long>> map, String key, long now) {
        if (key == null) {
            return;
        }
        if (map.size() >= MAX_TRACKED && !map.containsKey(key)) {
            sweep(map, now);
            if (map.size() >= MAX_TRACKED) {
                // Still full of live entries: drop one so the map never grows past the cap.
                Iterator<String> it = map.keySet().iterator();
                it.next();
                it.remove();
            }
        }
        Deque<Long> times = map.computeIfAbsent(key, k -> new ArrayDeque<>());
        prune(times, now);
        times.addLast(now);
    }

    private static int count(Map<String, Deque<Long>> map, String key, long now) {
        if (key == null) {
            return 0;
        }
        Deque<Long> times = map.get(key);
        if (times == null) {
            return 0;
        }
        prune(times, now);
        if (times.isEmpty()) {
            map.remove(key);
        }
        return times.size();
    }

    private static void prune(Deque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_SECONDS) {
            times.pollFirst();
        }
    }

    private static void sweep(Map<String, Deque<Long>> map, long now) {
        Iterator<Map.Entry<String, Deque<Long>>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Deque<Long> times = it.next().getValue();
            prune(times, now);
            if (times.isEmpty()) {
                it.remove();
            }
        }
    }
}
