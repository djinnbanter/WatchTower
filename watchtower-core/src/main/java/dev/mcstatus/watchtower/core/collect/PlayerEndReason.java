package dev.mcstatus.watchtower.core.collect;

import java.util.List;
import java.util.Locale;

/** Turns the words after "lost connection:" into one of four reasons a session ended. */
public final class PlayerEndReason {

    public static final String LEFT = "left";
    public static final String TIMED_OUT = "timed_out";
    public static final String KICKED = "kicked";
    public static final String TURNED_AWAY = "turned_away";

    private static final List<String> TIMED_OUT_WORDS = List.of(
            "timed out", "timeout", "internal exception", "connection reset", "connection closed",
            "broken pipe", "io.netty");
    private static final List<String> KICKED_WORDS = List.of(
            "kicked", "banned", "flying is not enabled", "you have been", "idle for too long", "multiplayer.disconnect");
    private static final List<String> REFUSAL_WORDS = List.of(
            "not whitelisted", "whitelist", "server is full", "failed to connect", "incompatible mod",
            "mismatched", "banned from this server", "outdated client", "outdated server");

    private PlayerEndReason() {
    }

    /** {@code left}, {@code timed_out} or {@code kicked}. Anything else a server says reads as a plain leave. */
    public static String classify(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (containsAny(t, TIMED_OUT_WORDS)) {
            return TIMED_OUT;
        }
        if (containsAny(t, KICKED_WORDS)) {
            return KICKED;
        }
        return LEFT;
    }

    /** True when the text says the server refused the player at the door. */
    public static boolean isRefusal(String text) {
        return text != null && containsAny(text.toLowerCase(Locale.ROOT), REFUSAL_WORDS);
    }

    private static boolean containsAny(String t, List<String> words) {
        for (String w : words) {
            if (t.contains(w)) {
                return true;
            }
        }
        return false;
    }
}
