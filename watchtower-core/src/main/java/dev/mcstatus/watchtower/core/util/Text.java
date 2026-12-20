package dev.mcstatus.watchtower.core.util;

import java.util.Locale;

/** Text helpers that give the same answer on every host locale (a Turkish "I" must still lower to "i"). */
public final class Text {

    private Text() {
    }

    public static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    public static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    public static String format(String fmt, Object... args) {
        return String.format(Locale.ROOT, fmt, args);
    }

    public static String fmt0(double v) {
        return String.format(Locale.ROOT, "%.0f", v);
    }

    public static String fmt1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    public static String fmt2(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
