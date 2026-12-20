package dev.mcstatus.watchtower.core.util;

/**
 * The one answer to "am I on the game's server thread?".
 *
 * <p>The loader binds the real server thread when the server starts and unbinds it when the
 * server stops. Until then nothing is the server thread: a thread that only carries the name
 * {@code "Server thread"} does not count. Log parsing that reads that name in log lines is a
 * separate concern and does not use this class.
 */
public final class ServerThread {

    private static volatile Thread bound;

    private ServerThread() {
    }

    /** Called by the loader at server start, with the game's server thread. */
    public static void bind(Thread thread) {
        bound = thread;
    }

    /** True only on the thread passed to {@link #bind(Thread)}, while it stays bound. */
    public static boolean isCurrent() {
        Thread t = bound;
        return t != null && t == Thread.currentThread();
    }

    /** Throws unless the caller is on the server thread. {@code what} names the call in the message. */
    public static void requireCurrent(String what) {
        if (!isCurrent()) {
            throw new IllegalStateException(what + " must run on the server thread");
        }
    }

    /** Called by the loader as the last step of server stop. */
    public static void unbind() {
        bound = null;
    }
}
