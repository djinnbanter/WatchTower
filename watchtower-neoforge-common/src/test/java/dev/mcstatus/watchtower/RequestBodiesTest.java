package dev.mcstatus.watchtower;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestBodiesTest {

    /** Counts every byte handed out, so a test can prove how much the helper really read. */
    private static final class CountingStream extends InputStream {
        final AtomicInteger served = new AtomicInteger();
        private final int total;

        CountingStream(int total) {
            this.total = total;
        }

        @Override
        public int read() {
            if (served.get() >= total) {
                return -1;
            }
            served.incrementAndGet();
            return 'a';
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (served.get() >= total) {
                return -1;
            }
            int n = Math.min(len, total - served.get());
            for (int i = 0; i < n; i++) {
                b[off + i] = 'a';
            }
            served.addAndGet(n);
            return n;
        }
    }

    private static final class StubExchange extends HttpExchange {
        private final InputStream body;
        private final Headers requestHeaders = new Headers();

        StubExchange(InputStream body, String contentLength) {
            this.body = body;
            if (contentLength != null) {
                requestHeaders.add("Content-Length", contentLength);
            }
        }

        @Override public Headers getRequestHeaders() { return requestHeaders; }
        @Override public Headers getResponseHeaders() { return new Headers(); }
        @Override public URI getRequestURI() { return URI.create("/x"); }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return body; }
        @Override public OutputStream getResponseBody() { return new ByteArrayOutputStream(); }
        @Override public void sendResponseHeaders(int rCode, long responseLength) { }
        @Override public InetSocketAddress getRemoteAddress() { return null; }
        @Override public int getResponseCode() { return -1; }
        @Override public InetSocketAddress getLocalAddress() { return null; }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream i, OutputStream o) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }

    @Test
    void readsUnderCap() throws Exception {
        byte[] data = "{\"a\":1}".getBytes();
        assertArrayEquals(data, RequestBodies.read(new StubExchange(new ByteArrayInputStream(data), null), 100));
        assertArrayEquals(data, RequestBodies.read(new StubExchange(new ByteArrayInputStream(data), "7"), data.length));
    }

    @Test
    void throwsOverCap() {
        CountingStream stream = new CountingStream(1_000_000);
        assertThrows(RequestBodies.TooLarge.class, () -> RequestBodies.read(new StubExchange(stream, null), 100));
        // never more than cap + 1 bytes are taken from the stream
        assertTrue(stream.served.get() <= 101, "served " + stream.served.get());
    }

    @Test
    void contentLengthOverCapRejectedEarly() {
        CountingStream stream = new CountingStream(1_000_000);
        assertThrows(RequestBodies.TooLarge.class,
                () -> RequestBodies.read(new StubExchange(stream, "1000000"), 100));
        assertEquals(0, stream.served.get());
    }

    @Test
    void constantsMatchTheSpec() {
        assertEquals(4 * 1024, RequestBodies.AUTH);
        assertEquals(64 * 1024, RequestBodies.JSON);
        assertEquals(1024 * 1024, RequestBodies.CONFIG);
        assertEquals(32 * 1024 * 1024, RequestBodies.UPLOAD);
        assertEquals(16 * 1024, RequestBodies.SMALL);
        assertEquals(2 * dev.mcstatus.watchtower.core.config.ModConfigService.MAX_CONTENT_BYTES + 64 * 1024,
                RequestBodies.CONFIG_SAVE);
        assertEquals(64 * 1024 * 1024, RequestBodies.SPARK_UPLOAD);
    }

    @Test
    void stalledBodyDoesNotHoldTheAnswerPastTheDrainBound() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        }).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            socket.setSoTimeout(6000);
            // headers promise 10 MB over the cap; then the client sends a trickle and stalls
            String head = "POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: 10000000\r\n\r\n";
            socket.getOutputStream().write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            socket.getOutputStream().write(new byte[100]);
            socket.getOutputStream().flush();
            long start = System.nanoTime();
            java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            String status = reader.readLine();
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(status != null && status.contains("413"), String.valueOf(status));
            assertTrue(millis < 3000, "answered in " + millis + " ms");
        } finally {
            http.stop(0);
        }
    }

    @Test
    void slowSenderStillGetsTheTooLargeAnswer() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        }).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            socket.setSoTimeout(6000);
            int size = RequestBodies.JSON + 6000;
            String head = "POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: " + size + "\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(head.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.flush();
            // A busy box: the body starts later than the old 200 ms quiet limit and then arrives in slow pieces.
            Thread.sleep(400);
            byte[] chunk = new byte[10_000];
            for (int sent = 0; sent < size; sent += chunk.length) {
                out.write(chunk, 0, Math.min(chunk.length, size - sent));
                out.flush();
                Thread.sleep(60);
            }
            java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            StringBuilder seen = new StringBuilder();
            char[] buf = new char[512];
            try {
                int n;
                while (!seen.toString().contains("Request too large.") && (n = reader.read(buf)) >= 0) {
                    seen.append(buf, 0, n);
                }
            } catch (java.net.SocketException reset) {
                seen.append("[reset: ").append(reset.getMessage()).append(']');
            }
            assertTrue(seen.toString().startsWith("HTTP/1.1 413"), seen.toString());
            assertTrue(seen.toString().contains("Request too large."), seen.toString());
        } finally {
            http.stop(0);
        }
    }

    /**
     * Regression for the flaky upload test: the old drain polled {@code available()}, which never counts bytes still on
     * the wire, so it read almost nothing and the JDK reset the connection under a client that was still sending.
     * A client that sends 1 MiB in pieces must still be able to finish its send and read the 413.
     */
    @Test
    void throttledOneMiBSenderGetsTheTooLargeAnswer() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        }).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            socket.setSoTimeout(8000);
            int size = 1024 * 1024;
            OutputStream out = socket.getOutputStream();
            out.write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: " + size + "\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[] chunk = new byte[128 * 1024];
            String writeFailure = null;
            try {
                for (int sent = 0; sent < size; sent += chunk.length) {
                    out.write(chunk, 0, Math.min(chunk.length, size - sent));
                    out.flush();
                    Thread.sleep(25);
                }
            } catch (IOException reset) {
                writeFailure = reset.toString();
            }
            assertEquals(null, writeFailure, "the client could not finish sending");
            java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            String status = reader.readLine();
            assertTrue(status != null && status.contains("413"), String.valueOf(status));
        } finally {
            http.stop(0);
        }
    }

    /**
     * A client that sends part of an over-cap body and then goes quiet must not hold the worker. The handler chain has
     * to finish on its own within the drain bound, without waiting for the client to close.
     */
    @Test
    void stalledOverCapSenderFreesTheWorkerWithinTheBound() throws Exception {
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpContext context = http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        });
        context.getFilters().add(new AnswerAlwaysFilter());
        context.getFilters().add(0, new com.sun.net.httpserver.Filter() {
            @Override
            public void doFilter(HttpExchange ex, Chain chain) throws IOException {
                try {
                    chain.doFilter(ex);
                } finally {
                    finished.countDown();
                }
            }

            @Override
            public String description() {
                return "marks the end of the exchange";
            }
        });
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            long start = System.nanoTime();
            OutputStream out = socket.getOutputStream();
            out.write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: 1000000\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(new byte[20_000]);
            out.flush();
            // the socket stays open and silent; only the server's own bound can end the exchange
            assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "the worker was still held 5 s after the client went quiet");
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(millis < 4000, "worker freed after " + millis + " ms");
        } finally {
            http.stop(0);
        }
    }

    /**
     * A body that declares more than the drain limit: the client sends a little over 1 MiB fast and then goes quiet.
     * The drain stops at 1 MiB, so what is left must not be handed to the JDK's own unbounded close-drain.
     */
    @Test
    void stalledSenderOfMoreThanTheDrainLimitFreesTheWorkerWithinTheBound() throws Exception {
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        HttpServer http = serverWithEndMarker(finished);
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            long start = System.nanoTime();
            OutputStream out = socket.getOutputStream();
            out.write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: 2097152\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(new byte[1024 * 1024 + 20_000]);
            out.flush();
            assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "the worker was still held 5 s after the client went quiet");
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(millis < 4000, "worker freed after " + millis + " ms");
        } finally {
            http.stop(0);
        }
    }

    /**
     * The shipping pool reuses its threads. After the guard interrupts a worker, the next request on the same thread
     * must start with a clear interrupt flag and be able to use a file channel (an interrupted thread would close it).
     */
    @Test
    void poolThreadIsCleanAfterTheGuardInterruptedIt() throws Exception {
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> probe = new java.util.concurrent.atomic.AtomicReference<>();
        java.nio.file.Path file = java.nio.file.Files.createTempFile("drain-probe", ".bin");
        HttpServer http = serverWithEndMarker(finished);
        http.createContext("/probe", ex -> {
            try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(file,
                    java.nio.file.StandardOpenOption.WRITE)) {
                boolean flag = Thread.currentThread().isInterrupted();
                ch.write(java.nio.ByteBuffer.wrap(new byte[] {1, 2, 3}));
                probe.set(flag ? "interrupt flag was set" : "ok");
            } catch (IOException e) {
                probe.set("file write failed: " + e);
            }
            DashboardAuthHttp.sendText(ex, 200, "ok");
        }).getFilters().add(new AnswerAlwaysFilter());
        java.util.concurrent.ThreadFactory threads = r -> new Thread(r, "test-http-worker");
        java.util.concurrent.ThreadPoolExecutor pool = BoundedHttpPool.create(1, 1, threads, threads);
        http.setExecutor(pool);
        http.start();
        try {
            try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
                OutputStream out = socket.getOutputStream();
                out.write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: 2097152\r\n\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                out.write(new byte[20_000]);
                out.flush();
                assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS), "worker still held");
            }
            HttpClient client = HttpClient.newHttpClient();
            int status = 0;
            for (int attempt = 0; attempt < 30 && status != 200; attempt++) {
                // the single worker may need a moment to go back to the pool; a 503 means "not yet"
                status = client.send(HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/probe")).build(),
                        HttpResponse.BodyHandlers.ofString()).statusCode();
                if (status != 200) {
                    Thread.sleep(100);
                }
            }
            assertEquals(200, status);
            assertEquals("ok", probe.get());
        } finally {
            http.stop(0);
            pool.shutdownNow();
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    /**
     * The guard interrupts the handler thread to cut a stalled read. It must clear that interrupt itself before
     * {@code sendTooLarge} returns: a pool would hide a leak by clearing it between tasks, so this checks in the same
     * exchange, from a filter in front, that the thread is clean and can still write through a FileChannel (which
     * fails with ClosedByInterruptException when the flag is set).
     */
    @Test
    void threadIsCleanWhenSendTooLargeReturns() throws Exception {
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> probe = new java.util.concurrent.atomic.AtomicReference<>();
        java.nio.file.Path file = java.nio.file.Files.createTempFile("drain-same-exchange", ".bin");
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpContext context = http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        });
        context.getFilters().add(new AnswerAlwaysFilter());
        context.getFilters().add(0, new com.sun.net.httpserver.Filter() {
            @Override
            public void doFilter(HttpExchange ex, Chain chain) throws IOException {
                try {
                    chain.doFilter(ex);
                    boolean flag = Thread.currentThread().isInterrupted();
                    try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(file,
                            java.nio.file.StandardOpenOption.WRITE)) {
                        ch.write(java.nio.ByteBuffer.wrap(new byte[] {1}));
                        probe.set(flag ? "interrupt flag was set" : "ok");
                    } catch (IOException e) {
                        probe.set("file write failed: " + e);
                    }
                } finally {
                    finished.countDown();
                }
            }

            @Override
            public String description() {
                return "checks the thread after the 413 path";
            }
        });
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            OutputStream out = socket.getOutputStream();
            out.write(("POST /json HTTP/1.1\r\nHost: x\r\nContent-Length: 2097152\r\n\r\n")
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(new byte[20_000]);
            out.flush();
            assertTrue(finished.await(6, java.util.concurrent.TimeUnit.SECONDS), "exchange never finished");
            assertEquals("ok", probe.get());
        } finally {
            http.stop(0);
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    /** A server whose /json route reads with the JSON cap, with a filter in front that signals the end of the exchange. */
    private static HttpServer serverWithEndMarker(java.util.concurrent.CountDownLatch finished) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpContext context = http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        });
        context.getFilters().add(new AnswerAlwaysFilter());
        context.getFilters().add(0, new com.sun.net.httpserver.Filter() {
            @Override
            public void doFilter(HttpExchange ex, Chain chain) throws IOException {
                try {
                    chain.doFilter(ex);
                } finally {
                    finished.countDown();
                }
            }

            @Override
            public String description() {
                return "marks the end of the exchange";
            }
        });
        return http;
    }
    @Test
    void uploadUsesItsOwnCap() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/upload", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.UPLOAD);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        }).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/json", ex -> {
            byte[] bytes = RequestBodies.read(ex, RequestBodies.JSON);
            DashboardAuthHttp.sendText(ex, 200, Integer.toString(bytes.length));
        }).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            byte[] oneMiB = new byte[1024 * 1024];
            HttpResponse<String> upload = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/upload"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(oneMiB)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, upload.statusCode());
            assertEquals("1048576", upload.body());
            HttpResponse<String> json = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/json"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(oneMiB)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(413, json.statusCode());
            assertEquals("Request too large.", json.body());
        } finally {
            http.stop(0);
        }
    }
}
