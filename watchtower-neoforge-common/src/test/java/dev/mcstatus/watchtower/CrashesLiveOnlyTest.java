package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SparkRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies crashes, crash context, crash acks, and spark profile listing operate live-only from ops-cache
 * with zero saved report files on disk.
 */
class CrashesLiveOnlyTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private AuthRoutesKit kit;
    private final HttpClient client = HttpClient.newHttpClient();
    private FakeServerContext ctx;

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ctx = new FakeServerContext(server);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, JsonObject::new);
        http.createContext("/api/auth/login", DashboardAuthHttp::handleLogin).getFilters().add(new AnswerAlwaysFilter());
        http.createContext("/api/auth/change-password", DashboardAuthHttp::handleChangePassword)
                .getFilters().add(new AnswerAlwaysFilter());
        for (Route r : CrashRoutes.routes(deps)) {
            http.createContext(r.path(), RequestPolicy.wrap(r, deps)).getFilters().add(new AnswerAlwaysFilter());
        }
        for (Route r : SparkRoutes.routes(deps)) {
            if ("/api/spark/profiles".equals(r.path())) {
                http.createContext(r.path(), RequestPolicy.wrap(r, deps)).getFilters().add(new AnswerAlwaysFilter());
            }
        }
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
        kit.makeOwnerReady();
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + path))
                .header("Cookie", kit.ownerSession().cookie())
                .GET()
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String jsonBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + path))
                .header("Cookie", kit.ownerSession().cookie())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void crashesEndpointReadsLiveOpsEntriesAndMergesRunningWithModrinthWithoutReports() throws Exception {
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Files.writeString(crashDir.resolve("crash-watchdog.txt"), """
                ---- Minecraft Crash Report ----
                Description: Watching Server
                java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds
                \tat TRANSFORMER/squaremap@1.3.2/xyz.jpenilla.squaremap.common.util.chunksnapshot.VanillaChunkSnapshotProvider.chunkIfGenerated(VanillaChunkSnapshotProvider.java:97)
                Mod File: squaremap-neoforge-1.3.2.jar
                """, StandardCharsets.UTF_8);

        Path statePath = WatchtowerPaths.statePath(ctx);
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(ctx);
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), statePath);
        StateManager.updateCrashMtimeIndex(statePath, scan.updatedIndex());
        StateManager.updateCrashFingerprintIndex(statePath, scan.updatedFingerprints());
        OpsCacheWriter.applyScanResult(OpsStores.jsonForServer(server), statePath, rollupsPath, scan, "scan");

        JsonObject runningBlock = new JsonObject();
        JsonArray runningMods = JsonParser.parseString(
                "[{\"id\":\"squaremap\",\"version\":\"1.3.2\",\"dependencies\":[{\"modId\":\"minecraft\",\"mandatory\":true,\"in_range\":\"yes\"}]}]")
                .getAsJsonArray();
        runningBlock.add(OpsCacheSchema.RUNNING_MODS_MODS, runningMods);

        JsonObject modrinthBlock = new JsonObject();
        JsonArray modrinthMods = JsonParser.parseString(
                "[{\"id\":\"squaremap\",\"modrinth_outdated\":true,\"modrinth_compatible_version_number\":\"1.3.5\"}]")
                .getAsJsonArray();
        modrinthBlock.add("mods", modrinthMods);

        OpsStores.jsonForServer(server).save(save -> {
            save.document().add(OpsCacheSchema.RUNNING_MODS, runningBlock);
            save.document().add(OpsCacheSchema.MODRINTH_SCAN, modrinthBlock);
        });

        assertTrue(StorageHandles.reportStore(WatchtowerPaths.reportDir(ctx)).listReports().isEmpty(),
                "zero report files on disk");

        HttpResponse<String> resp = get("/api/crashes");
        assertEquals(200, resp.statusCode(), resp.body());
        JsonObject grouped = GSON.fromJson(resp.body(), JsonObject.class);
        assertEquals(1, grouped.get("count").getAsInt());
        JsonObject member = grouped.getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals("crash-watchdog.txt", member.get("file").getAsString());
        assertEquals("squaremap-neoforge", member.get("mod_file").getAsString());
        assertEquals(60_000, member.get("watchdog_tick_ms").getAsInt());
        assertTrue(member.getAsJsonArray("stack_frames").size() > 0);
        assertNotNull(member.getAsJsonObject("fix_plan"));
    }

    @Test
    void crashAckRuleIdAndCrashContextWorkLiveWithoutReports() throws Exception {
        OpsStores.jsonForServer(server).save(save -> {
            JsonObject crashes = new JsonObject();
            crashes.add(OpsCacheSchema.CRASHES_ENTRIES, JsonParser.parseString(
                    "[{\"file\":\"crash-2026-12-17.txt\",\"mtime\":1797500000,\"rule_id\":\"crash.live.watchdog\",\"display_label\":\"Watchdog stall\"}]")
                    .getAsJsonArray());
            save.document().add(OpsCacheSchema.CRASHES, crashes);
        });
        assertTrue(StorageHandles.reportStore(WatchtowerPaths.reportDir(ctx)).listReports().isEmpty(),
                "zero report files on disk");

        HttpResponse<String> ctxResp = get("/api/crashes/context?file=crash-2026-12-17.txt&minutes=10");
        assertEquals(200, ctxResp.statusCode(), ctxResp.body());
        JsonObject ctxJson = GSON.fromJson(ctxResp.body(), JsonObject.class);
        assertEquals("crash-2026-12-17.txt", ctxJson.get("file").getAsString());
        assertTrue(ctxJson.has("pre_crash"));

        HttpResponse<String> ackResp = post("/api/crashes/ack", "{\"file\":\"crash-2026-12-17.txt\",\"reviewed\":true}");
        assertEquals(200, ackResp.statusCode(), ackResp.body());
        JsonObject acks = StateManager.getAcknowledgedCrashes(WatchtowerPaths.statePath(ctx));
        assertEquals("crash.live.watchdog", acks.getAsJsonObject("crash-2026-12-17.txt").get("rule_id").getAsString());
    }

    @Test
    void sparkProfilesOmitsReportProfilePathEvenWhenReportExists() throws Exception {
        Path reportDir = WatchtowerPaths.reportDir(ctx);
        Files.createDirectories(reportDir);
        Files.writeString(reportDir.resolve("facts-2026-12-17.json"),
                "{\"optional\":{\"spark_profile\":{\"source_path\":\"spark/report.sparkprofile\"}}}",
                StandardCharsets.UTF_8);

        HttpResponse<String> resp = get("/api/spark/profiles");
        assertEquals(200, resp.statusCode(), resp.body());
        JsonObject body = GSON.fromJson(resp.body(), JsonObject.class);
        assertFalse(body.has("report_profile_path") && !body.get("report_profile_path").isJsonNull(),
                "report_profile_path should be omitted or null");
    }
}
