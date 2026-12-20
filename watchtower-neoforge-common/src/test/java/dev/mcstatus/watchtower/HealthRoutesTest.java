package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.SingleFlight;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 T6: {@code GET /api/health/jobs}, owner only, through the real dashboard and its real request gate. */
class HealthRoutesTest {

    @TempDir
    Path serverDir;

    private Jobs jobs;
    private DashboardHttpServer dashboard;
    private String ownerCookie;
    private String viewerCookie;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("HealthRoutesTest"));
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        ownerCookie = cookie(owner.id, "owner", AccountRole.OWNER);
        viewerCookie = cookie("acct-viewer", "viewer", AccountRole.VIEWER);
        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("watchtower.testBuild");
        System.clearProperty("watchtower.fault.job");
        if (dashboard != null) {
            dashboard.stop();
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private static String cookie(String accountId, String name, AccountRole role) {
        SessionManager.SessionState s = DashboardAuthServices.sessions().createSession(
                accountId, name, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return DashboardAuthServices.sessions().cookieValue(s);
    }

    private HttpResponse<String> get(String cookie) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + dashboard.boundPort() + "/api/health/jobs"))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + cookie).GET().build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private void runOnce(String name, boolean fail) {
        SingleFlight<String> flight = jobs.singleFlight(name, Owner.WORLD);
        SingleFlight.Start<String> start = flight.start(() -> {
            if (fail) {
                throw new IllegalStateException("could not read C:\\Users\\alice\\srv\\world\\level.dat"
                        + " or /home/alice/srv/world/level.dat for 10.1.2.3 token=abc123"
                        + " also C:\\Users\\John Smith\\saves\\r.mca and \\\\fileserver\\share\\world\\r.mca"
                        + " and /tmp then done");
            }
            return "ok";
        });
        try {
            ((SingleFlight.Started<String>) start).result().join();
        } catch (CompletionException expected) {
            // the failure is the point: it is counted before the future ends
        }
    }

    private static JsonObject job(JsonObject body, String name) {
        JsonArray list = body.getAsJsonArray("jobs");
        for (int i = 0; i < list.size(); i++) {
            JsonObject j = list.get(i).getAsJsonObject();
            if (name.equals(j.get("name").getAsString())) {
                return j;
            }
        }
        throw new AssertionError("no job " + name + " in " + body);
    }

    @Test
    void ownerSeesJobs() throws Exception {
        runOnce("mods-deep", false);

        HttpResponse<String> reply = get(ownerCookie);

        assertEquals(200, reply.statusCode(), reply.body());
        JsonObject body = JsonParser.parseString(reply.body()).getAsJsonObject();
        assertTrue(body.get("all_running").getAsBoolean(), reply.body());
        assertEquals(0, body.get("failed_count").getAsInt());
        assertEquals("All jobs running", body.get("summary").getAsString());
        JsonObject line = job(body, "mods-deep");
        assertEquals("Mods deep scan", line.get("label").getAsString());
        assertEquals(1, line.get("runs").getAsLong());
        assertEquals(0, line.get("failures").getAsLong());
        assertFalse(line.has("last_error"), "a job that never failed has no error line");
        assertTrue(job(body, DashboardHttpServer.HTTP_POOL).has("kind"), "the dashboard's own pool is listed too");
    }

    @Test
    void viewerGets403() throws Exception {
        runOnce("mods-deep", false);

        HttpResponse<String> reply = get(viewerCookie);

        assertEquals(403, reply.statusCode());
        assertFalse(reply.body().contains("mods-deep"), "a refused request leaks no job names: " + reply.body());
    }

    @Test
    void faultFlagShowsFailure() throws Exception {
        System.setProperty("watchtower.testBuild", "true");
        System.setProperty("watchtower.fault.job", "soft-hang");
        runOnce("soft-hang", false);
        runOnce("mods-deep", false);

        JsonObject body = JsonParser.parseString(get(ownerCookie).body()).getAsJsonObject();

        assertFalse(body.get("all_running").getAsBoolean());
        assertEquals(1, body.get("failed_count").getAsInt());
        assertEquals("1 job failed recently", body.get("summary").getAsString());
        JsonObject failed = job(body, "soft-hang");
        assertEquals(1, failed.get("failures").getAsLong());
        assertTrue(failed.has("last_error_at"));
        String line = failed.get("line").getAsString();
        assertTrue(line.startsWith("Soft-hang watch failed 1 time, last on "), line);
        assertTrue(line.endsWith(" UTC: " + failed.get("last_error").getAsString()), line);
        assertFalse(job(body, "mods-deep").has("line"), "a job that never failed has no failure line");
        assertEquals(0, job(body, "mods-deep").get("failures").getAsLong());
    }

    @Test
    void faultFlagIsIgnoredOutsideATestBuild() throws Exception {
        System.setProperty("watchtower.fault.job", "soft-hang");
        runOnce("soft-hang", false);

        JsonObject body = JsonParser.parseString(get(ownerCookie).body()).getAsJsonObject();

        assertTrue(body.get("all_running").getAsBoolean(), body.toString());
        assertEquals(0, job(body, "soft-hang").get("failures").getAsLong());
    }

    @Test
    void errorTextIsRedacted() throws Exception {
        runOnce("modrinth-scan", true);
        runOnce("soft-hang", true);

        String raw = get(ownerCookie).body();
        JsonObject body = JsonParser.parseString(raw).getAsJsonObject();

        assertEquals("2 jobs failed recently", body.get("summary").getAsString());
        String error = job(body, "modrinth-scan").get("last_error").getAsString();
        assertTrue(error.startsWith("IllegalStateException: could not read"), error);
        for (String leak : new String[] {"alice", "C:\\", "/home/", "level.dat", "10.1.2.3", "abc123",
                "John", "Smith", "fileserver", "share", "r.mca", "/tmp"}) {
            assertFalse(raw.contains(leak), leak + " leaked in " + raw);
        }
        assertTrue(error.contains("then done"), "text around the paths stays: " + error);
    }

    @Test
    void droppedRollupsShowAsOnePlainSentence() throws Exception {
        java.nio.file.Path rollups = WatchtowerPaths.performanceRollupsPath(serverDir);
        dev.mcstatus.watchtower.core.live.MetricsStores.bind(rollups, new dev.mcstatus.watchtower.core.live.RollupSource() {
            @Override public java.util.List<JsonObject> rollupsForHours(int hours) { return java.util.List.of(); }
            @Override public JsonObject rollupSummary(int hours) { return new JsonObject(); }
            @Override public long droppedRollups() { return 3L; }
        });
        try {
            JsonObject body = JsonParser.parseString(get(ownerCookie).body()).getAsJsonObject();
            assertEquals(3L, body.get("storage_dropped_rollups").getAsLong());
            assertEquals("3 performance summaries not saved because the database fell behind",
                    body.get("dropped_line").getAsString());
        } finally {
            dev.mcstatus.watchtower.core.live.MetricsStores.unbind(rollups);
        }
    }

    @Test
    void oneDroppedRollupUsesTheSingularSentence() throws Exception {
        java.nio.file.Path rollups = WatchtowerPaths.performanceRollupsPath(serverDir);
        dev.mcstatus.watchtower.core.live.MetricsStores.bind(rollups, new dev.mcstatus.watchtower.core.live.RollupSource() {
            @Override public java.util.List<JsonObject> rollupsForHours(int hours) { return java.util.List.of(); }
            @Override public JsonObject rollupSummary(int hours) { return new JsonObject(); }
            @Override public long droppedRollups() { return 1L; }
        });
        try {
            JsonObject body = JsonParser.parseString(get(ownerCookie).body()).getAsJsonObject();
            assertEquals("1 performance summary not saved because the database fell behind",
                    body.get("dropped_line").getAsString());
        } finally {
            dev.mcstatus.watchtower.core.live.MetricsStores.unbind(rollups);
        }
    }

    @Test
    void noDroppedLineWhenNothingWasDropped() throws Exception {
        JsonObject body = JsonParser.parseString(get(ownerCookie).body()).getAsJsonObject();
        assertEquals(0L, body.get("storage_dropped_rollups").getAsLong());
        assertEquals("", body.get("dropped_line").getAsString());
    }
}
