package dev.mcstatus.watchtower.core.net;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC);
    private static final WatchtowerConf ON = WatchtowerConf.parse("MODRINTH_LOOKUP=true");
    private static final WatchtowerConf OFF = WatchtowerConf.parse("MODRINTH_LOOKUP=false");

    /** The real calls are off by default; the host, scheme and userinfo checks only run once a call is on. */
    private static final WatchtowerConf CALLS_ON = WatchtowerConf.parse("UPDATE_CHECK=true\nMOD_MUTATE_ENABLED=true");

    private HttpServer server;
    private int port;
    private final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/ok", ex -> {
            hits.incrementAndGet();
            byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/echo", ex -> {
            hits.incrementAndGet();
            byte[] in = ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, in.length);
            ex.getResponseBody().write(in);
            ex.close();
        });
        server.createContext("/big", ex -> {
            hits.incrementAndGet();
            byte[] body = new byte[5000];
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/slow", ex -> {
            hits.incrementAndGet();
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            try {
                ex.sendResponseHeaders(200, 0);
            } catch (IOException ignored) {
                // client gave up
            }
            ex.close();
        });
        server.createContext("/stall", ex -> {
            hits.incrementAndGet();
            try {
                ex.sendResponseHeaders(200, 0);
                ex.getResponseBody().write("part".getBytes(StandardCharsets.UTF_8));
                ex.getResponseBody().flush();
                Thread.sleep(3000);
            } catch (IOException | InterruptedException ignored) {
                // client gave up
            }
            ex.close();
        });
        server.createContext("/chain", ex -> {
            String q = ex.getRequestURI().getQuery();
            int n = Integer.parseInt(q.substring(2));
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (n > 0) {
                ex.getResponseHeaders().add("Location", "/chain?n=" + (n - 1));
                ex.sendResponseHeaders(302, -1);
            } else {
                ex.sendResponseHeaders(200, -1);
            }
            ex.close();
        });
        server.createContext("/loop", ex -> {
            hits.incrementAndGet();
            ex.getResponseHeaders().add("Location", "/loop");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/unavailable", ex -> {
            byte[] body = "try later".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(503, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/missing", ex -> {
            ex.sendResponseHeaders(404, -1);
            ex.close();
        });
        server.createContext("/same-host-redirect", ex -> {
            ex.getResponseHeaders().add("Location", "/ok");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/off-list-redirect", ex -> {
            ex.getResponseHeaders().add("Location", "http://localhost:" + port + "/ok");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static OutboundCall testCall(long maxBytes, Duration timeout) {
        return new OutboundCall("test-call", Set.of("127.0.0.1"), List.of(),
                "A test request.", false, ConfKeys.MODRINTH_LOOKUP, OutboundCall.Gate.BOOL, timeout, maxBytes);
    }

    private Outbound local(WatchtowerConf conf, long maxBytes, Duration timeout) {
        Supplier<WatchtowerConf> c = () -> conf;
        return new Outbound(c, CLOCK, List.of(testCall(maxBytes, timeout)), true);
    }

    private URI at(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    @Test
    void httpRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("update-check", URI.create("http://api.github.com/repos/djinnbanter/WatchTower/releases"),
                        Map.of()));
        assertEquals(OutboundRefused.Reason.SCHEME, e.reason());
        assertTrue(e.getMessage().contains("https"), e.getMessage());
    }

    @Test
    void fileRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("update-check", URI.create("file:///etc/passwd"), Map.of()));
        assertEquals(OutboundRefused.Reason.SCHEME, e.reason());
    }

    @Test
    void hostOutsideListRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("update-check", URI.create("https://example.com/x"), Map.of()));
        assertEquals(OutboundRefused.Reason.HOST, e.reason());
        assertEquals("example.com", e.host());
        assertTrue(e.getMessage().contains("example.com"), e.getMessage());
    }

    @Test
    void unknownCallRefused() {
        Outbound out = new Outbound(WatchtowerConf.empty(), CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("nope", URI.create("https://example.com/x"), Map.of()));
        assertEquals(OutboundRefused.Reason.UNKNOWN_CALL, e.reason());
    }

    @Test
    void redirectOutsideListRefused() {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("test-call", at("/off-list-redirect"), Map.of()));
        assertEquals(OutboundRefused.Reason.REDIRECT, e.reason());
        assertEquals("localhost", e.host());
        assertTrue(e.getMessage().contains("localhost"), e.getMessage());
        assertEquals(0, hits.get(), "the off-list target was never requested");
    }

    @Test
    void redirectInsideListFollowed() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        HttpResponse<byte[]> r = out.get("test-call", at("/same-host-redirect"), Map.of());
        assertEquals(200, r.statusCode());
        assertEquals("hello", new String(r.body(), StandardCharsets.UTF_8));
    }

    @Test
    void getAndPostReturnBodies() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        assertEquals("hello", new String(out.get("test-call", at("/ok"), Map.of("X-A", "1")).body(),
                StandardCharsets.UTF_8));
        HttpResponse<byte[]> p = out.post("test-call", at("/echo"), "abc".getBytes(StandardCharsets.UTF_8), Map.of());
        assertEquals("abc", new String(p.body(), StandardCharsets.UTF_8));
    }

    @Test
    void offSwitchRefusesWithName() {
        Outbound out = local(OFF, 1024, Duration.ofSeconds(5));
        OutboundRefused e = assertThrows(OutboundRefused.class, () -> out.get("test-call", at("/ok"), Map.of()));
        assertEquals(OutboundRefused.Reason.OFF, e.reason());
        assertTrue(e.getMessage().contains("test-call"), e.getMessage());
        assertTrue(e.getMessage().contains(OutboundRefused.OFF_COPY), e.getMessage());
    }

    @Test
    void offMeansNoRequestAndNoClient() {
        Outbound out = local(OFF, 1024, Duration.ofSeconds(5));
        assertThrows(OutboundRefused.class, () -> out.get("test-call", at("/ok"), Map.of()));
        assertThrows(OutboundRefused.class, () -> out.post("test-call", at("/echo"), new byte[0], Map.of()));
        assertEquals(0, hits.get(), "no request reached the server");
        assertFalse(out.clientBuilt(), "no HttpClient was built");
    }

    @Test
    void clientIsSharedAcrossCalls() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        assertFalse(out.clientBuilt());
        out.get("test-call", at("/ok"), Map.of());
        out.get("test-call", at("/ok"), Map.of());
        assertTrue(out.clientBuilt());
        assertEquals(1, out.clientsBuilt(), "one client for every call");
    }

    @Test
    void sizeCapStops() {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        IOException e = assertThrows(IOException.class, () -> out.get("test-call", at("/big"), Map.of()));
        assertTrue(e.getMessage().contains("1024"), e.getMessage());
    }

    @Test
    void timeoutApplies() {
        Outbound out = local(ON, 1024, Duration.ofMillis(300));
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> out.get("test-call", at("/slow"), Map.of()));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 1800, "gave up before the server answered");
    }


    @Test
    void stalledBodyHitsTheDeadline() {
        Outbound out = local(ON, 1024, Duration.ofMillis(400));
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> out.get("test-call", at("/stall"), Map.of()));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 1800,
                "a body that stalls after the headers must not block past the timeout");
    }

    @Test
    void redirectChainSharesOneDeadline() {
        // Four hops of 250 ms each: every hop is under the 600 ms timeout, the total (1 s) is over it.
        Outbound out = local(ON, 1024, Duration.ofMillis(600));
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> out.get("test-call", at("/chain?n=3"), Map.of()));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 1000,
                "the whole chain gets one timeout, not one per hop");
    }

    // Lock-ins: these refuse by construction and were green on day one.

    @Test
    void suffixHostRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("modrinth-file", URI.create("https://evilmodrinth.com/x.jar"), Map.of()));
        assertEquals(OutboundRefused.Reason.HOST, e.reason());
        assertThrows(OutboundRefused.class,
                () -> out.get("modrinth-file", URI.create("https://cdn.modrinth.com.evil.com/x.jar"), Map.of()));
    }

    @Test
    void userinfoHostRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        OutboundRefused e = assertThrows(OutboundRefused.class,
                () -> out.get("modrinth-file", URI.create("https://cdn.modrinth.com@evil.com/x.jar"), Map.of()));
        assertEquals("evil.com", e.host());
    }

    @Test
    void trailingDotHostRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        assertThrows(OutboundRefused.class,
                () -> out.get("modrinth-file", URI.create("https://cdn.modrinth.com./x.jar"), Map.of()));
    }

    @Test
    void ipLiteralRefused() {
        Outbound out = new Outbound(CALLS_ON, CLOCK);
        assertThrows(OutboundRefused.class,
                () -> out.get("update-check", URI.create("https://203.0.113.5/x"), Map.of()));
        assertThrows(OutboundRefused.class,
                () -> out.get("update-check", URI.create("https://[2001:db8::1]/x"), Map.of()));
    }

    @Test
    void upperCaseHostIsMatchedLowerCase() throws Exception {
        OutboundCall c = new OutboundCall("test-call", Set.of("localhost"), List.of(),
                "A test request.", false, ConfKeys.MODRINTH_LOOKUP, OutboundCall.Gate.BOOL, Duration.ofSeconds(5), 1024);
        Outbound out = new Outbound(() -> ON, CLOCK, List.of(c), true);
        HttpResponse<byte[]> r = out.get("test-call", URI.create("http://LOCALHOST:" + port + "/ok"), Map.of());
        assertEquals(200, r.statusCode());
    }

    @Test
    void redirectCapExceeded() {
        Outbound out = local(ON, 1024, Duration.ofSeconds(10));
        IOException e = assertThrows(IOException.class, () -> out.get("test-call", at("/loop"), Map.of()));
        assertTrue(e.getMessage().contains("Too many redirects"), e.getMessage());
        assertEquals(6, hits.get(), "first request plus five redirects, then stop");
    }

    @Test
    void statusListsAll() throws Exception {
        Outbound out = new Outbound(WatchtowerConf.parse("MODRINTH_LOOKUP=false"), CLOCK);
        List<OutboundStatus> all = out.status();
        assertEquals(OutboundCalls.ALL.size(), all.size());
        for (int i = 0; i < all.size(); i++) {
            assertEquals(OutboundCalls.ALL.get(i).name(), all.get(i).name());
            assertEquals(0, all.get(i).attempts());
        }
        OutboundStatus lookup = all.stream().filter(s -> s.name().equals("modrinth-lookup")).findFirst().orElseThrow();
        assertFalse(lookup.on());
        assertEquals("MODRINTH_LOOKUP", lookup.confKey());
        assertTrue(lookup.hosts().contains("api.modrinth.com"));

        assertThrows(OutboundRefused.class,
                () -> out.get("modrinth-lookup", URI.create("https://api.modrinth.com/v2/project/x"), Map.of()));
        OutboundStatus after = out.status().stream().filter(s -> s.name().equals("modrinth-lookup")).findFirst()
                .orElseThrow();
        assertEquals(1, after.attempts());
        assertEquals("refused", after.lastResult());
        assertEquals(Instant.parse("2026-11-16T10:00:00Z"), after.lastAttempt());
    }

    @Test
    void statusRecordsSuccess() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        out.get("test-call", at("/ok"), Map.of());
        OutboundStatus s = out.status().get(0);
        assertEquals("ok", s.lastResult());
        assertEquals(1, s.attempts());
    }

    @Test
    void serverErrorRecordsFailure() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        HttpResponse<byte[]> r = out.get("test-call", at("/unavailable"), Map.of());
        assertEquals(503, r.statusCode());
        assertEquals("try later", new String(r.body(), StandardCharsets.UTF_8));
        OutboundStatus s = out.status().get(0);
        assertEquals("failed", s.lastResult());
        assertEquals(503, s.lastHttpStatus());
    }

    @Test
    void notFoundRecordsFailure() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        assertEquals(404, out.get("test-call", at("/missing"), Map.of()).statusCode());
        OutboundStatus s = out.status().get(0);
        assertEquals("failed", s.lastResult());
        assertEquals(404, s.lastHttpStatus());
    }

    @Test
    void okRecordsOk() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        out.get("test-call", at("/ok"), Map.of());
        OutboundStatus s = out.status().get(0);
        assertEquals("ok", s.lastResult());
        assertNull(s.lastHttpStatus());
    }

    @Test
    void redirectThenOkRecordsOk() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        out.get("test-call", at("/same-host-redirect"), Map.of());
        OutboundStatus s = out.status().get(0);
        assertEquals("ok", s.lastResult());
        assertNull(s.lastHttpStatus());
    }

    @Test
    void okAfterFailureClearsTheStatus() throws Exception {
        Outbound out = local(ON, 1024, Duration.ofSeconds(5));
        out.get("test-call", at("/unavailable"), Map.of());
        out.get("test-call", at("/ok"), Map.of());
        assertNull(out.status().get(0).lastHttpStatus());
    }
}
