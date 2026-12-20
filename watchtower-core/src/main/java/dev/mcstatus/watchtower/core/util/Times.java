package dev.mcstatus.watchtower.core.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

/**
 * One seam for time. Machine stamps are UTC ISO ({@link #iso}). Text a person reads, and local-time file name
 * stamps, are cut in {@link #displayZone()}, which is the system zone (there is no conf key). Date patterns come
 * from {@link #pattern} so the host locale never changes a name or a number. Log parsing keeps the log's own zone rule.
 */
public final class Times {

    private static final DateTimeFormatter DISPLAY = pattern("yyyy-MM-dd HH:mm:ss");

    private Times() {
    }

    /** The zone for display text and file name stamps. Read each call, so a zone change shows at once. */
    public static ZoneId displayZone() {
        return ZoneId.systemDefault();
    }

    /** A formatter that ignores the host locale. */
    public static DateTimeFormatter pattern(String pattern) {
        return DateTimeFormatter.ofPattern(pattern, Locale.ROOT);
    }

    /** A formatter with a fixed locale, for logs whose month names are English. */
    public static DateTimeFormatter pattern(String pattern, Locale locale) {
        return DateTimeFormatter.ofPattern(pattern, locale);
    }

    /** "yyyy-MM-dd HH:mm:ss" in the display zone. */
    public static String display(Instant t) {
        return DISPLAY.format(t.atZone(displayZone()));
    }

    /** Machine stamp: UTC ISO-8601 with a Z. */
    public static String iso(Instant t) {
        return DateTimeFormatter.ISO_INSTANT.format(t);
    }

    /** Reads any stamp {@link TimeParse#parseTime} accepts; unreadable text is empty. */
    public static Optional<Instant> parseIso(String s) {
        return Optional.ofNullable(TimeParse.parseTime(s));
    }
}
