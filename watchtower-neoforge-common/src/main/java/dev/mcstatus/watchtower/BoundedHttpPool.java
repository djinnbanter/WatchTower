package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.runtime.Jobs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The thread pool behind the dashboard's HTTP server: 4 threads kept, 32 at most, no waiting line. When all 32 are
 * busy the next request is not queued; it is answered with a short 503 and the connection is closed.
 *
 * <p>The JDK server hands the pool an opaque task, not the exchange, so the refusal cannot be written from the
 * pool itself. A rejected task goes to a tiny second pool ({@code watchtower-http-busy}) with a thread-local flag set.
 * {@link AnswerAlwaysFilter}, the first filter on every route, sees the flag and answers 503 without running the
 * route. If even the second pool is full, the JDK server drops the connection.
 */
final class BoundedHttpPool {
    static final String BUSY_TEXT = "Busy, try again.";

    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();

    private BoundedHttpPool() {
    }

    static ThreadPoolExecutor create() {
        return create(4, 32);
    }

    /** A pool on the shared unbound {@code Jobs}' threads ({@code watchtower-http}, {@code watchtower-http-busy}). */
    static ThreadPoolExecutor create(int core, int max) {
        Jobs jobs = WatchtowerRuntimeState.jobsOf(null);
        return create(core, max, jobs.poolThreadFactory("http"), jobs.poolThreadFactory("http-busy"));
    }

    /** The shipping pool on threads the caller owns (R49: {@code Jobs.poolThreadFactory}). */
    static ThreadPoolExecutor create(ThreadFactory threads, ThreadFactory busyThreads) {
        return create(4, 32, threads, busyThreads);
    }

    static ThreadPoolExecutor create(int core, int max, ThreadFactory threads, ThreadFactory busyThreads) {
        ThreadPoolExecutor busyPool = new ThreadPoolExecutor(1, 2, 10, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64), busyThreads);
        busyPool.allowCoreThreadTimeOut(true);
        return new ThreadPoolExecutor(core, max, 60, TimeUnit.SECONDS,
                new SynchronousQueue<>(), threads,
                (task, executor) -> busyPool.execute(() -> {
                    BUSY.set(Boolean.TRUE);
                    try {
                        task.run();
                    } finally {
                        BUSY.remove();
                    }
                })) {
            @Override
            public void shutdown() {
                busyPool.shutdown();
                super.shutdown();
            }

            @Override
            public List<Runnable> shutdownNow() {
                busyPool.shutdownNow();
                return super.shutdownNow();
            }
        };
    }


    /** True while the current thread is running a request the full pool turned away. */
    static boolean refusingThisRequest() {
        return Boolean.TRUE.equals(BUSY.get());
    }

    /** Answers 503 with a short plain-text body and closes the exchange. */
    static void sendBusy(HttpExchange ex) {
        try {
            if (ex.getResponseCode() == -1) {
                byte[] bytes = BUSY_TEXT.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                ex.getResponseHeaders().set("Connection", "close");
                ex.getResponseHeaders().set("Retry-After", "1");
                ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ex.sendResponseHeaders(503, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // the client is gone
        } finally {
            ex.close();
        }
    }
}
