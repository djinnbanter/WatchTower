package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A route handler that throws still gets an answer, and the answer never carries a stack trace. */
class AnswerAlwaysFilterTest {

    private static final Gson GSON = new Gson();
    private record Line(String level, String message, Throwable cause) {
    }

    private final List<Line> lines = new CopyOnWriteArrayList<>();
    private final AnswerAlwaysFilter.LogSink sink = new AnswerAlwaysFilter.LogSink() {
        @Override
        public void warn(String message, Throwable cause) {
            lines.add(new Line("WARN", message, cause));
        }

        @Override
        public void debug(String message, Throwable cause) {
            lines.add(new Line("DEBUG", message, cause));
        }
    };
    private HttpServer http;
    private int port;

    @BeforeEach
    void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        add("/bad-json", ex -> {
            GSON.fromJson("{", JsonObject.class);
        });
        add("/throws", ex -> {
            throw new IllegalStateException("secret internal detail");
        });
        add("/stopped-view", ex -> {
            throw new IllegalStateException(dev.mcstatus.watchtower.core.storage.SwappableStores.STOPPED_MESSAGE);
        });
        add("/stopped-save", ex -> {
            throw new dev.mcstatus.watchtower.core.storage.StorageStoppedException("writer failed", null);
        });
        add("/ioerror", ex -> {
            throw new IOException("disk gone");
        });
        add("/sent", ex -> {
            ex.sendResponseHeaders(200, 0);
            ex.getResponseBody().write("partial".getBytes(StandardCharsets.UTF_8));
            throw new IllegalStateException("after headers");
        });
        add("/ioafter", ex -> {
            ex.sendResponseHeaders(200, 0);
            ex.getResponseBody().write("partial".getBytes(StandardCharsets.UTF_8));
            throw new IOException("Broken pipe");
        });
        add("/ok", ex -> {
            byte[] b = "fine".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        http.start();
        port = http.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    private interface H {
        void handle(HttpExchange ex) throws IOException;
    }

    private void add(String path, H h) {
        http.createContext(path, h::handle).getFilters().add(new AnswerAlwaysFilter(sink));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void badJsonIs400() throws Exception {
        HttpResponse<String> r = get("/bad-json");
        assertEquals(400, r.statusCode());
        JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
        assertEquals("bad_request", body.get("error").getAsString());
        assertEquals("That request body is not valid JSON.", body.get("message").getAsString());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals(1, lines.size(), lines.toString());
        assertEquals("WARN", lines.get(0).level());
        assertTrue(lines.get(0).message().contains("answered 400"), lines.get(0).message());
        assertTrue(lines.get(0).cause() instanceof com.google.gson.JsonParseException, String.valueOf(lines.get(0).cause()));
    }

    @Test
    void throwIs500() throws Exception {
        for (String path : List.of("/throws", "/ioerror")) {
            HttpResponse<String> r = get(path);
            assertEquals(500, r.statusCode(), path);
            JsonObject body = GSON.fromJson(r.body(), JsonObject.class);
            assertEquals("server_error", body.get("error").getAsString());
            assertEquals("Something went wrong on the server. The log has the details.", body.get("message").getAsString());
            assertFalse(r.body().contains("IllegalStateException"), r.body());
            assertFalse(r.body().contains("secret internal detail"), r.body());
            assertFalse(r.body().contains("at dev.mcstatus"), r.body());
        }
        assertEquals(2, lines.size(), lines.toString());
        // The stack trace belongs in the log: the throwable itself is handed to the sink, at WARN.
        assertEquals("WARN", lines.get(0).level());
        assertTrue(lines.get(0).message().contains("/throws") && lines.get(0).message().contains("IllegalStateException")
                && lines.get(0).message().contains("answered 500"), lines.get(0).message());
        assertTrue(lines.get(0).cause() instanceof IllegalStateException, String.valueOf(lines.get(0).cause()));
        assertEquals("WARN", lines.get(1).level());
        assertTrue(lines.get(1).cause() instanceof IOException, String.valueOf(lines.get(1).cause()));
    }

    @Test
    void aStoppedStorageIs503WithPlainText() throws Exception {
        for (String path : List.of("/stopped-view", "/stopped-save")) {
            HttpResponse<String> r = get(path);
            assertEquals(503, r.statusCode(), path);
            assertEquals("WatchTower storage for this world has stopped.", r.body(), path);
            assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"), path);
        }
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).message().contains("answered 503"), lines.get(0).message());
    }

    @Test
    void anotherIllegalStateIsStillA500() throws Exception {
        assertEquals(500, get("/throws").statusCode());
    }

    @Test
    void headersSentOnlyCloses() throws Exception {
        // The 200 headers are already out; the filter must not try to write a second status.
        try {
            HttpResponse<String> r = get("/sent");
            assertEquals(200, r.statusCode());
            assertFalse(r.body().contains("server_error"), r.body());
        } catch (IOException truncated) {
            // A closed stream mid-body is the expected way a client sees this.
        }
        assertEquals(1, lines.size(), lines.toString());
        assertEquals("WARN", lines.get(0).level());
        assertTrue(lines.get(0).message().contains("closed after headers were sent"), lines.get(0).message());
        assertFalse(lines.get(0).message().contains("answered"), lines.get(0).message());
        assertTrue(lines.get(0).cause() instanceof IllegalStateException);
    }

    @Test
    void ioErrorAfterHeadersIsDebugOnly() throws Exception {
        try {
            HttpResponse<String> r = get("/ioafter");
            assertEquals(200, r.statusCode());
            assertFalse(r.body().contains("server_error"), r.body());
        } catch (IOException truncated) {
            // A closed stream mid-body is the expected way a client sees this.
        }
        assertEquals(1, lines.size(), lines.toString());
        assertEquals("DEBUG", lines.get(0).level());
        assertTrue(lines.get(0).message().contains("closed after headers were sent"), lines.get(0).message());
        assertTrue(lines.get(0).cause() instanceof IOException, String.valueOf(lines.get(0).cause()));
    }

    @Test
    void healthyHandlerIsUntouched() throws Exception {
        HttpResponse<String> r = get("/ok");
        assertEquals(200, r.statusCode());
        assertEquals("fine", r.body());
        assertTrue(lines.isEmpty());
    }

    @Test
    void everyContextIsCreatedOnceAndWrappedByAnswerAlways() throws IOException {
        String server = readModuleSource("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        assertEquals(0, count(server, "createContext("), server);

        String table = readModuleSource("src/main/java/dev/mcstatus/watchtower/http/RouteTable.java");
        assertEquals(1, count(table, "server.createContext("), table);

        String policy = readModuleSource("src/main/java/dev/mcstatus/watchtower/http/RequestPolicy.java");
        int wrap = policy.indexOf("public static HttpHandler wrap(");
        assertTrue(wrap >= 0, "RequestPolicy.wrap missing");
        int end = policy.indexOf("\n    }", wrap);
        assertTrue(end > wrap, policy.substring(wrap, Math.min(policy.length(), wrap + 500)));
        String body = policy.substring(wrap, end);
        assertTrue(body.contains("new AnswerAlwaysFilter("), body);
    }

    private static String readModuleSource(String relative) throws IOException {
        Path path = Path.of(relative);
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return Files.readString(path);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            n++;
        }
        return n;
    }
}
