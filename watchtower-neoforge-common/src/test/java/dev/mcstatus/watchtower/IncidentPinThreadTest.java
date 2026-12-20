package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.IncidentRoutes;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pin route copies players and MSPT on the server thread, never on the HTTP handler thread. */
class IncidentPinThreadTest {

    private static final Gson GSON = new Gson();

    /** Records which thread read each live value, and runs tasks on one thread named "Server thread". */
    private static final class ThreadServer extends FakeServerContext {
        final List<String> readers = new CopyOnWriteArrayList<>();
        final ExecutorService serverThread = Executors.newSingleThreadExecutor(r -> new Thread(r, "Server thread"));
        volatile boolean dropTasks;
        volatile boolean refuseTasks;

        ThreadServer(Path dir) {
            super(dir);
        }

        @Override
        public void execute(Runnable task) {
            if (refuseTasks) {
                throw new java.util.concurrent.RejectedExecutionException("stopping");
            }
            if (!dropTasks) {
                serverThread.execute(task);
            }
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            readers.add(Thread.currentThread().getName());
            return List.of();
        }

        @Override
        public int playerCount() {
            readers.add(Thread.currentThread().getName());
            return 0;
        }

        @Override
        public double smoothedMspt() {
            readers.add(Thread.currentThread().getName());
            return 0;
        }
    }

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private ThreadServer ctx;
    private ExecutorService httpThread;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        ctx = new ThreadServer(server);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpThread = Executors.newSingleThreadExecutor(r -> new Thread(r, "HTTP-1"));
        http.setExecutor(httpThread);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route pin = IncidentRoutes.routes(deps).stream()
                .filter(route -> "/api/incidents/pin".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/incidents/pin", RequestPolicy.wrap(pin, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        httpThread.shutdownNow();
        ctx.serverThread.shutdownNow();
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> pin(String cookie) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/incidents/pin"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .timeout(java.time.Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString("{\"note\":\"n\"}"))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void pinReadsPlayersOnTheServerThread() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();

        HttpResponse<String> reply = pin(cookie);

        assertEquals(200, reply.statusCode(), reply.body());
        assertTrue(!ctx.readers.isEmpty(), "the pin read the live values");
        for (String name : ctx.readers) {
            assertEquals("Server thread", name, ctx.readers.toString());
        }
    }

    @Test
    void pinAnswers503WhenTheServerThreadDoesNotRun() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        ctx.dropTasks = true;
        long started = System.nanoTime();

        HttpResponse<String> reply = pin(cookie);

        assertEquals(503, reply.statusCode(), reply.body());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3000, "answers within 3 seconds");
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertEquals("server_busy", json.get("error").getAsString());
        Path incidents = WatchtowerPaths.incidentsDir(ctx);
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.exists(incidents)
                ? java.nio.file.Files.list(incidents) : java.util.stream.Stream.<Path>empty()) {
            assertEquals(0, files.count(), "no incident file is written on a 503");
        }
        assertEquals("The server is busy. Try the pin again in a moment.", json.get("message").getAsString());
    }

    @Test
    void pinAnswers503WhenTheServerRefusesTheTask() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        ctx.refuseTasks = true;

        HttpResponse<String> reply = pin(cookie);

        assertEquals(503, reply.statusCode(), reply.body());
        JsonObject json = GSON.fromJson(reply.body(), JsonObject.class);
        assertEquals("server_busy", json.get("error").getAsString());
        assertEquals("The server is busy. Try the pin again in a moment.", json.get("message").getAsString());
    }
}
