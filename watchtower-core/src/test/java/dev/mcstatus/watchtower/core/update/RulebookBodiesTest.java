package dev.mcstatus.watchtower.core.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.net.OutboundTestSeam;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RulebookBodiesTest {

    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();
    private final CopyOnWriteArrayList<String> agents = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile byte[] body = new byte[0];
    private volatile String location;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            String ua = ex.getRequestHeaders().getFirst("User-Agent");
            agents.add(ua == null ? "" : ua);
            if (location != null) {
                ex.getResponseHeaders().add("Location", location);
            }
            byte[] b = body;
            ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/a";
    }

    private static Outbound client() {
        return client(Duration.ofSeconds(30));
    }

    private static Outbound client(Duration timeout) {
        return OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse("RULEBOOK_UPDATES=on"),
                OutboundTestSeam.onLoopback(OutboundCalls.RULEBOOK, timeout));
    }

    @Test
    void redirectIsFailure() {
        status = 302;
        location = "http://elsewhere.invalid/rulebook";
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        RulebookBodySource.Failure f =
                assertThrows(RulebookBodySource.Failure.class, () -> src.read(url()));
        assertEquals(RulebookBodySource.Failure.Kind.REDIRECT, f.kind());
        assertEquals(1, hits.get());
    }

    @Test
    void httpSchemeThrowsWithoutConnect() {
        RulebookBodySource.Failure f = assertThrows(
                RulebookBodySource.Failure.class, () -> RulebookBodies.https("WatchTower/x").read(url()));
        assertEquals(RulebookBodySource.Failure.Kind.SCHEME, f.kind());
        assertTrue(f.getMessage().contains("http"), f.getMessage());
        assertEquals(0, hits.get());
    }

    @Test
    void statusOutsideRangeThrows() {
        status = 404;
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        RulebookBodySource.Failure f =
                assertThrows(RulebookBodySource.Failure.class, () -> src.read(url()));
        assertEquals(RulebookBodySource.Failure.Kind.STATUS, f.kind());
    }

    @Test
    void capStopsRead() {
        body = new byte[RulebookUpdate.MAX_BYTES + 1];
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        RulebookBodySource.Failure f =
                assertThrows(RulebookBodySource.Failure.class, () -> src.read(url()));
        assertEquals(RulebookBodySource.Failure.Kind.TOO_LARGE, f.kind());
    }

    @Test
    void bodyAtCapIsReturned() throws IOException {
        body = new byte[RulebookUpdate.MAX_BYTES];
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        assertEquals(RulebookUpdate.MAX_BYTES, src.read(url()).length);
    }

    @Test
    void userAgentIsSent() throws IOException {
        body = new byte[] {1, 2, 3};
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        assertEquals(3, src.read(url()).length);
        assertEquals("WatchTower/x", agents.get(0));
    }

    @Test
    void addressWithNoHostIsASchemeFailure() {
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client());
        for (String bad : new String[] {"https://:8443/a", "https://my_host/a", "http:///a"}) {
            RulebookBodySource.Failure f =
                    assertThrows(RulebookBodySource.Failure.class, () -> src.read(bad), bad);
            assertEquals(RulebookBodySource.Failure.Kind.SCHEME, f.kind(), bad);
        }
        assertEquals(0, hits.get());
    }

    @Test
    void aBodyThatStallsHitsTheDeadline() throws Exception {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/slow", ex -> {
            ex.sendResponseHeaders(200, 1000);
            OutputStream os = ex.getResponseBody();
            os.write(1);
            os.flush();
            try {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", client(Duration.ofMillis(700)));
        String slow = "http://127.0.0.1:" + server.getAddress().getPort() + "/slow";
        long t0 = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> src.read(slow));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        release.countDown();
        assertTrue(ms < 5_000, "took " + ms + " ms");
        assertTrue(e.getMessage().toLowerCase().contains("timed out"), e.getMessage());
    }

    @Test
    void offSwitchSendsNothingAndSaysSo() {
        Outbound off = OutboundTestSeam.plainHttp(() -> WatchtowerConf.parse("RULEBOOK_UPDATES=off"),
                OutboundTestSeam.onLoopback(OutboundCalls.RULEBOOK, Duration.ofSeconds(30)));
        RulebookBodySource src = RulebookBodies.forTest("WatchTower/x", off);
        RulebookBodySource.Failure f = assertThrows(RulebookBodySource.Failure.class, () -> src.read(url()));
        assertEquals(RulebookBodySource.Failure.Kind.IO, f.kind());
        assertTrue(f.getMessage().contains(OutboundRefused.OFF_COPY), f.getMessage());
        assertEquals(0, hits.get());
        assertFalse(OutboundTestSeam.clientBuilt(off), "an off call builds no client");
    }

    @Test
    void theProductionSourceGoesThroughTheSharedDoor() {
        // The shared door reads an empty conf here: RULEBOOK_UPDATES is absent, so the call is off.
        RulebookBodySource src = RulebookBodies.https("WatchTower/x");
        RulebookBodySource.Failure f = assertThrows(RulebookBodySource.Failure.class,
                () -> src.read("https://127.0.0.1:" + server.getAddress().getPort() + "/a"));
        assertTrue(f.getMessage().contains(OutboundRefused.OFF_COPY), f.getMessage());
        assertEquals(0, hits.get());
    }

    @Test
    void theLazySourceBuildsItsClientOnTheFirstReadOnly() throws Exception {
        AtomicInteger built = new AtomicInteger();
        RulebookBodySource lazy = RulebookBodies.lazy(() -> {
            built.incrementAndGet();
            return url -> new byte[] {1};
        });
        assertEquals(0, built.get(), "nothing is built until a read happens");
        assertEquals(1, lazy.read("https://packs.test/a").length);
        assertEquals(1, lazy.read("https://packs.test/b").length);
        assertEquals(1, built.get());
    }
}
