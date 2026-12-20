package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;

/**
 * A small local HTTP server that runs the four storage handlers the way {@code DashboardHttpServer} does, through the
 * real route rows and {@code RequestPolicy}, so the owner, write and same-site checks are the ones the dashboard applies. The test makes
 * a session per role.
 */
final class StorageRoutesKit implements AutoCloseable {

    record Reply(int code, JsonObject body) {
    }

    private static final Gson GSON = new Gson();

    private final HttpServer http;
    private final HttpClient client = HttpClient.newHttpClient();
    private final Path server;
    private final FakeServerContext context;

    StorageRoutesKit(Path server) throws IOException {
        this.server = server;
        this.context = new FakeServerContext(server);
        dev.mcstatus.watchtower.runtime.ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        route("/api/storage/engine");
        route("/api/storage/cancel");
        route("/api/storage/recovery");
        route("/api/storage/full-detail");
        http.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        http.start();
    }

    /** The real route row and the real policy answer first; the test makes a session per role. */
    private void route(String path) {
        dev.mcstatus.watchtower.http.routes.Deps deps = new dev.mcstatus.watchtower.http.routes.Deps(
                java.util.Set.of("127.0.0.1", "localhost"), () -> context, () -> {
                }, (event, session, target, detail, ip) -> {
                }, () -> null);
        dev.mcstatus.watchtower.http.Route row = StorageRoutes.routes(deps).stream()
                .filter(r -> r.path().equals(path)).findFirst().orElseThrow();
        http.createContext(path, dev.mcstatus.watchtower.http.RequestPolicy.wrap(row, deps));
    }

    private String cookieFor(String role) {
        AccountRole accountRole = AccountRole.fromWire(role);
        String id = accountRole == AccountRole.OWNER
                ? DashboardAuthServices.store().ownerAccount().id : "acct-" + accountRole.wire();
        SessionManager.SessionState s = DashboardAuthServices.sessions().createSession(
                id, accountRole.wire() + "-user", accountRole, false, false, false,
                SessionManager.DEFAULT_TTL_SECONDS);
        return SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(s);
    }

    Reply post(String path, String body) throws Exception {
        return post(path, body, "owner");
    }

    Reply post(String path, String body, String role) throws Exception {
        return send("POST", path, body, role);
    }

    /** A POST with extra or replaced request headers, for the cross-site checks. */
    Reply postWith(String path, String body, java.util.Map<String, String> headers) throws Exception {
        return send("POST", path, body, "owner", headers);
    }

    Reply send(String method, String path, String body, String role) throws Exception {
        return send(method, path, body, role, java.util.Map.of());
    }

    private Reply send(String method, String path, String body, String role, java.util.Map<String, String> headers)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                        + http.getAddress().getPort() + path))
                .header("Cookie", cookieFor(role));
        if (!headers.containsKey("Content-Type")) {
            request = request.header("Content-Type", "application/json");
        }
        for (java.util.Map.Entry<String, String> h : headers.entrySet()) {
            request = request.header(h.getKey(), h.getValue());
        }
        request = body == null
                ? request.method(method, HttpRequest.BodyPublishers.noBody())
                : request.method(method, HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        JsonObject json = null;
        try {
            json = GSON.fromJson(response.body(), JsonObject.class);
        } catch (RuntimeException notJson) {
            // a 405 answers with plain text
        }
        return new Reply(response.statusCode(), json);
    }

    /** The storage audit rows, oldest first. */
    List<AuditEvent> storageRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500).stream()
                .filter(e -> e.event().startsWith("storage_"))
                .sorted(java.util.Comparator.comparing(AuditEvent::at))
                .toList();
    }

    @Override
    public void close() {
        http.stop(0);
        DashboardAuthServices.shutdown();
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
    }
}
