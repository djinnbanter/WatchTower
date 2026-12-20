package dev.mcstatus.watchtower.core.collect;

/**
 * Cuts a log line before regex scans. Some mods dump whole NBT trees on one line (80 KB and more), and running
 * every log pattern over that can stall a report for minutes. Fatal and error lines are short, so the first
 * 4,096 characters keep everything the scans look for.
 */
public final class LogLineCap {

    /** The longest line the scans read. */
    public static final int MAX = 4096;

    private LogLineCap() {}

    /** The line itself when it fits, otherwise its first {@link #MAX} characters. */
    public static String cap(String line) {
        if (line == null || line.length() <= MAX) {
            return line;
        }
        return line.substring(0, MAX);
    }

    /** True when {@link #cap} would cut this line. */
    public static boolean isCut(String line) {
        return line != null && line.length() > MAX;
    }
}
