package dev.mcstatus.watchtower.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.http.routes.ModRoutes;
import dev.mcstatus.watchtower.http.routes.OnboardingRoutes;
import dev.mcstatus.watchtower.http.routes.ReportRoutes;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 T4b (D12): a begin route whose server-thread handoff is refused ends its lock and answers 503. */
class BeginRoutesRefusedTest {

    private WatchtowerRuntimeState state;

    @BeforeEach
    void setUp() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("BeginRoutesRefusedTest"));
        state = new WatchtowerRuntimeState();
        state.bindJobs(jobs); // no server executor bound: every handoff is refused
        ModRuntime.bindServices(state, null);
    }

    @TempDir
    Path serverDir;

    @AfterEach
    void tearDown() {
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    @Test
    void discoveryStartRefusedEndsTheLock() throws Exception {
        assertEquals(503, call("/api/onboarding/discovery/start"));
        assertFalse(state.isDiscoveryRunning());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastDiscoveryMessage());
    }

    @Test
    void onboardingAuditRefusedEndsTheLock() throws Exception {
        assertEquals(503, call("/api/onboarding/audit"));
        assertFalse(state.isDiscoveryRunning());
    }

    @Test
    void secondStartWhileRunningStillAnswers409() throws Exception {
        assertTrue(state.tryBeginDiscovery());
        assertEquals(409, call("/api/onboarding/discovery/start"));
        assertTrue(state.isDiscoveryRunning());
    }

    // --- Fix round 1 (D9 M8): the Modrinth scan and both compose begins ---

    @Test
    void modrinthScanRefusedEndsTheLock() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerFiles.conf(serverDir), "MODRINTH_LOOKUP=true" + System.lineSeparator());

        assertEquals(503, callWith(ModRoutes::routes, "/api/modrinth/scan", null));
        assertFalse(state.isModrinthScanRunning());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastModrinthScanMessage());
    }

    @Test
    void supportComposeRefusedEndsTheLock() throws Exception {
        seedOpsCache();
        ServerContext server = dirServer();
        DashboardAuthServices.init(server);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState session = new SessionManager.SessionState("s1", owner.id, "owner",
                AccountRole.OWNER, 0L, Long.MAX_VALUE, false, false, false);

        assertEquals(503, callWith(ReportRoutes::routes, "/api/support/compose", session));
        assertFalse(state.isReportRunning());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastReportMessage());
    }

    @Test
    void reportsRunRefusedEndsTheLock() throws Exception {
        seedOpsCache();

        assertEquals(503, callWith(ReportRoutes::routes, "/api/reports/run", null));
        assertFalse(state.isReportRunning());
        assertEquals(WatchtowerRuntimeState.STOPPED_MESSAGE, state.getLastReportMessage());
    }

    private void seedOpsCache() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerFiles.opsCache(serverDir), "{\"schema_version\":1,\"issues\":[]}");
    }

    /** A server that only knows its folder; the route must still never run anything on it directly. */
    private ServerContext dirServer() {
        return (ServerContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ServerContext.class}, (p, m, a) -> {
                    Class<?> type = m.getReturnType();
                    if (m.getName().equals("execute")) {
                        throw new AssertionError("the route must not run work on the server directly");
                    }
                    if (m.getName().equals("serverDirectory")) {
                        return serverDir;
                    }
                    if (m.getName().equals("toString")) {
                        return "dirServer";
                    }
                    if (m.getName().equals("hashCode")) {
                        return System.identityHashCode(p);
                    }
                    if (m.getName().equals("equals")) {
                        return p == a[0];
                    }
                    if (type == boolean.class) {
                        return false;
                    }
                    if (type == int.class) {
                        return 0;
                    }
                    if (type == long.class) {
                        return 0L;
                    }
                    if (type == double.class) {
                        return 0d;
                    }
                    if (type == Optional.class) {
                        return Optional.empty();
                    }
                    if (type == List.class) {
                        return List.of();
                    }
                    if (type == org.slf4j.Logger.class) {
                        return LoggerFactory.getLogger("BeginRoutesRefusedTest");
                    }
                    return null;
                });
    }

    private int callWith(Function<Deps, List<Route>> routes, String path, SessionManager.SessionState session)
            throws Exception {
        ServerContext server = dirServer();
        Deps deps = new Deps(Set.of(), () -> server, () -> { }, (e, s, t, d, ip) -> { }, JsonObject::new);
        Route route = routes.apply(deps).stream().filter(r -> r.path().equals(path)).findFirst().orElseThrow();
        StubExchange ex = new StubExchange();
        route.handler().handle(new Request(ex, session, new byte[0], new JsonObject(), server));
        return ex.code;
    }

    private int call(String path) throws Exception {
        ServerContext server = (ServerContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ServerContext.class}, (p, m, a) -> {
                    throw new AssertionError("the route must not call the server directly: " + m.getName());
                });
        Deps deps = new Deps(Set.of(), () -> server, () -> { }, (e, s, t, d, ip) -> { }, JsonObject::new);
        Route route = OnboardingRoutes.routes(deps).stream().filter(r -> r.path().equals(path)).findFirst()
                .orElseThrow();
        StubExchange ex = new StubExchange();
        route.handler().handle(new Request(ex, null, new byte[0], new JsonObject(), server));
        return ex.code;
    }

    private static final class StubExchange extends HttpExchange {
        int code = -1;
        private final Headers responseHeaders = new Headers();

        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return URI.create("/x"); }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return new ByteArrayInputStream(new byte[0]); }
        @Override public OutputStream getResponseBody() { return new ByteArrayOutputStream(); }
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
