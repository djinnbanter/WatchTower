package dev.mcstatus.watchtower.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ServerContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The crash report, context and page routes answer a missing file with the JSON error body, not text/plain. */
class CrashFileMissingBodyTest {

    @Test
    void reportContextAndPageAnswerJson400WhenNoFileIsGiven() throws Exception {
        for (String path : new String[] {"/api/crashes/report", "/api/crashes/context", "/api/crashes/page"}) {
            ServerContext server = (ServerContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {ServerContext.class}, (p, m, a) -> switch (m.getName()) {
                        case "toString" -> "server";
                        case "hashCode" -> System.identityHashCode(p);
                        case "equals" -> p == a[0];
                        default -> null;
                    });
            Deps deps = new Deps(Set.of(), () -> server, () -> { }, (e, s, t, d, ip) -> { }, JsonObject::new);
            Route route = CrashRoutes.routes(deps).stream().filter(r -> r.path().equals(path)).findFirst().orElseThrow();
            StubExchange ex = new StubExchange(path);
            route.handler().handle(new Request(ex, null, new byte[0], new JsonObject(), server));
            assertEquals(400, ex.code, path);
            assertEquals("application/json; charset=utf-8", ex.responseHeaders.getFirst("Content-Type"), path);
            JsonObject body = JsonParser.parseString(ex.out.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("bad_request", body.get("error").getAsString(), path);
            assertTrue(body.get("message").getAsString().contains(" "), path);
        }
    }

    private static final class StubExchange extends HttpExchange {
        int code = -1;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Headers responseHeaders = new Headers();
        private final String path;

        StubExchange(String path) {
            this.path = path;
        }

        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return URI.create(path); }
        @Override public String getRequestMethod() { return "GET"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return new ByteArrayInputStream(new byte[0]); }
        @Override public OutputStream getResponseBody() { return out; }
        @Override public void sendResponseHeaders(int rCode, long responseLength) { code = rCode; }
        @Override public InetSocketAddress getRemoteAddress() { return null; }
        @Override public int getResponseCode() { return code; }
        @Override public InetSocketAddress getLocalAddress() { return null; }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream i, OutputStream o) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}
