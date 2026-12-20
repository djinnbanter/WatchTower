package dev.mcstatus.watchtower;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps failed sign-ins from flooding the audit log. Failures from one address inside a one-minute window become
 * one audit row with a count, written when the window ends. The name on the row is the first one tried, with
 * control characters removed and cut to {@link #MAX_NAME_CHARS}.
 */
final class FailedLoginAudit {
    static final long WINDOW_SECONDS = 60;
    static final int MAX_NAME_CHARS = 64;
    static final int MAX_ADDRESSES = 10_000;

    private record Pending(long startedAt, String username, int count) {
    }

    /** Writes one finished row. */
    interface Sink {
        void write(String username, String ip, int count);
    }

    private final Sink sink;
    private final Map<String, Pending> byIp = new ConcurrentHashMap<>();

    FailedLoginAudit(Sink sink) {
        this.sink = sink;
    }

    void record(String ip, String username, long nowEpochSecond) {
        String key = ip == null ? "unknown" : ip;
        List<Object[]> finished = new ArrayList<>(1);
        byIp.compute(key, (k, pending) -> {
            if (pending != null && nowEpochSecond - pending.startedAt() >= WINDOW_SECONDS) {
                finished.add(new Object[] {pending.username(), pending.count()});
                pending = null;
            }
            return pending == null
                    ? new Pending(nowEpochSecond, clean(username), 1)
                    : new Pending(pending.startedAt(), pending.username(), pending.count() + 1);
        });
        for (Object[] row : finished) {
            sink.write((String) row[0], key, (Integer) row[1]);
        }
        if (byIp.size() > MAX_ADDRESSES) {
            flushAll();
        }
    }

    /** Writes the rows whose window has ended. */
    void flush(long nowEpochSecond) {
        for (String ip : byIp.keySet()) {
            Pending[] taken = new Pending[1];
            byIp.computeIfPresent(ip, (k, pending) -> {
                if (nowEpochSecond - pending.startedAt() >= WINDOW_SECONDS) {
                    taken[0] = pending;
                    return null;
                }
                return pending;
            });
            if (taken[0] != null) {
                sink.write(taken[0].username(), ip, taken[0].count());
            }
        }
    }

    /** Writes every open row now (server stop, and tests). */
    void flushAll() {
        for (String ip : byIp.keySet()) {
            Pending taken = byIp.remove(ip);
            if (taken != null) {
                sink.write(taken.username(), ip, taken.count());
            }
        }
    }

    static String clean(String username) {
        if (username == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(username.length(), MAX_NAME_CHARS));
        for (int i = 0; i < username.length() && sb.length() < MAX_NAME_CHARS; i++) {
            char c = username.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }
}
