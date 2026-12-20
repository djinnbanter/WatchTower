package dev.mcstatus.watchtower.core.ops.issues;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Trims the list of closed issue rows. Only resolved rows are ever removed: first the ones closed longer ago
 * than the admin's keep days, then, if the list is still over the row cap, the oldest resolved ones. Open,
 * reviewed and suppressed rows stay whatever the size. The age trim runs only when the limits were read from the
 * conf; the cap is the book's own and always applies.
 */
public final class IssuePrune {

    private static final Logger LOG = Logger.getLogger(IssuePrune.class.getName());

    static final String KEEP_DAYS_LIMIT = "limit.issue.keep_resolved_days";
    static final String MAX_ROWS_LIMIT = "limit.issue.max_rows";

    public static final int MIN_KEEP_DAYS = 0;
    public static final int MAX_KEEP_DAYS = 3650;
    public static final int DEFAULT_MAX_ROWS = 500;

    /** Legacy presets kept for compatibility; any integer from 0 to 3650 is now valid (0 means keep until full). */
    public static final List<Integer> ALLOWED_KEEP_DAYS = List.of(7, 30, 90, 0);

    /** Returns true when {@code days} is a whole number between 0 (keep until full) and 3650. */
    public static boolean isValidKeepDays(int days) {
        return days >= MIN_KEEP_DAYS && days <= MAX_KEEP_DAYS;
    }

    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private IssuePrune() {
    }

    /**
     * The days to keep closed rows: 0 means never prune by age, 1..3650 keeps that many days.
     * Any other value reads as the built-in default and logs one warning per bad value.
     */
    static int keepDays(LimitResolver limits) {
        double v = limits.value(KEEP_DAYS_LIMIT);
        double builtin = RulebookService.builtinBook().limitDefs().get(KEEP_DAYS_LIMIT).value();
        if (Double.isNaN(v)) {
            return (int) builtin;
        }
        if (v == Math.rint(v) && isValidKeepDays((int) v)) {
            return (int) v;
        }
        if (WARNED.add(Double.toString(v))) {
            LOG.warning("ISSUE_KEEP_RESOLVED_DAYS must be a whole number from 0 to " + MAX_KEEP_DAYS
                    + " (0 keeps until full). Got " + v + "; using " + (int) builtin + ".");
        }
        return (int) builtin;
    }

    static List<IssuesLiveRecord> prune(List<IssuesLiveRecord> rows, Instant now, LimitResolver limits) {
        // The keep setting is the admin's. Unread (no conf yet), the age trim waits: it never falls back to
        // deleting on the default.
        int keepDays = limits.confRead() ? keepDays(limits) : 0;
        double max = limits.value(MAX_ROWS_LIMIT);
        int maxRows = Double.isNaN(max) ? -1 : (int) max;
        return prune(rows, now, keepDays, maxRows);
    }

    /** Prunes resolved rows using explicit {@code keepResolvedDays} (0 = keep until full) and {@code maxRows} (&lt;=0 = no cap). */
    public static List<IssuesLiveRecord> prune(
            List<IssuesLiveRecord> rows, Instant now, int keepResolvedDays, int maxRows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<IssuesLiveRecord> cur = new ArrayList<>(rows);
        if (keepResolvedDays > 0) {
            Instant cutoff = now.minusSeconds(keepResolvedDays * 86400L);
            cur.removeIf(r -> isResolved(r) && closedBefore(r, cutoff));
        }
        if (maxRows <= 0) {
            return cur;
        }
        int excess = cur.size() - maxRows;
        if (excess <= 0) {
            return cur;
        }
        // Oldest first; a row with no readable close time counts as the oldest.
        List<IssuesLiveRecord> byAge = cur.stream().filter(IssuePrune::isResolved)
                .sorted(Comparator.comparing(IssuePrune::closedAt)).toList();
        for (int i = 0; i < Math.min(excess, byAge.size()); i++) {
            cur.remove(byAge.get(i));
        }
        return cur;
    }

    /** Returns how many resolved rows would be removed under {@code keepResolvedDays} and {@code maxRows}. */
    public static int countWouldRemove(
            List<IssuesLiveRecord> rows, Instant now, int keepResolvedDays, int maxRows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        List<IssuesLiveRecord> kept = prune(rows, effectiveNow, keepResolvedDays, maxRows);
        return Math.max(0, rows.size() - kept.size());
    }

    private static boolean isResolved(IssuesLiveRecord r) {
        return IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(r.status());
    }

    private static Instant closedAt(IssuesLiveRecord r) {
        Instant t = Pass.tryParse(r.resolvedAt());
        return t != null ? t : Instant.MIN;
    }

    /** A row with no readable close time is not aged out; only the cap can remove it. */
    private static boolean closedBefore(IssuesLiveRecord r, Instant cutoff) {
        Instant t = Pass.tryParse(r.resolvedAt());
        return t != null && t.isBefore(cutoff);
    }
}
