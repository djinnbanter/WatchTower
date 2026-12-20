package dev.mcstatus.watchtower.core.util;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Turns a failure into text safe to show in the browser: a file error never carries its path or class name. */
public final class PlainErrors {

    /** A cause chain longer than this, or one that loops, is not followed further. */
    private static final int MAX_HOPS = 10;

    private PlainErrors() {
    }

    /**
     * Plain words for a file problem anywhere in the cause chain (any IOException, wrapped or not). Otherwise the
     * throwable's message when it holds no path, else {@code fallback}, else a generic line.
     */
    public static String forBrowser(Throwable t, String fallback) {
        int hops = 0;
        for (Throwable c = t; c != null && hops < MAX_HOPS; c = c.getCause(), hops++) {
            if (c instanceof IOException || c instanceof UncheckedIOException) {
                return RulebookText.say("text.common.file_read_failed", RulebookText.values());
            }
        }
        Throwable cause = t == null ? null : (t.getCause() != null ? t.getCause() : t);
        if (cause != null && safe(cause.getMessage())) {
            return cause.getMessage();
        }
        if (t != null && safe(t.getMessage())) {
            return t.getMessage();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback;
        }
        return RulebookText.say("text.common.error_generic", RulebookText.values());
    }

    /** A message is shown only when it is not blank and does not look like it names a file path. */
    private static boolean safe(String message) {
        return message != null && !message.isBlank()
                && message.indexOf('/') < 0 && message.indexOf('\\') < 0 && !message.matches("(?s).*\\b[A-Za-z]:.*");
    }
}
