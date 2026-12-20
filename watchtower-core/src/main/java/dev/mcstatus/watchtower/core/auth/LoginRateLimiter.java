package dev.mcstatus.watchtower.core.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sign-in attempt limits by address and by account name. A person is held back when either count reaches
 * {@link #MAX_FAILURES} inside {@link #WINDOW_SECONDS}. Names that do not exist are counted too, so guessing names
 * costs the same as guessing passwords. This is separate from the 2FA code counter ({@code TotpAttempts}).
 */
public final class LoginRateLimiter {
    public static final int MAX_FAILURES = 5;
    public static final long WINDOW_SECONDS = 15 * 60;
    /** Each map keeps at most this many keys; past that the key with the oldest last failure goes. */
    public static final int MAX_KEYS = 10_000;
    /** Names are cut to this length before they are used as a key, so a huge name costs no memory. */
    static final int MAX_NAME_CHARS = 64;
    /** One key never keeps more than this many failures; older ones are dropped. */
    private static final int MAX_LIST = 50;

    private record Failure(long at, String name) {
    }

    private final Map<String, List<Failure>> failuresByIp = new ConcurrentHashMap<>();
    private final Map<String, List<Failure>> failuresByAccount = new ConcurrentHashMap<>();
    private final Object evictLock = new Object();

    public boolean isBlocked(String ip, String username) {
        long now = Instant.now().getEpochSecond();
        String account = accountKey(username);
        return countInWindow(failuresByIp.get(ipKey(ip)), now) >= MAX_FAILURES
                || countInWindow(failuresByAccount.get(account), now) >= MAX_FAILURES;
    }

    public void recordFailure(String ip, String username) {
        long now = Instant.now().getEpochSecond();
        String account = accountKey(username);
        add(failuresByIp, ipKey(ip), new Failure(now, account), now);
        add(failuresByAccount, account, new Failure(now, account), now);
    }

    /**
     * Clears that account's count. The address count is cleared only when no other name failed from it inside the
     * window, so a viewer who signs in cannot wipe the failures against the owner from the same address.
     */
    public void recordSuccess(String ip, String username) {
        long now = Instant.now().getEpochSecond();
        String account = accountKey(username);
        failuresByAccount.remove(account);
        failuresByIp.computeIfPresent(ipKey(ip), (key, list) -> {
            for (Failure f : list) {
                if (f.at() >= now - WINDOW_SECONDS && !f.name().equals(account)) {
                    return list;
                }
            }
            return null;
        });
    }

    /**
     * Forgets the failures counted against one account name. The console password reset uses it, so an owner who
     * is being kept out can get back in. The address counts stay as they are.
     */
    public void clearAccount(String username) {
        failuresByAccount.remove(accountKey(username));
    }

    /** Removes keys with no failure left inside the window. Called about once a minute. */
    public void sweep(long nowEpochSecond) {
        sweepMap(failuresByIp, nowEpochSecond);
        sweepMap(failuresByAccount, nowEpochSecond);
    }

    int ipKeyCount() {
        return failuresByIp.size();
    }

    int accountKeyCount() {
        return failuresByAccount.size();
    }

    private void add(Map<String, List<Failure>> map, String key, Failure failure, long now) {
        // The stored list is never changed in place: compute swaps in a new immutable copy.
        map.compute(key, (k, list) -> {
            List<Failure> next = new ArrayList<>();
            if (list != null) {
                for (Failure f : list) {
                    if (f.at() >= now - WINDOW_SECONDS) {
                        next.add(f);
                    }
                }
            }
            next.add(failure);
            while (next.size() > MAX_LIST) {
                next.remove(0);
            }
            return List.copyOf(next);
        });
        if (map.size() > MAX_KEYS) {
            synchronized (evictLock) {
                while (map.size() > MAX_KEYS) {
                    String oldest = null;
                    long oldestAt = Long.MAX_VALUE;
                    for (Map.Entry<String, List<Failure>> e : map.entrySet()) {
                        if (e.getKey().equals(key)) {
                            // the key just added is never the one thrown out
                            continue;
                        }
                        List<Failure> list = e.getValue();
                        long last = list.isEmpty() ? Long.MIN_VALUE : list.get(list.size() - 1).at();
                        if (last < oldestAt) {
                            oldestAt = last;
                            oldest = e.getKey();
                        }
                    }
                    if (oldest == null) {
                        break;
                    }
                    map.remove(oldest);
                }
            }
        }
    }

    private static void sweepMap(Map<String, List<Failure>> map, long now) {
        long cutoff = now - WINDOW_SECONDS;
        for (String key : map.keySet()) {
            map.computeIfPresent(key, (k, list) -> {
                for (Failure f : list) {
                    if (f.at() >= cutoff) {
                        return list;
                    }
                }
                return null;
            });
        }
    }

    private static int countInWindow(List<Failure> list, long now) {
        if (list == null) {
            return 0;
        }
        int count = 0;
        for (Failure f : list) {
            if (f.at() >= now - WINDOW_SECONDS) {
                count++;
            }
        }
        return count;
    }

    private static String ipKey(String ip) {
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }

    private static String accountKey(String username) {
        String name = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return name.length() > MAX_NAME_CHARS ? name.substring(0, MAX_NAME_CHARS) : name;
    }
}
