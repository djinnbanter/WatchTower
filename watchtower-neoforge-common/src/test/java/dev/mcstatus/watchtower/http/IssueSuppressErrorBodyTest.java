package dev.mcstatus.watchtower.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.IssueRoutes;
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

/** R47 T5c fix round 3: a failing suppress or suppressions read answers a stable code and a plain sentence, never the exception text. */
class IssueSuppressErrorBodyTest {

    private static final String SECRET = "disk full at C:/srv/watchtower/state.json";

    @Test
    void suppressFailureSendsCodeAndSentenceNotTheExceptionText() throws Exception {
        Result r = call("/api/issues/suppress", "{\"issue_id\":\"mspt-high\"}");

        assertEquals(500, r.code);
        assertEquals("suppress_failed", r.json.get("error").getAsString());
        assertEquals("WatchTower could not suppress this issue. Check the server log, then try again.",
                r.json.get("message").getAsString());
        assertFalse(r.raw.contains("disk full"), r.raw);
        assertFalse(r.raw.contains("state.json"), r.raw);
    }

    @Test
    void suppressionsReadFailureSendsCodeAndSentenceNotTheExceptionText() throws Exception {
        Result r = call("/api/issues/suppressions", "");

        assertEquals(500, r.code);
        assertEquals("suppressions_read_failed", r.json.get("error").getAsString());
        assertEquals("WatchTower could not read the suppressed issues. Check the server log, then try again.",
                r.json.get("message").getAsString());
        assertFalse(r.raw.contains("disk full"), r.raw);
        assertTrue(r.json.get("message").getAsString().contains(" "));
    }

    @Test
    void unsuppressFailureSendsCodeAndSentenceNotTheExceptionText() throws Exception {
        Result r = call("/api/issues/unsuppress", "{\"issue_id\":\"mspt-high\"}");

        assertEquals(500, r.code);
        assertEquals("unsuppress_failed", r.json.get("error").getAsString());
        assertEquals("WatchTower could not turn this issue back on. Check the server log, then try again.",
                r.json.get("message").getAsString());
        assertFalse(r.raw.contains("disk full"), r.raw);
        assertFalse(r.raw.contains("state.json"), r.raw);
    }

    private record Result(int code, String raw, JsonObject json) { }

    private static Result call(String path, String body) throws Exception {
        ServerContext server = (ServerContext) Proxy.newProxyInstance(IssueSuppressErrorBodyTest.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (p, m, a) -> {
                    if (m.getName().equals("serverDirectory")) {
                        throw new IllegalStateException(SECRET);
                    }
                    if (m.getName().equals("toString")) {
                        return "failingServer";
                    }
                    if (m.getName().equals("hashCode")) {
                        return System.identityHashCode(p);
                    }
                    if (m.getName().equals("equals")) {
                        return p == a[0];
                    }
                    return null;
                });
        Deps deps = new Deps(Set.of(), () -> server, () -> { }, (e, s, t, d, ip) -> { }, JsonObject::new);
        Route route = IssueRoutes.routes(deps).stream().filter(r -> r.path().equals(path)).findFirst().orElseThrow();
        StubExchange ex = new StubExchange();
        route.handler().handle(new Request(ex, null, body.getBytes(StandardCharsets.UTF_8), new JsonObject(), server));
        String raw = ex.out.toString(StandardCharsets.UTF_8);
        return new Result(ex.code, raw, JsonParser.parseString(raw).getAsJsonObject());
    }

    private static final class StubExchange extends HttpExchange {
        int code = -1;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final Headers responseHeaders = new Headers();

        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return URI.create("/x"); }
        @Override public String getRequestMethod() { return "POST"; }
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
