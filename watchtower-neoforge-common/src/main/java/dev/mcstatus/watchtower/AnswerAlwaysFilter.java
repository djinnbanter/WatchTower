package dev.mcstatus.watchtower;

import com.google.gson.JsonParseException;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.storage.SwappableStores;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The first filter on every dashboard route. A handler that throws still gets an answer: bad JSON is a 400, a body over its size limit is a 413, any other
 * runtime or I/O failure is a 500. The body is fixed text; the stack trace and exception class go to the log only.
 * When the response headers are already out, the filter only closes the exchange.
 */
public final class AnswerAlwaysFilter extends Filter {

    static final String BAD_REQUEST_BODY =
            "{\"error\":\"bad_request\",\"message\":\"That request body is not valid JSON.\"}";
    static final String SERVER_ERROR_BODY =
            "{\"error\":\"server_error\",\"message\":\"Something went wrong on the server. The log has the details.\"}";

    /** Where the filter writes its log lines; the throwable is passed so the stack trace reaches the server log. */
    interface LogSink {
        void warn(String message, Throwable cause);

        void debug(String message, Throwable cause);
    }

    private final LogSink log;

    public AnswerAlwaysFilter() {
        this(new LogSink() {
            @Override
            public void warn(String message, Throwable cause) {
                ModRuntime.logger().warn(message, cause);
            }

            @Override
            public void debug(String message, Throwable cause) {
                ModRuntime.logger().debug(message, cause);
            }
        });
    }

    AnswerAlwaysFilter(LogSink log) {
        this.log = log;
    }

    @Override
    public void doFilter(HttpExchange ex, Chain chain) throws IOException {
        if (BoundedHttpPool.refusingThisRequest()) {
            BoundedHttpPool.sendBusy(ex);
            return;
        }
        try {
            chain.doFilter(ex);
        } catch (RequestBodies.TooLarge e) {
            log.debug("Dashboard route " + ex.getRequestURI().getPath() + " body over its limit; answered 413", e);
            RequestBodies.sendTooLarge(ex);
        } catch (JsonParseException e) {
            fail(ex, 400, BAD_REQUEST_BODY, e);
        } catch (StorageStoppedException e) {
            failStopped(ex, e);
        } catch (IllegalStateException e) {
            if (SwappableStores.STOPPED_MESSAGE.equals(e.getMessage())) {
                failStopped(ex, e);
            } else {
                fail(ex, 500, SERVER_ERROR_BODY, e);
            }
        } catch (RuntimeException | IOException e) {
            fail(ex, 500, SERVER_ERROR_BODY, e);
        }
    }

    /** D34: a closed storage view or a failed writer is 503 with plain text, not a bare 500. */
    private void failStopped(HttpExchange ex, Exception e) {
        fail(ex, 503, SwappableStores.STOPPED_MESSAGE, "text/plain; charset=utf-8", e);
    }

    private void fail(HttpExchange ex, int status, String body, Exception e) {
        fail(ex, status, body, "application/json; charset=utf-8", e);
    }

    private void fail(HttpExchange ex, int status, String body, String contentType, Exception e) {
        String route = ex.getRequestURI().getPath();
        String what = "Dashboard route " + route + " failed with " + e.getClass().getSimpleName();
        boolean headersSent = ex.getResponseCode() != -1;
        try {
            if (headersSent) {
                // A write failure after the headers went out is almost always a client that went away.
                String line = what + "; closed after headers were sent";
                if (e instanceof IOException) {
                    log.debug(line, e);
                } else {
                    log.warn(line, e);
                }
                return;
            }
            log.warn(what + "; answered " + status, e);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            DashboardAuthHttp.applySecurityHeaders(ex.getResponseHeaders());
            ex.getResponseHeaders().set("Content-Type", contentType);
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        } catch (IOException | RuntimeException ignored) {
            // The client is gone or the stream is half written; nothing more can be said to it.
        } finally {
            ex.close();
        }
    }

    @Override
    public String description() {
        return "answer 400, 413 or 500 when a handler throws, and 503 when the pool is full";
    }
}
