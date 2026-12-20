package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R65 T1: the route row carries the role and the right; the handlers do not repeat them. */
class RouteRulesTest {

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;
    private String ownerCookie;
    private String adminCookie;
    private String viewerCookie;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("RouteRulesTest"));
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        ownerCookie = cookie(owner.id, "owner", AccountRole.OWNER);
        // No stored record, so no stored rights: an admin the owner has granted nothing.
        adminCookie = cookie("acct-admin", "admin", AccountRole.ADMIN);
        viewerCookie = cookie("acct-viewer", "viewer", AccountRole.VIEWER);
        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
    }

    @AfterEach
    void tearDown() {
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

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + dashboard.boundPort() + path))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + cookie).GET().build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String cookie) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + dashboard.boundPort() + path))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + cookie)
                .header("Content-Type", "application/json")
                .header("Sec-Fetch-Site", "same-origin")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String cookie, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + dashboard.boundPort() + path))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + cookie)
                .header("Content-Type", "application/json")
                .header("Sec-Fetch-Site", "same-origin")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static String error(HttpResponse<String> reply) {
        try {
            JsonObject body = JsonParser.parseString(reply.body()).getAsJsonObject();
            return body.has("error") ? body.get("error").getAsString() : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    @Test
    void viewerCannotReadCrashTextOrFolders() throws Exception {
        for (String path : List.of("/api/crashes/report", "/api/crashes/context", "/api/fs/list", "/api/fs/roots")) {
            HttpResponse<String> viewer = get(path, viewerCookie);
            assertEquals(403, viewer.statusCode(), path + " " + viewer.body());
            assertEquals("forbidden", error(viewer), path);
            int admin = get(path, adminCookie).statusCode();
            assertNotEquals(401, admin, path);
            assertNotEquals(403, admin, path);
        }
    }

    @Test
    void adminWithoutCrashesReviewCannotAck() throws Exception {
        for (String path : List.of("/api/issues/ack", "/api/issues/acknowledge-all", "/api/inbox/dismiss",
                "/api/crashes/ack")) {
            HttpResponse<String> reply = post(path, adminCookie);
            assertEquals(403, reply.statusCode(), path + " " + reply.body());
            assertEquals("capability_required", error(reply), path);
        }
        assertNotEquals(403, post("/api/issues/suppress", adminCookie).statusCode(),
                "suppress is outside the ruling and stays open to an admin");
    }

    @Test
    void ownerPassesEveryCapabilityRow() throws Exception {
        for (String path : List.of("/api/issues/ack", "/api/issues/acknowledge-all", "/api/inbox/dismiss",
                "/api/crashes/ack", "/api/crashes/acknowledge-all", "/api/support/compose", "/api/mods/disable",
                "/api/mods/enable", "/api/mods/configs/undo", "/api/mods/mutate/swap", "/api/mods/mutate/batch",
                "/api/mods/mutate/install", "/api/mods/mutate/quarantine", "/api/mods/mutate/undo")) {
            HttpResponse<String> reply = post(path, ownerCookie);
            assertNotEquals("capability_required", error(reply), path + " " + reply.body());
            assertNotEquals(401, reply.statusCode(), path);
        }
        assertNotEquals("capability_required", error(get("/api/mods/configs", ownerCookie)));
    }

    @Test
    void capabilityRefusalNamesTheCapability() throws Exception {
        HttpResponse<String> reply = post("/api/issues/ack", adminCookie);

        assertEquals(403, reply.statusCode(), reply.body());
        JsonObject body = JsonParser.parseString(reply.body()).getAsJsonObject();
        assertEquals("capability_required", body.get("error").getAsString());
        assertEquals("crashes.review", body.get("capability").getAsString());
        assertEquals(RulebookText.say("text.common.refusal_capability_required",
                RulebookText.values("capability", "crashes.review")), body.get("message").getAsString());
        String said = body.get("message").getAsString();
        assertFalse(said.isBlank() || said.startsWith("text."), "a missing key must fail: " + said);
        assertEquals("The owner has not given this account the crashes.review right.", said);
    }

    @Test
    void storageRefusalsComeFromTheRow() throws Exception {
        HttpResponse<String> admin = post("/api/storage/full-detail", adminCookie);
        assertEquals(403, admin.statusCode(), admin.body());
        assertEquals("owner_required", error(admin));
        String sentence = JsonParser.parseString(admin.body()).getAsJsonObject().get("message").getAsString();
        assertEquals(RulebookText.say("text.common.refusal_owner_only", RulebookText.values()), sentence);
        assertFalse(sentence.isBlank() || sentence.startsWith("text."), "a missing key must fail: " + sentence);
        assertFalse(sentence.contains("accounts"), "a storage refusal must not talk about accounts: " + sentence);
        HttpResponse<String> viewer = post("/api/storage/full-detail", viewerCookie);
        assertEquals(403, viewer.statusCode(), viewer.body());
        assertEquals("read_only_account", error(viewer));
        assertNotEquals(403, post("/api/storage/full-detail", ownerCookie).statusCode());
    }

    @Test
    void viewerCannotWriteRulebook() throws Exception {
        // Pins what the removed viewerSwitchIs403AndAudited and viewerUpdateIs403 pinned, now over real HTTP.
        List<AuditEvent> before = auditRows();
        Path conf = WatchtowerFiles.conf(serverDir);
        String confBefore = Files.exists(conf) ? Files.readString(conf) : null;
        List<String> fetched = new ArrayList<>();
        RulebookRoutes.bodySourceForTest = userAgent -> url -> {
            fetched.add(url);
            return new byte[0];
        };
        try {
            String[][] posts = {
                    {"/api/rulebook/rules/switch", "{\"id\":\"crash.create.contraption-null-axis\",\"on\":false}"},
                    {"/api/rulebook/update", "{\"action\":\"check\"}"}};
            int denied = 0;
            for (String[] post : posts) {
                HttpResponse<String> reply = post(post[0], viewerCookie, post[1]);
                assertEquals(403, reply.statusCode(), post[0] + " " + reply.body());
                assertEquals("read_only_account", error(reply), post[0]);
                denied++;
                List<AuditEvent> rows = auditRows();
                assertEquals(before.size() + denied, rows.size(), rows.toString());
                List<AuditEvent> mine = rows.stream().filter(e -> e.target() != null && e.target().contains(post[0])).toList();
                assertEquals(1, mine.size(), "one row for " + post[0] + ": " + rows);
                assertEquals("write_denied", mine.get(0).event(), rows.toString());
            }
            assertEquals(denied, auditRows().stream().filter(e -> e.event().equals("write_denied")).count());
            assertTrue(auditRows().stream().noneMatch(e -> e.event().equals("rulebook_update")
                    || e.event().equals("rule_switched") || e.event().equals("rule_switch_cleared") || e.event().equals("conf_line_written")),
                    auditRows().toString());
            Path state = WatchtowerPaths.statePath(serverDir);
            assertFalse(Files.exists(state) && Files.readString(state).contains("rulebook_switches"),
                    "no switch was written");
            assertEquals(confBefore, Files.exists(conf) ? Files.readString(conf) : null, "conf unchanged");
            assertEquals(List.of(), fetched, "no outbound fetch");
        } finally {
            RulebookRoutes.bodySourceForTest = null;
        }
        for (String path : List.of("/api/rulebook/rules/switch", "/api/rulebook/update")) {
            assertNotEquals(403, post(path, adminCookie).statusCode(), path);
        }
    }

    private List<AuditEvent> auditRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(serverDir)).recent(500);
    }

    @Test
    void handlersDoNoOwnChecks() throws Exception {
        Path base = Path.of("src/main/java/dev/mcstatus/watchtower");
        if (!Files.isDirectory(base)) {
            base = Path.of("watchtower-neoforge-common").resolve(base);
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> routes = Files.list(base.resolve("http/routes"))) {
            routes.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
        }
        for (String name : List.of("StorageRoutes.java", "RulebookRoutes.java", "ModMutateHttp.java")) {
            files.add(base.resolve(name));
        }
        List<String> banned = List.of("requireCapability(", "requireModsMutate(", "requireAdminOrOwner(",
                "role().canManageAccounts()", "role().canWrite()");
        List<String> hits = new ArrayList<>();
        for (Path file : files) {
            String text = Files.readString(file).replace("\r\n", "\n");
            for (String line : text.split("\n")) {
                for (String needle : banned) {
                    if (line.contains(needle)) {
                        boolean internetUseRule = file.getFileName().toString().equals("SettingsRoutes.java")
                                && line.contains("session().role().canManageAccounts()");
                        if (!internetUseRule) {
                            hits.add(file.getFileName() + ": " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), String.join("\n", hits));
    }
}
