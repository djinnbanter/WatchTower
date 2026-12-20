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
import dev.mcstatus.watchtower.http.routes.BackupRoutes;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.FsRoutes;
import dev.mcstatus.watchtower.http.routes.OverviewRoutes;
import dev.mcstatus.watchtower.http.routes.ReportRoutes;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import dev.mcstatus.watchtower.http.routes.SparkRoutes;
import dev.mcstatus.watchtower.http.routes.WeeklyDigestRoutes;
import dev.mcstatus.watchtower.runtime.ServerContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T9b G (maintainer ruling 13 Dec): a 5xx answer never carries the exception text. The browser gets a stable code and a
 * plain sentence from the rulebook, and the detail goes to the server log. 4xx validation messages are left as they are.
 */
class ServerErrorBodiesTest {

    private static final String SECRET = "disk full at C:/srv/watchtower/state.json";

    /** A server whose folder cannot be read: every route that touches it fails with the secret message. */
    private static ServerContext brokenServer() {
        return (ServerContext) Proxy.newProxyInstance(ServerErrorBodiesTest.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (p, m, a) -> switch (m.getName()) {
                    case "toString" -> "brokenServer";
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == a[0];
                    default -> throw new IllegalStateException(SECRET);
                });
    }

    @Test
    void aFailingRouteAnswers5xxWithACodeAndASentenceNotTheExceptionText() throws Exception {
        ServerContext server = brokenServer();
        Deps deps = new Deps(Set.of(), () -> server, () -> { }, (e, s, t, d, ip) -> { }, JsonObject::new);
        List<Route> routes = new ArrayList<>();
        routes.addAll(BackupRoutes.routes(deps));
        routes.addAll(CrashRoutes.routes(deps));
        routes.addAll(FsRoutes.routes(deps));
        routes.addAll(OverviewRoutes.routes(deps));
        routes.addAll(ReportRoutes.routes(deps));
        routes.addAll(SettingsRoutes.routes(deps));
        routes.addAll(SparkRoutes.routes(deps));
        routes.addAll(WeeklyDigestRoutes.routes(deps));
        int serverErrors = 0;
        List<String> leaks = new ArrayList<>();
        for (Route route : routes) {
            for (String method : route.methods()) {
                StubExchange ex = new StubExchange(route.path(), method);
                try {
                    route.handler().handle(new Request(ex, null, "{}".getBytes(StandardCharsets.UTF_8),
                            new JsonObject(), server));
                } catch (Throwable ignored) {
                    continue;
                }
                if (ex.code < 500) {
                    continue;
                }
                serverErrors++;
                String raw = ex.out.toString(StandardCharsets.UTF_8);
                if (raw.contains("disk full") || raw.contains("state.json")) {
                    leaks.add(method + " " + route.path() + " " + ex.code + " " + raw);
                    continue;
                }
                if (raw.startsWith("{")) {
                    JsonObject body = JsonParser.parseString(raw).getAsJsonObject();
                    if (!body.has("message") || !body.get("message").getAsString().contains(" ")) {
                        leaks.add(method + " " + route.path() + " " + ex.code + " has no plain sentence: " + raw);
                    }
                }
            }
        }
        assertTrue(serverErrors >= 8, "the broken server should make several routes fail, saw " + serverErrors);
        assertEquals(List.of(), leaks);
    }

    private static final class StubExchange extends HttpExchange {
        int code = -1;
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final Headers responseHeaders = new Headers();
        private final String path;
        private final String method;

        StubExchange(String path, String method) {
            this.path = path;
            this.method = method;
        }

        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return URI.create(path); }
        @Override public String getRequestMethod() { return method; }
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
