package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared query parser decodes each key and value exactly once. */
class QueryParamsTest {

    @Test
    void percentDecodedOnce() throws Exception {
        assertEquals("a%b", parsed("/x?file=a%25b").get("file"));
    }

    @Test
    void plusEncodedStaysPlus() throws Exception {
        assertEquals("a+b", parsed("/x?file=a%2Bb").get("file"));
    }

    @Test
    void rawPlusIsSpace() throws Exception {
        assertEquals("a b", parsed("/x?file=a+b").get("file"));
    }

    @Test
    void emptyQuery() throws Exception {
        assertTrue(parsed("/x").isEmpty());
        assertTrue(parsed("/x?").isEmpty());
    }

    @Test
    void firstValueWinsForARepeatedKey() throws Exception {
        Map<String, String> q = parsed("/x?id=one&id=two&flag");
        assertEquals("one", q.get("id"));
        assertEquals("", q.get("flag"));
        assertNull(q.get("missing"));
    }

    @Test
    void badEscapeSkipsThatPair() {
        Map<String, String> q = QueryParams.parseRaw("a=1&file=%zz&b=%41&c=100%&d=%zz1&e=5");
        assertEquals("1", q.get("a"));
        assertEquals("A", q.get("b"));
        assertEquals("5", q.get("e"));
        assertNull(q.get("file"));
        assertNull(q.get("c"));
        assertNull(q.get("d"));
    }

    private static Map<String, String> parsed(String pathAndQuery) throws Exception {
        AtomicReference<Map<String, String>> seen = new AtomicReference<>();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/x", ex -> {
            seen.set(QueryParams.parse(ex));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        http.start();
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", http.getAddress().getPort())) {
            // A raw socket: java.net.URI would refuse to send a bad escape such as %zz.
            socket.getOutputStream().write(("GET " + pathAndQuery + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String status = new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            assertTrue(status.startsWith("HTTP/1.1 204"), status);
            return seen.get();
        } finally {
            http.stop(0);
        }
    }
}
