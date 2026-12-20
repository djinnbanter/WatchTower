package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.ModRoutes;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Beta.5 task 1.1: POST /api/modrinth/cache/clear empties the cache and starts a scan, admins and owner only. */
class ModrinthCacheClearRouteTest {

    private static final String PATH = "/api/modrinth/cache/clear";

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private WatchtowerRuntimeState state;
    private final List<Runnable> handedOff = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("ModrinthCacheClearRouteTest"));
        jobs.bindServerExecutor(handedOff::add); // the scan is handed off but never run here
        state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);

        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.conf(server), "MODRINTH_LOOKUP=true" + System.lineSeparator());
        Files.writeString(WatchtowerFiles.modrinthCache(server), "{\"schema\":3,\"entries\":{}}");

        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        Route clear = ModRoutes.routes(deps).stream().filter(r -> PATH.equals(r.path())).findFirst().orElseThrow();
        assertEquals(Access.ROLE_ADMIN, clear.access());
        http.createContext(PATH, RequestPolicy.wrap(clear, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        kit.makeOwnerReady();
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
        ModRuntime.clear();
    }

    @Test
    void viewerIsRefused() throws Exception {
        String viewer = kit.roleSession("vera", AccountRole.VIEWER).cookie();
        assertEquals(403, kit.post(PATH, "{}", viewer).code());
        assertTrue(Files.exists(WatchtowerFiles.modrinthCache(server)), "a refused call deletes nothing");
        assertFalse(state.isModrinthScanRunning());
    }

    @Test
    void adminClearsTheCacheAndStartsTheScan() throws Exception {
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        AuthRoutesKit.Reply reply = kit.post(PATH, "{}", admin);
        assertEquals(200, reply.code(), String.valueOf(reply.body()));
        assertEquals("ok", reply.body().get("result").getAsString());
        assertTrue(reply.body().get("scan_started").getAsBoolean());
        assertFalse(Files.exists(WatchtowerFiles.modrinthCache(server)));
        assertTrue(state.isModrinthScanRunning());
        assertEquals(1, handedOff.size());
    }

    @Test
    void runningScanAnswers409AndKeepsTheCache() throws Exception {
        assertTrue(state.tryBeginModrinthScan());
        String admin = kit.roleSession("ada", AccountRole.ADMIN).cookie();
        AuthRoutesKit.Reply reply = kit.post(PATH, "{}", admin);
        assertEquals(409, reply.code());
        assertEquals("scan_running", reply.body().get("error").getAsString());
        assertTrue(Files.exists(WatchtowerFiles.modrinthCache(server)));
    }
}
