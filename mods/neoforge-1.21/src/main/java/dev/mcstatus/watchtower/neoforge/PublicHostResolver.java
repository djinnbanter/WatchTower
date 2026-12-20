package dev.mcstatus.watchtower.neoforge;

import java.net.InetAddress;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The host name {@code /watchtower url} prints when the dashboard binds to every interface. The name lookup can
 * block on DNS, so it runs once on a worker. {@link #current()} never waits: it answers from the environment or from
 * the cached lookup, and returns an empty string when it has neither.
 */
final class PublicHostResolver {

    private final Supplier<String> env;
    private final Callable<String> localHost;
    private final Executor worker;
    private final AtomicBoolean started = new AtomicBoolean(false);
    private volatile String cached = "";

    PublicHostResolver(Supplier<String> env, Callable<String> localHost, Executor worker) {
        this.env = env;
        this.localHost = localHost;
        this.worker = worker;
    }

    /** The real environment and the real local address lookup, run on {@code worker}. */
    static PublicHostResolver forWorker(Executor worker) {
        return new PublicHostResolver(() -> System.getenv("SERVER_IP"),
                () -> InetAddress.getLocalHost().getHostAddress(), worker);
    }

    /** {@code SERVER_IP} when set, else the cached lookup, else empty. Starts the one lookup when it has not run. */
    String current() {
        String fromEnv = env.get();
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.strip();
        }
        String known = cached;
        if (!known.isEmpty()) {
            return known;
        }
        startLookup();
        return "";
    }

    /** Starts the lookup now, so the answer is ready before anyone asks. */
    void warm() {
        startLookup();
    }

    private void startLookup() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    String host = localHost.call();
                    if (usable(host)) {
                        cached = host.strip();
                    } else {
                        // A loopback answer is no use to a remote admin. Let the next call look again.
                        started.set(false);
                    }
                } catch (Exception failed) {
                    started.set(false);
                }
            });
        } catch (RuntimeException refused) {
            started.set(false);
        }
    }

    static boolean usable(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.strip();
        return !(h.equals("127.0.0.1") || h.equals("127.0.1.1") || h.equalsIgnoreCase("localhost") || h.equals("::1"));
    }
}
