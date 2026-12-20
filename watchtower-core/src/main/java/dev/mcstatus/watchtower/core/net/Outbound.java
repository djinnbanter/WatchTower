package dev.mcstatus.watchtower.core.net;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * The one door out. Every request WatchTower sends to the internet goes through {@link #get} or {@link #post}
 * with the name of a declared {@link OutboundCall}. A request that is not https, goes to a host outside the call's
 * list, or belongs to a call that is switched off in {@code watchtower.conf} is refused with
 * {@link OutboundRefused} before anything is sent. Redirects are followed only to hosts the call already allows.
 *
 * <p>There is one shared {@link HttpClient}, built on the first request that is allowed. A call that is off never
 * builds it. The conf is read on every request, so a change in Settings takes effect without a restart.
 */
public final class Outbound {

    private static final int MAX_REDIRECTS = 5;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);

    private final Supplier<WatchtowerConf> conf;
    private final Clock clock;
    private final Map<String, OutboundCall> calls = new LinkedHashMap<>();
    private final Map<String, Stats> stats = new LinkedHashMap<>();
    private final boolean allowPlainHttp;
    private final Object clientLock = new Object();
    private HttpClient client;
    private int clientsBuilt;

    public Outbound(WatchtowerConf conf, Clock clock) {
        this(() -> conf, clock);
    }

    /** For a caller whose conf can change while the server runs. */
    public Outbound(Supplier<WatchtowerConf> conf, Clock clock) {
        this(conf, clock, OutboundCalls.ALL, false);
    }

    /**
     * Same-package only (tests). {@code allowPlainHttp} lets a test reach a local server; the public
     * constructors always pass false, so production code cannot turn it on.
     */
    Outbound(Supplier<WatchtowerConf> conf, Clock clock, List<OutboundCall> declared, boolean allowPlainHttp) {
        this.conf = conf;
        this.clock = clock;
        this.allowPlainHttp = allowPlainHttp;
        for (OutboundCall c : declared) {
            calls.put(c.name(), c);
            stats.put(c.name(), new Stats());
        }
    }

    public HttpResponse<byte[]> get(String callName, URI uri, Map<String, String> headers)
            throws OutboundRefused, IOException {
        return send(callName, "GET", uri, null, headers);
    }

    public HttpResponse<byte[]> post(String callName, URI uri, byte[] body, Map<String, String> headers)
            throws OutboundRefused, IOException {
        return send(callName, "POST", uri, body == null ? new byte[0] : body, headers);
    }

    /** One row per declared call, in declaration order. */
    public List<OutboundStatus> status() {
        WatchtowerConf now = conf.get();
        List<OutboundStatus> out = new ArrayList<>();
        for (OutboundCall c : calls.values()) {
            Stats s = stats.get(c.name());
            long attempts;
            Instant at;
            String result;
            Integer httpStatus;
            synchronized (s) {
                httpStatus = s.lastHttpStatus;
                attempts = s.attempts;
                at = s.lastAttempt;
                result = s.lastResult;
            }
            out.add(new OutboundStatus(c.name(), c.sends(), List.copyOf(new TreeSet<>(allowedHosts(c, now))),
                    c.confKey().name(), c.isOn(now), c.defaultOn(), attempts, at, result, httpStatus));
        }
        return List.copyOf(out);
    }

    boolean clientBuilt() {
        synchronized (clientLock) {
            return client != null;
        }
    }

    int clientsBuilt() {
        synchronized (clientLock) {
            return clientsBuilt;
        }
    }

    // ------------------------------------------------------------------ request

    private HttpResponse<byte[]> send(String callName, String method, URI uri, byte[] body,
            Map<String, String> headers) throws IOException {
        OutboundCall call = calls.get(callName);
        if (call == null) {
            throw new OutboundRefused(callName, OutboundRefused.Reason.UNKNOWN_CALL, null,
                    "No internet call is declared with the name " + callName + ".");
        }
        Stats s = stats.get(callName);
        try {
            HttpResponse<byte[]> r = run(call, method, uri, body, headers);
            int code = r.statusCode();
            if (code >= 200 && code < 300) {
                record(s, "ok", null);
            } else {
                // The body still goes back to the caller; only the status list calls this a failure.
                record(s, "failed", code);
            }
            return r;
        } catch (OutboundRefused e) {
            record(s, "refused", null);
            throw e;
        } catch (IOException e) {
            record(s, "failed", null);
            throw e;
        }
    }

    private HttpResponse<byte[]> run(OutboundCall call, String method, URI first, byte[] body,
            Map<String, String> headers) throws IOException {
        WatchtowerConf now = conf.get();
        if (!call.isOn(now)) {
            throw new OutboundRefused(call.name(), OutboundRefused.Reason.OFF, null,
                    "The " + call.name() + " call is not sent. " + OutboundRefused.OFF_COPY + ".");
        }
        Set<String> hosts = allowedHosts(call, now);
        URI uri = first;
        checkTarget(call, hosts, uri, false);
        HttpClient http = client();
        long deadline = System.nanoTime() + call.timeout().toNanos();
        String verb = method;
        byte[] payload = body;
        for (int hop = 0; ; hop++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new HttpTimeoutException("The " + call.name() + " call took too long.");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(remaining));
            for (Map.Entry<String, String> h : headers.entrySet()) {
                b.header(h.getKey(), h.getValue());
            }
            if ("POST".equals(verb)) {
                b.POST(HttpRequest.BodyPublishers.ofByteArray(payload));
            } else {
                b.GET();
            }
            long max = call.maxBytes();
            String name = call.name();
            CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(b.build(), info -> {
                boolean redirect = info.statusCode() >= 300 && info.statusCode() < 400
                        && info.headers().firstValue("Location").isPresent();
                if (redirect) {
                    return HttpResponse.BodySubscribers.replacing(new byte[0]);
                }
                long declared = info.headers().firstValueAsLong("Content-Length").orElse(-1L);
                return new CappedSubscriber(name, max, declared);
            });
            HttpResponse<byte[]> response;
            try {
                response = pending.get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                pending.cancel(true);
                throw new HttpTimeoutException("The " + call.name() + " call took too long.");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException io) {
                    throw io;
                }
                throw new IOException("The " + call.name() + " call failed.", cause);
            } catch (InterruptedException e) {
                pending.cancel(true);
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Request interrupted: " + call.name());
            }
            int code = response.statusCode();
            Optional<String> location = response.headers().firstValue("Location");
            if (code >= 300 && code < 400 && location.isPresent()) {
                if (hop >= MAX_REDIRECTS) {
                    throw new IOException("Too many redirects from " + call.name());
                }
                URI next;
                try {
                    next = uri.resolve(location.get());
                } catch (IllegalArgumentException e) {
                    throw new IOException("Bad redirect address from " + call.name());
                }
                checkTarget(call, hosts, next, true);
                if (code != 307 && code != 308) {
                    verb = "GET";
                    payload = null;
                }
                uri = next;
                continue;
            }
            return response;
        }
    }

    private void checkTarget(OutboundCall call, Set<String> hosts, URI uri, boolean redirect)
            throws OutboundRefused {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
        boolean schemeOk = "https".equals(scheme) || (allowPlainHttp && "http".equals(scheme));
        OutboundRefused.Reason why = redirect ? OutboundRefused.Reason.REDIRECT : null;
        if (!schemeOk) {
            String shown = host == null ? "the address" : host;
            throw new OutboundRefused(call.name(), why != null ? why : OutboundRefused.Reason.SCHEME, host,
                    redirect
                            ? "The " + call.name() + " call was sent on to " + shown + ", which is not an https address."
                            : "The " + call.name() + " call only uses https addresses.");
        }
        if (host == null || !hosts.contains(host)) {
            String shown = host == null ? "an unknown host" : host;
            throw new OutboundRefused(call.name(), why != null ? why : OutboundRefused.Reason.HOST, host,
                    redirect
                            ? "The " + call.name() + " call was sent on to " + shown
                                    + ", which is not on its list of hosts."
                            : "The " + call.name() + " call may not reach " + shown + ".");
        }
    }

    // ------------------------------------------------------------------ hosts, client, stats

    private static Set<String> allowedHosts(OutboundCall call, WatchtowerConf conf) {
        Set<String> out = new TreeSet<>();
        for (String h : call.hosts()) {
            out.add(h.toLowerCase(Locale.ROOT));
        }
        for (var key : call.addressKeys()) {
            String host = hostOf(conf.string(key));
            if (host != null) {
                out.add(host);
            }
        }
        return out;
    }

    /** The host of an address as written in the conf, with or without {@code https://}. Null if none. */
    static String hostOf(String address) {
        if (address == null || address.isBlank()) {
            return null;
        }
        String a = address.strip();
        if (!a.contains("://")) {
            a = "https://" + a;
        }
        try {
            String h = URI.create(a).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private HttpClient client() {
        synchronized (clientLock) {
            if (client == null) {
                client = HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
                clientsBuilt++;
            }
            return client;
        }
    }

    private void record(Stats s, String result, Integer httpStatus) {
        synchronized (s) {
            s.attempts++;
            s.lastAttempt = clock.instant();
            s.lastResult = result;
            s.lastHttpStatus = httpStatus;
        }
    }

    private static final class Stats {
        long attempts;
        Instant lastAttempt;
        String lastResult;
        Integer lastHttpStatus;
    }

    /** Collects a body up to a byte cap. Over the cap it cancels the stream and fails the request. */
    private static final class CappedSubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final String call;
        private final long max;
        private final boolean tooLargeUpFront;
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        private long total;

        CappedSubscriber(String call, long max, long declared) {
            this.call = call;
            this.max = max;
            this.tooLargeUpFront = declared > max;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            this.subscription = s;
            if (tooLargeUpFront) {
                s.cancel();
                result.completeExceptionally(tooLarge());
            } else {
                s.request(Long.MAX_VALUE);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer b : items) {
                total += b.remaining();
                if (total > max) {
                    subscription.cancel();
                    result.completeExceptionally(tooLarge());
                    return;
                }
                byte[] chunk = new byte[b.remaining()];
                b.get(chunk);
                out.write(chunk, 0, chunk.length);
            }
        }

        @Override
        public void onError(Throwable t) {
            result.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            result.complete(out.toByteArray());
        }

        private IOException tooLarge() {
            return new IOException("The " + call + " response is larger than " + max + " bytes.");
        }
    }
}
