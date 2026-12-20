package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.RouteTable;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestPolicyTest {

    private static final Set<String> ALLOWED = Set.of("localhost", "127.0.0.1", "[::1]");

    private final HttpClient client = HttpClient.newHttpClient();
    private Path dir;
    private ServerContext context;
    private String cookie;
    private String viewerCookie;
    private HttpServer http;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("wt-policy");
        context = new FakeServerContext(dir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                owner.id, owner.username, AccountRole.OWNER, false, false, false,
                SessionManager.DEFAULT_TTL_SECONDS);
        cookie = SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);
        DashboardAuthServices.store().createAccount("viewer", AccountRole.VIEWER, owner.id);
        DashboardAuthRecord viewer = DashboardAuthServices.store().findByUsername("viewer");
        SessionManager.SessionState viewerState = DashboardAuthServices.sessions().createSession(
                viewer.id, viewer.username, AccountRole.VIEWER, false, false, false,
                SessionManager.DEFAULT_TTL_SECONDS);
        viewerCookie = SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(viewerState);
    }

    @AfterEach
    void tearDown() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    @Test
    void hostBeforeAuth() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), get("/api/live", Access.FULL_SESSION, false, req -> {
            ran.set(true);
            text(req, 200, "ok");
        }));
        List<String> refused = raw(port, "/api/live", "evil.example");
        assertTrue(refused.get(0).startsWith("HTTP/1.1 421"), refused.get(0));
        assertEquals(HostAllowFilter.REFUSAL_BODY, refused.get(1));
        assertFalse(ran.get());
    }

    @Test
    void authBeforeBody() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), post("/api/settings", Access.FULL_SESSION, 32, Upload.JSON,
                false, false, false, req -> {
                    ran.set(true);
                    text(req, 200, "saved");
                }));
        Reply reply = post(port, "/api/settings", null, "application/json", new byte[64]);
        assertEquals(401, reply.status);
        assertEquals("unauthorized", error(reply.body));
        assertEquals("Unauthorized", message(reply.body));
        assertFalse(ran.get());
    }

    @Test
    void bodyCapBeforeHandler() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), post("/api/settings", Access.FULL_SESSION, 32, Upload.JSON,
                false, false, false, req -> {
                    ran.set(true);
                    text(req, 200, "saved");
                }));
        Reply reply = post(port, "/api/settings", cookie, "application/json", new byte[64]);
        assertEquals(413, reply.status);
        assertEquals("too_large", error(reply.body));
        assertEquals(dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.common.refusal_too_large",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values()), message(reply.body));
        assertFalse(message(reply.body).isBlank() || message(reply.body).startsWith("text."), "a missing key must fail");
        assertFalse(ran.get());
    }

    @Test
    void badJsonIs400BeforeHandler() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), post("/api/settings", Access.FULL_SESSION, 1024, Upload.JSON,
                false, false, false, req -> {
                    ran.set(true);
                    text(req, 200, "saved");
                }));
        Reply reply = post(port, "/api/settings", cookie, "application/json", bytes("{"));
        assertEquals(400, reply.status);
        assertEquals("bad_request", error(reply.body));
        assertEquals("That request body is not valid JSON.", message(reply.body));
        assertFalse(ran.get());
    }

    @Test
    void notReadyIs503() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> null), get("/api/live", Access.FULL_SESSION, true, req -> {
            ran.set(true);
            text(req, 200, "ok");
        }));
        Reply reply = get(port, "/api/live", null);
        assertEquals(503, reply.status);
        assertEquals("not_ready", error(reply.body));
        assertEquals("Server not ready", message(reply.body));
        assertFalse(ran.get());
    }

    @Test
    void writeAudited() throws Exception {
        AtomicInteger audits = new AtomicInteger();
        List<String> events = new ArrayList<>();
        AtomicInteger seen = new AtomicInteger(-1);
        int port = listen(deps(() -> context, new AtomicInteger(), events, audits),
                post("/api/settings", Access.FULL_SESSION, 1024, Upload.JSON, false, false, false, req -> {
                    seen.set(audits.get());
                    text(req, 200, "saved");
                }));
        Reply reply = post(port, "/api/settings", cookie, "application/json", bytes("{}"));
        assertEquals(200, reply.status);
        assertEquals(1, seen.get());
        assertEquals(1, audits.get());
        assertEquals(List.of("api_write"), events);
    }

    @Test
    void selfAuditedNotAuditedTwice() throws Exception {
        AtomicInteger audits = new AtomicInteger();
        List<String> events = new ArrayList<>();
        int port = listen(deps(() -> context, new AtomicInteger(), events, audits),
                post("/api/settings", Access.FULL_SESSION, 1024, Upload.JSON, true, false, false, req -> {
                    audits.incrementAndGet();
                    text(req, 200, "saved");
                }));
        Reply reply = post(port, "/api/settings", cookie, "application/json", bytes("{}"));
        assertEquals(200, reply.status);
        assertEquals(1, audits.get());
        assertTrue(events.isEmpty());
    }

    @Test
    void changesOverviewInvalidatesOnSuccessOnly() throws Exception {
        AtomicInteger invalidations = new AtomicInteger();
        AtomicInteger hits = new AtomicInteger();
        int port = listen(deps(() -> context, invalidations, new ArrayList<>(), new AtomicInteger()),
                post("/api/settings", Access.FULL_SESSION, 1024, Upload.JSON, false, true, false, req -> {
                    int n = hits.incrementAndGet();
                    if (n == 1) {
                        text(req, 200, "saved");
                    } else if (n == 2) {
                        ErrorBody.send(req.exchange(), 400, "bad_request", "No.");
                    } else {
                        throw new IllegalStateException("handler failed");
                    }
                }),
                post("/api/note", Access.FULL_SESSION, 1024, Upload.JSON, false, false, false,
                        req -> text(req, 200, "noted")));
        assertEquals(200, post(port, "/api/settings", cookie, "application/json", bytes("{}")).status);
        assertEquals(1, invalidations.get());
        assertEquals(400, post(port, "/api/settings", cookie, "application/json", bytes("{}")).status);
        assertEquals(1, invalidations.get());
        assertEquals(500, post(port, "/api/settings", cookie, "application/json", bytes("{}")).status);
        assertEquals(1, invalidations.get());
        assertEquals(200, post(port, "/api/note", cookie, "application/json", bytes("{}")).status);
        assertEquals(1, invalidations.get());
    }

    @Test
    void failedLoginKeepsOverviewCache() throws Exception {
        AtomicInteger invalidations = new AtomicInteger();
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context, invalidations, new ArrayList<>(), new AtomicInteger()),
                post("/api/auth/login", Access.PUBLIC, 1024, Upload.JSON, false, true, false, req -> {
                    ran.set(true);
                    ErrorBody.send(req.exchange(), 401, "invalid_credentials", "Invalid username or password");
                }));
        Reply reply = post(port, "/api/auth/login", null, "application/json",
                bytes("{\"username\":\"x\",\"password\":\"y\"}"));
        assertEquals(401, reply.status);
        assertEquals("invalid_credentials", error(reply.body));
        assertTrue(ran.get());
        assertEquals(0, invalidations.get());
    }

    @Test
    void streamingRouteBodyUntouched() throws Exception {
        byte[] payload = "stream-bytes-stay".getBytes(StandardCharsets.UTF_8);
        AtomicReference<byte[]> seen = new AtomicReference<>();
        int port = listen(deps(() -> context),
                post("/api/spark/upload", Access.FULL_SESSION, 0, Upload.OCTET_STREAM, false, false, false, req -> {
                    seen.set(req.exchange().getRequestBody().readAllBytes());
                    text(req, 200, "ok");
                }));
        Reply reply = post(port, "/api/spark/upload", cookie, "application/octet-stream", payload);
        assertEquals(200, reply.status);
        assertArrayEquals(payload, seen.get());
    }

    @Test
    void wrongMethodOnNotReadyIs405() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> null), new Route("/api/live", Set.of("GET", "POST"), Access.FULL_SESSION, null,
                0, Upload.NONE, false, false, true, true, req -> {
                    ran.set(true);
                    text(req, 200, "ok");
                }));
        Reply reply = call(port, "DELETE", "/api/live", null, null, null, null);
        assertEquals(405, reply.status);
        assertEquals(Set.of("GET", "POST"), allow(reply.allow));
        assertFalse(ran.get());
    }

    @Test
    void crossSiteWriteIs403BeforeBody() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), post("/api/settings", Access.FULL_SESSION, 32, Upload.JSON,
                false, false, false, req -> {
                    ran.set(true);
                    text(req, 200, "saved");
                }));
        Reply reply = call(port, "POST", "/api/settings", cookie, "application/json", "http://evil.example", new byte[64]);
        assertEquals(403, reply.status);
        assertEquals("cross_site", error(reply.body));
        assertFalse(ran.get());
    }

    @Test
    void tokenWriteReachesHandler() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        int port = listen(deps(() -> context), post("/api/backups/heartbeat", Access.TOKEN, 1024, Upload.JSON,
                false, false, false, req -> {
                    hits.incrementAndGet();
                    text(req, 200, "ok");
                }));
        assertEquals(200, call(port, "POST", "/api/backups/heartbeat", null, "application/json", null, bytes("{}")).status);
        assertEquals(200, call(port, "POST", "/api/backups/heartbeat", viewerCookie, "application/json", null, bytes("{}")).status);
        assertEquals(200, call(port, "POST", "/api/backups/heartbeat", null, "application/json",
                "http://evil.example", bytes("{}")).status);
        assertEquals(3, hits.get());
    }

    @Test
    void viewerWriteFollowsWriteChecked() throws Exception {
        AtomicBoolean gated = new AtomicBoolean();
        AtomicBoolean open = new AtomicBoolean();
        int port = listen(deps(() -> context),
                new Route("/api/gated", Set.of("POST"), Access.FULL_SESSION, null, 1024, Upload.JSON,
                        false, false, true, false, req -> {
                            gated.set(true);
                            text(req, 200, "no");
                        }),
                new Route("/api/open", Set.of("POST"), Access.FULL_SESSION, null, 1024, Upload.JSON,
                        false, false, false, false, req -> {
                            open.set(true);
                            text(req, 200, "yes");
                        }));
        Reply denied = call(port, "POST", "/api/gated", viewerCookie, "application/json", null, bytes("{}"));
        assertEquals(403, denied.status);
        assertEquals("read_only_account", error(denied.body));
        assertFalse(gated.get());
        Reply allowed = call(port, "POST", "/api/open", viewerCookie, "application/json", null, bytes("{}"));
        assertEquals(200, allowed.status);
        assertTrue(open.get());
    }

    @Test
    void noneUploadRejectsTextPlainBodyWithoutOrigin() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), new Route("/api/mods/configs", Set.of("POST"), Access.FULL_SESSION,
                null, 0, Upload.NONE, false, false, true, false, req -> {
                    ran.set(true);
                    text(req, 200, "ok");
                }));
        Reply reply = call(port, "POST", "/api/mods/configs", cookie, "text/plain", null, bytes("x=1"));
        assertEquals(403, reply.status);
        assertEquals("cross_site", error(reply.body));
        assertFalse(ran.get());
    }

    @Test
    void bodylessNoneWriteNeedsNoContentType() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), new Route("/api/crashes/scan", Set.of("POST"), Access.FULL_SESSION,
                null, 0, Upload.NONE, false, false, true, false, req -> {
                    ran.set(true);
                    text(req, 200, "ok");
                }));
        Reply reply = call(port, "POST", "/api/crashes/scan", cookie, null, null, null);
        assertEquals(200, reply.status);
        assertTrue(ran.get());
    }

    @Test
    void octetStreamRouteWantsOctetStream() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        int port = listen(deps(() -> context), post("/api/spark/upload", Access.FULL_SESSION, 0,
                Upload.OCTET_STREAM, false, false, false, req -> {
                    hits.incrementAndGet();
                    text(req, 200, "ok");
                }));
        assertEquals(403, call(port, "POST", "/api/spark/upload", cookie, "application/json", null, bytes("{}")).status);
        assertEquals(403, call(port, "POST", "/api/spark/upload", cookie, "text/plain", null, bytes("x")).status);
        assertEquals(0, hits.get());
        assertEquals(200, call(port, "POST", "/api/spark/upload", cookie, "application/octet-stream", null,
                bytes("x")).status);
        assertEquals(1, hits.get());
    }

    @Test
    void sparkImportTurnedOffAnswers403WithThePlainText() throws Exception {
        dev.mcstatus.watchtower.core.net.Internet.useConf(
                () -> dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("SPARK_BYTEBIN_IMPORT=false"));
        int port = listen(deps(() -> context), dev.mcstatus.watchtower.http.routes.SparkRoutes.routes(deps(() -> context)).stream()
                .filter(route -> route.path().equals("/api/spark/import"))
                .findFirst().orElseThrow());
        Reply reply = call(port, "POST", "/api/spark/import", cookie, "application/json", null,
                bytes("{\"url\":\"H5BVV4Annz\"}"));
        assertEquals(403, reply.status);
        JsonObject body = JsonParser.parseString(reply.body).getAsJsonObject();
        assertEquals("turned_off", body.get("error").getAsString());
        assertEquals(dev.mcstatus.watchtower.core.net.OutboundRefused.OFF_COPY, body.get("message").getAsString());
    }

    @Test
    void sparkUploadRowIsOctetStream() {
        Route row = dev.mcstatus.watchtower.http.routes.SparkRoutes.routes(deps(() -> context)).stream()
                .filter(route -> route.path().equals("/api/spark/upload"))
                .findFirst().orElseThrow();
        assertEquals(Upload.OCTET_STREAM, row.upload());
    }

    @Test
    void onlyGatedWritesAreAudited() throws Exception {
        List<String> events = new ArrayList<>();
        AtomicInteger audits = new AtomicInteger();
        int port = listen(deps(() -> context, new AtomicInteger(), events, audits),
                new Route("/api/auth/totp", Set.of("POST"), Access.PUBLIC, null, 1024, Upload.JSON,
                        false, false, true, false, req -> text(req, 200, "ok")),
                new Route("/api/me/theme", Set.of("POST"), Access.SIGNED_IN, null, 1024, Upload.JSON,
                        false, false, true, false, req -> text(req, 200, "ok")),
                new Route("/api/settings", Set.of("POST"), Access.FULL_SESSION, null, 1024, Upload.JSON,
                        false, false, true, false, req -> text(req, 200, "ok")));
        assertEquals(200, post(port, "/api/auth/totp", null, "application/json", bytes("{}")).status);
        assertEquals(200, post(port, "/api/me/theme", cookie, "application/json", bytes("{}")).status);
        assertEquals(0, audits.get());
        assertEquals(200, post(port, "/api/settings", cookie, "application/json", bytes("{}")).status);
        assertEquals(List.of("api_write"), events);
    }

    @Test
    void checksRunSameSiteThenReadOnlyThenRole() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        int port = listen(deps(() -> context), new Route("/api/accounts", Set.of("POST"), Access.ROLE_OWNER, null,
                1024, Upload.JSON, false, false, true, false, req -> {
                    ran.set(true);
                    text(req, 200, "ok");
                }));
        Reply crossSite = call(port, "POST", "/api/accounts", viewerCookie, "application/json",
                "http://evil.example", bytes("{}"));
        assertEquals("cross_site", error(crossSite.body));
        Reply viewer = call(port, "POST", "/api/accounts", viewerCookie, "application/json", null, bytes("{}"));
        assertEquals(403, viewer.status);
        assertEquals("read_only_account", error(viewer.body));
        assertFalse(ran.get());
    }

    private Deps deps(Supplier<ServerContext> server) {
        return deps(server, new AtomicInteger(), new ArrayList<>(), new AtomicInteger());
    }

    private Deps deps(Supplier<ServerContext> server, AtomicInteger invalidations,
                      List<String> events, AtomicInteger audits) {
        return new Deps(ALLOWED, server, invalidations::incrementAndGet,
                (event, session, target, detail, ip) -> {
                    events.add(event);
                    audits.incrementAndGet();
                }, () -> null);
    }

    private int listen(Deps deps, Route... routes) throws IOException {
        if (http != null) {
            http.stop(0);
        }
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        new RouteTable(List.of(routes)).bind(http, deps);
        http.start();
        return http.getAddress().getPort();
    }

    private static Route get(String path, Access access, boolean needsServer, Route.Handler handler) {
        return new Route(path, Set.of("GET"), access, null, 0, Upload.NONE,
                false, false, true, needsServer, handler);
    }

    private static Route post(String path, Access access, int bodyCap, Upload upload,
                              boolean selfAudited, boolean changesOverview, boolean needsServer,
                              Route.Handler handler) {
        return new Route(path, Set.of("POST"), access, null, bodyCap, upload,
                selfAudited, changesOverview, true, needsServer, handler);
    }

    private Reply get(int port, String path, String cookieHeader) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (cookieHeader != null) {
            request.header("Cookie", cookieHeader);
        }
        return send(request.GET().build());
    }

    private Reply post(int port, String path, String cookieHeader, String contentType, byte[] body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (cookieHeader != null) {
            request.header("Cookie", cookieHeader);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        request.POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return send(request.build());
    }

    private Reply call(int port, String method, String path, String cookieHeader, String contentType,
                       String origin, byte[] body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (cookieHeader != null) {
            request.header("Cookie", cookieHeader);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (origin != null) {
            request.header("Origin", origin);
        }
        request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        return send(request.build());
    }

    private Reply send(HttpRequest request) throws Exception {
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body(), response.headers().firstValue("Allow").orElse(null));
    }

    private static void text(Request req, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        req.exchange().sendResponseHeaders(status, bytes.length);
        req.exchange().getResponseBody().write(bytes);
        req.exchange().close();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject json(String body) {
        return JsonParser.parseString(body).getAsJsonObject();
    }

    private static String error(String body) {
        return json(body).get("error").getAsString();
    }

    private static String message(String body) {
        return json(body).get("message").getAsString();
    }

    private static Set<String> allow(String header) {
        if (header == null || header.isBlank()) {
            return Set.of();
        }
        Set<String> listed = new java.util.LinkedHashSet<>();
        for (String part : header.split(",")) {
            listed.add(part.trim());
        }
        return listed;
    }

    private static List<String> raw(int port, String target, String host) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: " + host
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String status = in.readLine();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
            }
            String body = in.lines().collect(java.util.stream.Collectors.joining("\n"));
            return List.of(status, body);
        }
    }

    private record Reply(int status, String body, String allow) {
    }
}
