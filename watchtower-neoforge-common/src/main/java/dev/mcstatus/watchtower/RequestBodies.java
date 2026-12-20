package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.collect.SparkBytebinImport;
import dev.mcstatus.watchtower.core.config.ModConfigService;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Reads a request body up to a size limit. Nothing in the dashboard reads a body without one, so a client cannot make
 * the server hold an endless body in memory.
 */
public final class RequestBodies {

    /** Sign-in, 2FA and other auth forms. */
    public static final int AUTH = 4 * 1024;
    /** Settings, acks and other small JSON. */
    public static final int JSON = 64 * 1024;
    /** A mod config file save. */
    public static final int CONFIG = 1024 * 1024;
    /** A raw file upload that has no tighter limit of its own. */
    public static final int UPLOAD = 32 * 1024 * 1024;
    /** A webhook ping and other tiny bodies. */
    public static final int SMALL = 16 * 1024;
    /** A mod config save: the file text, escaped inside JSON, can be twice as long as the file. */
    public static final int CONFIG_SAVE = 2 * ModConfigService.MAX_CONTENT_BYTES + 64 * 1024;
    /** A Spark profile upload. */
    public static final int SPARK_UPLOAD = SparkBytebinImport.MAX_DOWNLOAD_BYTES;

    private static final long DRAIN_MAX_BYTES = 1024 * 1024;
    private static final long DRAIN_MAX_NANOS = 2_000_000_000L;

    private RequestBodies() {
    }

    /** The body is bigger than the limit for its route. {@code AnswerAlwaysFilter} turns it into a 413. */
    public static final class TooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooLarge(int maxBytes) {
            super("Request body is over " + maxBytes + " bytes", null, false, false);
        }
    }

    /**
     * Reads the whole body. A declared {@code Content-Length} over the limit is refused before any byte is read; a
     * body with no honest length is read at most {@code maxBytes + 1} bytes.
     */
    public static byte[] read(HttpExchange ex, int maxBytes) throws IOException {
        String declared = ex.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                if (Long.parseLong(declared.trim()) > maxBytes) {
                    throw new TooLarge(maxBytes);
                }
            } catch (NumberFormatException ignored) {
                // a bad length is not trusted either way; the read below still stops at the limit
            }
        }
        byte[] bytes = ex.getRequestBody().readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
            throw new TooLarge(maxBytes);
        }
        return bytes;
    }

    /** {@link #read} as UTF-8 text. */
    public static String readString(HttpExchange ex, int maxBytes) throws IOException {
        return new String(read(ex, maxBytes), StandardCharsets.UTF_8);
    }

    /**
     * Throws away what the client is still sending, so a client that was told "too large" can finish its send and read
     * the answer instead of getting a reset. It reads for real (blocking) until the declared {@code Content-Length}
     * has arrived, the body ends, or 1 MiB has been taken. The JDK stream cannot be asked how much is waiting: its
     * {@code available()} only reports the small internal buffer and stays at 0 after the first read, so polling it
     * drains nothing. Reading is the only way to take the bytes.
     * <p>
     * Only {@link #sendTooLarge} calls this, inside its {@link DrainGuard}: about 2 seconds in all, which covers
     * the answer and both closes too. When the drain stops at 1 MiB with more still to come, the JDK reads up to
     * 64 KiB of that on close, with no time limit of its own.
     */
    private static void takeBody(HttpExchange ex) {
        long expected = declaredLength(ex);
        byte[] buffer = new byte[8192];
        try {
            InputStream in = ex.getRequestBody();
            long drained = 0;
            while (drained < DRAIN_MAX_BYTES && (expected < 0 || drained < expected)) {
                int got = in.read(buffer, 0, (int) Math.min(buffer.length, DRAIN_MAX_BYTES - drained));
                if (got < 0) {
                    return;
                }
                drained += got;
            }
        } catch (IOException | RuntimeException ignored) {
            // the client is gone, the deadline closed the connection, or the stream is already closed
        }
    }

    /**
     * Interrupts one thread at the drain deadline, unless {@link #finish} got there first. {@code finish} also clears
     * an interrupt this guard caused, so the pool thread goes back to work clean (a real interrupt, such as a server
     * stop, that lands in the same instant is cleared with it; the worker ends then anyway).
     * <p>
     * The alarm is one short-lived thread from {@code JobExecutorFactory.real()}, the same adapter the storage threads
     * use. It does not go through a {@code Jobs} instance: this class is static and must work while a server is
     * stopping, when {@code Jobs} refuses new work.
     */
    private static final class DrainGuard {
        private final Thread worker;
        private final JobExecutorFactory.Running alarm;
        private boolean finished;
        private boolean fired;

        DrainGuard(Thread worker) {
            this.worker = worker;
            this.alarm = JobExecutorFactory.real().submit("watchtower-drain-guard",
                    Duration.ofNanos(DRAIN_MAX_NANOS), this::fire);
        }

        private void fire() {
            synchronized (this) {
                if (!finished) {
                    fired = true;
                    worker.interrupt();
                }
            }
        }

        void finish() {
            alarm.cancel();
            synchronized (this) {
                finished = true;
                if (fired) {
                    Thread.interrupted();
                }
            }
        }
    }

    /** The declared {@code Content-Length}, or -1 when it is missing or not a plain non-negative number. */
    private static long declaredLength(HttpExchange ex) {
        try {
            String declared = ex.getRequestHeaders().getFirst("Content-Length");
            if (declared == null) {
                return -1;
            }
            long n = Long.parseLong(declared.trim());
            return n >= 0 ? n : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** Answers 413 with a short plain-text body, takes the rest of the upload, and closes the exchange. */
    public static void sendTooLarge(HttpExchange ex) {
        sendTooLarge(ex, "text/plain; charset=utf-8", RulebookText.say("text.common.refusal_too_large", RulebookText.values()).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Answers 413 with the given body, then takes the rest of the upload (see {@link #takeBody}), then closes. The
     * answer goes out first so a client that has stalled still hears it. The answer is not closed until the drain is
     * over: closing it makes the JDK read the unread body.
     * <p>
     * One {@link DrainGuard} covers all of it: the answer, the drain, and both closes. The close is the step that
     * matters most. When the drain stops at its 1 MiB limit with more still to come, the JDK reads up to 64 KiB more
     * on close, blocking and with no time limit. If the guard fires there, the connection is dropped and the worker
     * is free. The worst case for a worker is therefore about 2 seconds, whichever caller got here
     * ({@code RequestPolicy}, {@code AnswerAlwaysFilter}, or an exchange whose headers were already sent).
     */
    public static void sendTooLarge(HttpExchange ex, String contentType, byte[] body) {
        DrainGuard guard = new DrainGuard(Thread.currentThread());
        try {
            OutputStream os = null;
            try {
                if (ex.getResponseCode() == -1) {
                    ex.getResponseHeaders().set("Content-Type", contentType);
                    ex.getResponseHeaders().set("Connection", "close");
                    ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                    ex.getResponseHeaders().set("Cache-Control", "no-store");
                    ex.sendResponseHeaders(413, body.length);
                    os = ex.getResponseBody();
                    os.write(body);
                    os.flush();
                }
                takeBody(ex);
                if (os != null) {
                    os.close();
                }
            } catch (IOException | RuntimeException ignored) {
                // the client is gone or the deadline dropped the connection; nothing more to say to it
            } finally {
                ex.close();
            }
        } finally {
            guard.finish();
        }
    }
}
