package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.IssueListBuilder;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.IssueRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies live-only mod_update inbox items from {@code ops.modrinth_scan.updates} and issue review metadata
 * retention in both {@code acknowledged_issues} and {@code issues_live}.
 */
class IssuesHistoryLiveTest {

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
        for (Route r : IssueRoutes.routes(deps)) {
            http.createContext(r.path(), RequestPolicy.wrap(r, deps)).getFilters().add(new AnswerAlwaysFilter());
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
    void inboxReadsModUpdatesFromLiveModrinthScanWithoutReports() throws Exception {
        OpsStores.jsonForServer(server).save(save -> {
            JsonObject scan = new JsonObject();
            scan.add("updates", JsonParser.parseString(
                    "[{\"mod_id\":\"lithium\",\"title\":\"Lithium\",\"latest_compatible\":\"0.14.3\",\"modrinth_compatible_url\":\"https://modrinth.com/mod/lithium/version/0.14.3\"}]")
                    .getAsJsonArray());
            save.document().add(OpsCacheSchema.MODRINTH_SCAN, scan);
        });
        assertTrue(StorageHandles.reportStore(WatchtowerPaths.reportDir(ctx)).listReports().isEmpty(),
                "zero report files on disk");

        HttpResponse<String> inboxResp = get("/api/inbox");
        assertEquals(200, inboxResp.statusCode(), inboxResp.body());
        JsonObject inbox = GSON.fromJson(inboxResp.body(), JsonObject.class);
        JsonObject item = inbox.getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals("mod_update:lithium", item.get("id").getAsString());
        assertEquals("Lithium update available", item.get("title").getAsString());
        assertTrue(item.get("body").getAsString().contains("0.14.3"));

        HttpResponse<String> dismissResp = post("/api/inbox/dismiss", "{\"id\":\"mod_update:lithium\"}");
        assertEquals(200, dismissResp.statusCode(), dismissResp.body());

        HttpResponse<String> afterResp = get("/api/inbox");
        assertEquals(200, afterResp.statusCode());
        assertEquals(0, GSON.fromJson(afterResp.body(), JsonObject.class).getAsJsonArray("items").size());
    }

    @Test
    void ackAndAckAllCaptureAndRetainMetadataInStateAndIssuesLive() throws Exception {
        OpsStores.jsonForServer(server).save(save -> {
            IssuesLiveStore.writeAll(save.document(), List.of(
                    IssuesLiveRecord.builder()
                            .id("DISK_HIGH")
                            .key("DISK_HIGH")
                            .severity("critical")
                            .status(IssuesLiveSchema.STATUS_OPEN)
                            .message("Server disk is 94% full")
                            .addEvidenceRef("/srv/world: 47.2 GB of 50 GB")
                            .firstSeen("2026-12-17T08:00:00Z")
                            .lastSeen("2026-12-17T09:00:00Z")
                            .build()),
                    "2026-12-17T09:00:00Z");
            JsonObject modIssues = new JsonObject();
            modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, JsonParser.parseString(
                    "[{\"mod_id\":\"create\",\"title\":\"Create logger errors\",\"severity\":\"warning\",\"sample_line\":\"[ERROR] Flywheel init failed\"}]")
                    .getAsJsonArray());
            save.document().add(OpsCacheSchema.MOD_ISSUES, modIssues);
            JsonObject lagIssues = new JsonObject();
            lagIssues.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, JsonParser.parseString(
                    "[{\"incident_id\":\"inc-1\",\"title\":\"Tick lag spike\",\"severity\":\"critical\",\"narrative\":\"MSPT stayed above 70ms\"}]")
                    .getAsJsonArray());
            save.document().add(OpsCacheSchema.LAG_ISSUES, lagIssues);
        });

        HttpResponse<String> ackResp = post("/api/issues/ack", "{\"id\":\"issue:DISK_HIGH\",\"reviewed\":true}");
        assertEquals(200, ackResp.statusCode(), ackResp.body());

        HttpResponse<String> ackAllResp = post("/api/issues/acknowledge-all",
                "{\"ids\":[\"mod:create\",\"lag:inc-1\"]}");
        assertEquals(200, ackAllResp.statusCode(), ackAllResp.body());

        JsonObject acks = StateManager.getAcknowledgedIssues(WatchtowerPaths.statePath(ctx));
        JsonObject diskAck = acks.getAsJsonObject("issue:DISK_HIGH");
        assertEquals("Server disk is 94% full", diskAck.get("title").getAsString());
        assertEquals("critical", diskAck.get("severity").getAsString());
        assertEquals("/srv/world: 47.2 GB of 50 GB", diskAck.get("evidence").getAsString());

        JsonObject modAck = acks.getAsJsonObject("mod:create");
        assertEquals("Create logger errors", modAck.get("title").getAsString());
        assertEquals("warning", modAck.get("severity").getAsString());
        assertEquals("[ERROR] Flywheel init failed", modAck.get("evidence").getAsString());

        JsonObject lagAck = acks.getAsJsonObject("lag:inc-1");
        assertEquals("Tick lag spike", lagAck.get("title").getAsString());
        assertEquals("critical", lagAck.get("severity").getAsString());
        assertEquals("MSPT stayed above 70ms", lagAck.get("evidence").getAsString());

        // Simulate clearing the underlying conditions and resolving DISK_HIGH; retained fields stay in both stores.
        JsonObject doc = OpsStores.jsonForServer(server).save(save -> {
            save.document().remove(OpsCacheSchema.MOD_ISSUES);
            save.document().remove(OpsCacheSchema.LAG_ISSUES);
            List<IssuesLiveRecord> resolved = IssuesLiveStore.resolve(
                    IssuesLiveStore.readAll(save.document()), "DISK_HIGH", "2026-12-17T10:00:00Z");
            IssuesLiveStore.writeAll(save.document(), resolved, "2026-12-17T10:00:00Z");
        });

        List<IssuesLiveRecord> live = IssuesLiveStore.readAll(doc);
        assertEquals(3, live.size());
        IssuesLiveRecord modRow = live.stream().filter(r -> "mod:create".equals(r.id())).findFirst().orElseThrow();
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, modRow.status());
        assertEquals("Create logger errors", modRow.message());
        assertEquals("warning", modRow.severity());
        assertEquals(List.of("[ERROR] Flywheel init failed"), modRow.evidenceRefs());

        JsonArray list = IssueListBuilder.build(doc, new JsonObject(), List.of());
        JsonObject diskListRow = null;
        for (var el : list) {
            JsonObject row = el.getAsJsonObject();
            if ("issue:DISK_HIGH".equals(row.get("key").getAsString())) {
                diskListRow = row;
                break;
            }
        }
        assertEquals("2026-12-17T10:00:00Z", diskListRow.get("resolved_at").getAsString());
        assertEquals(List.of("/srv/world: 47.2 GB of 50 GB"),
                List.of(diskListRow.getAsJsonArray("evidence_refs").get(0).getAsString()));
    }
}
