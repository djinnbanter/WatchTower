package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.Locale;

/**
 * The two backup clocks (R17), shared by the heartbeat reader and the folder scan. A backup time more than
 * five minutes ahead of the server clock has an unknown age; a smaller lead counts as now. A job that has run
 * longer than {@code limit.backup.running_max_hours} is flagged stale but keeps its running status.
 */
public final class BackupClock {

    static final String RUNNING_MAX_LIMIT = "limit.backup.running_max_hours";
    /** How far a backup time may lead the server clock before its age counts as unknown. */
    static final long AHEAD_TOLERANCE_MS = 5L * 60_000L;
    private static final double RUNNING_MAX_FALLBACK_HOURS = 12.0;

    private BackupClock() {
    }

    /** True when the backup time leads the clock by more than five minutes. {@code ageMs} is clock minus backup time. */
    public static boolean isAhead(long ageMs) {
        return ageMs < -AHEAD_TOLERANCE_MS;
    }

    /** The age in milliseconds, never negative: a lead of five minutes or less counts as now. */
    public static long clampedAgeMs(long ageMs) {
        return Math.max(0L, ageMs);
    }

    /** Marks the row's age unknown: the flag and the clock sentence, and no age numbers. */
    public static void markAgeUnknown(JsonObject row, boolean setDetail) {
        row.addProperty("age_unknown", true);
        row.remove("age_days");
        row.remove("age_hours");
        if (setDetail) {
            row.addProperty("detail", RulebookText.say("text.common.backup_clock_ahead", RulebookText.values()));
        }
    }

    public static double runningMaxHours(LimitResolver limits) {
        LimitResolver l = limits != null ? limits : LimitResolver.bookOnly(RulebookService.builtin().current());
        double v = l.value(RUNNING_MAX_LIMIT);
        return Double.isNaN(v) || v <= 0 ? RUNNING_MAX_FALLBACK_HOURS : v;
    }

    public static String runningTooLongText(double hours, double limit) {
        return RulebookText.say("text.common.backup_running_too_long",
                RulebookText.values("hours", fmtHours(hours), "limit", fmtHours(limit)));
    }

    /** One decimal at most, no trailing ".0": 13, 13.5. */
    private static String fmtHours(double h) {
        double r = Math.round(h * 10.0) / 10.0;
        return r == Math.rint(r) ? Long.toString((long) r) : String.format(Locale.US, "%.1f", r);
    }
}
