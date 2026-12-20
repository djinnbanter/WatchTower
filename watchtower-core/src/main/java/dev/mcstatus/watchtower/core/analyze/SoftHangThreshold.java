package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

/**
 * Effective soft-hang stall threshold vs vanilla {@code max-tick-time}.
 */
public final class SoftHangThreshold {

    private SoftHangThreshold() {
    }

    /**
     * @param maxTickTimeMs from server.properties; use -1 when disabled; missing → treat as 60000 at call site
     * @param softHangSeconds conf base when watchdog is disabled
     * @param limits floor and watchdog lead, from the rulebook limits
     */
    public static int effectiveSeconds(long maxTickTimeMs, int softHangSeconds, LimitResolver limits) {
        int base = Math.max(1, softHangSeconds);
        if (maxTickTimeMs < 0) {
            return base;
        }
        long sec = maxTickTimeMs / 1000L;
        long adjusted = sec - (long) limits.value("limit.hang.watchdog_lead_seconds");
        return (int) Math.max((long) limits.value("limit.hang.floor_seconds"), adjusted);
    }
}
