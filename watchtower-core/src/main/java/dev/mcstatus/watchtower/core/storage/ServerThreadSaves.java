package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;

/**
 * Marks the current thread as a known server-thread saver, so a SQLite record save on it does not log the
 * "ran on the server thread" warning. The mark is per thread and nests.
 */
public final class ServerThreadSaves {

    private static final ThreadLocal<Boolean> ALLOWED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private ServerThreadSaves() {
    }

    public static boolean allowed() {
        return ALLOWED.get();
    }

    public static void run(String reason, IoRunnable body) throws IOException {
        call(reason, () -> {
            body.run();
            return null;
        });
    }

    /** {@code reason} is for the reader of the call site; it is not logged. */
    public static <T> T call(String reason, IoCallable<T> body) throws IOException {
        boolean previous = ALLOWED.get();
        ALLOWED.set(Boolean.TRUE);
        try {
            return body.call();
        } finally {
            if (previous) {
                ALLOWED.set(Boolean.TRUE);
            } else {
                ALLOWED.remove();
            }
        }
    }
}
