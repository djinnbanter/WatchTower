package dev.mcstatus.watchtower.core.backup.source;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Whether a cloud source says "ok" right now, so the "no recent backup" issue can count it as a recent backup. It
 * holds the time of the last ok result and judges the age when it is read, so a check that stopped running cannot
 * keep an issue hidden: once that result is older than {@link #MAX_AGE} the cover is gone, whatever the job does.
 * It is empty while the gate is off and before the first result. One process holds one server, so this is a single
 * value; it is thread safe and {@link #clear()} resets it for tests.
 */
public final class BackupCloudCover {

    /** An ok result counts for this long after it was made. */
    public static final Duration MAX_AGE = Duration.ofHours(48);

    private static final AtomicReference<Instant> OK_AT = new AtomicReference<>();

    private BackupCloudCover() {
    }

    /** True when the last ok result was made no more than {@link #MAX_AGE} before {@code now}. */
    public static boolean isOk(Instant now) {
        Instant at = OK_AT.get();
        return at != null && !at.isBefore(now.minus(MAX_AGE));
    }

    /** Takes the cover from the saved results: the newest ok last result, or nothing when no source is ok. */
    public static void update(Map<String, BackupSourceStore.Entry> entries) {
        OK_AT.set(newestOk(entries));
    }

    /** Drops the cover: the gate is off, the source is off or removed. */
    public static void clear() {
        OK_AT.set(null);
    }

    /** The check time of the newest source whose last result is {@code ok}, or null. */
    static Instant newestOk(Map<String, BackupSourceStore.Entry> entries) {
        Instant best = null;
        for (BackupSourceStore.Entry e : entries.values()) {
            SourceResult r = e.last();
            if (SourceResult.OK.equals(r.state()) && r.checkedAt() != null) {
                Instant at;
                try {
                    at = Instant.parse(r.checkedAt());
                } catch (java.time.format.DateTimeParseException bad) {
                    continue;
                }
                if (best == null || at.isAfter(best)) {
                    best = at;
                }
            }
        }
        return best;
    }
}
