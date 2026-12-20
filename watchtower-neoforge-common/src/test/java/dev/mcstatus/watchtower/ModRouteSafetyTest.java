package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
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
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** RC batch B: mod routes never echo exception text, and quarantine and its undo need mods.disable. */
class ModRouteSafetyTest {

    private static final String QUARANTINE = "/api/mods/mutate/quarantine";
    private static final String UNDO = "/api/mods/mutate/undo";

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;
    private Jobs jobs;
    private String ownerCookie;
    private String disableCookie;
    private String mutateCookie;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("ModRouteSafetyTest"));
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerFiles.root(serverDir).resolve("watchtower.conf"), "MOD_MUTATE_ENABLED=true\n");
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
        ownerCookie = cookie(owner.id, "owner", AccountRole.OWNER);
        disableCookie = accountWith("dina", AccountCapabilities.MODS_DISABLE, owner.id);
        mutateCookie = accountWith("mike", AccountCapabilities.MODS_MUTATE, owner.id);
        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
    }

    @AfterEach
    void tearDown() {
        if (jobs != null) {
            jobs.stopAll(java.time.Duration.ofSeconds(5));
        }
        if (dashboard != null) {
            dashboard.stop();
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private static String accountWith(String name, String capability, String ownerId) throws Exception {
        DashboardAuthServices.store().createAccount(name, AccountRole.ADMIN, ownerId);
        String id = DashboardAuthServices.store().findByUsername(name).id;
        DashboardAuthServices.store().setCapabilities(id, List.of(capability));
        return cookie(id, name, AccountRole.ADMIN);
    }

    private static String cookie(String accountId, String name, AccountRole role) {
        SessionManager.SessionState s = DashboardAuthServices.sessions().createSession(
                accountId, name, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return DashboardAuthServices.sessions().cookieValue(s);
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

    private String quarantineBackup() throws Exception {
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Files.writeString(mods.resolve("x-1.0.jar"), "jar");
        var made = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverDir)).createBackup(
                mods, "x", "x-1.0.jar", "1.0", "quarantined", "job1", "a", "a", ModMutateJob.KIND_QUARANTINE);
        assertTrue(made.ok(), String.valueOf(made.message()));
        return made.record().backup_id;
    }

    @Test
    void quarantineNeedsModsDisable() throws Exception {
        String body = "{\"mod_id\":\"x\",\"confirm\":true}";
        HttpResponse<String> refused = post(QUARANTINE, mutateCookie, body);
        assertEquals(403, refused.statusCode(), refused.body());
        assertEquals("capability_required", error(refused));
        assertNotEquals("capability_required", error(post(QUARANTINE, disableCookie, body)));
        assertNotEquals("capability_required", error(post(QUARANTINE, ownerCookie, body)));
    }

    @Test
    void undoOfAQuarantineNeedsModsDisable() throws Exception {
        String id = quarantineBackup();
        String byBackup = "{\"backup_id\":\"" + id + "\",\"confirm\":true}";
        String byMod = "{\"mod_id\":\"x\",\"confirm\":true}";
        for (String body : List.of(byBackup, byMod)) {
            HttpResponse<String> refused = post(UNDO, mutateCookie, body);
            assertEquals(403, refused.statusCode(), refused.body());
            assertEquals("capability_required", error(refused));
            assertEquals("mods.disable", JsonParser.parseString(refused.body()).getAsJsonObject()
                    .get("capability").getAsString());
        }
        assertNotEquals("capability_required", error(post(UNDO, ownerCookie, byBackup)));
    }

    @Test
    void undoOfAnythingElseKeepsModsMutate() throws Exception {
        String body = "{\"backup_id\":\"bak_missing\",\"confirm\":true}";
        assertNotEquals("capability_required", error(post(UNDO, mutateCookie, body)));
    }


    private String backupOfKind(String mod, String jar, String kind, String jobId, String createdAtHint) throws Exception {
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Files.writeString(mods.resolve(jar), "jar");
        var made = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverDir)).createBackup(
                mods, mod, jar, "1.0", createdAtHint, jobId, "a", "a", kind);
        assertTrue(made.ok(), String.valueOf(made.message()));
        return made.record().backup_id;
    }

    @Test
    void arrayFormIdsDoNotSlipPastTheUndoGate() throws Exception {
        String id = quarantineBackup();
        for (String body : List.of(
                "{\"backup_id\":[\"" + id + "\"],\"confirm\":true}",
                "{\"mod_id\":[\"x\"],\"confirm\":true}")) {
            HttpResponse<String> refused = post(UNDO, mutateCookie, body);
            assertEquals(403, refused.statusCode(), body + " -> " + refused.body());
            assertEquals("capability_required", error(refused));
        }
    }

    @Test
    void undoByModIdUsesTheBackupTheGateChecked() throws Exception {
        backupOfKind("x", "x-1.0.jar", ModMutateJob.KIND_SWAP, "j0", "swap");
        Thread.sleep(1100); // created_at has second precision
        String quarantine = backupOfKind("x", "x-2.0.jar", ModMutateJob.KIND_QUARANTINE, "j1", "quarantined");
        HttpResponse<String> ok = post(UNDO, ownerCookie, "{\"mod_id\":\"x\",\"confirm\":true}");
        assertEquals(202, ok.statusCode(), ok.body());
        String used = JsonParser.parseString(ok.body()).getAsJsonObject().getAsJsonObject("job")
                .get("backup_id").getAsString();
        assertEquals(quarantine, used);
    }

    @Test
    void modsMutateAloneCanStillUndoARealSwap() throws Exception {
        String id = backupOfKind("x", "x-1.0.jar", ModMutateJob.KIND_SWAP, "j0", "swapped");
        HttpResponse<String> reply = post(UNDO, mutateCookie, "{\"backup_id\":\"" + id + "\",\"confirm\":true}");
        assertEquals(202, reply.statusCode(), reply.body());
    }

    @Test
    void aFailingModRouteAnswers500WithoutExceptionTextOrPaths() throws Exception {
        ModRuntime.clear(); // requireState() now throws "Watchtower runtime state is not bound"
        HttpResponse<String> reply = post("/api/mods/mutate/swap", ownerCookie, "{\"mod_id\":\"x\",\"confirm\":true}");
        assertEquals(500, reply.statusCode(), reply.body());
        assertFalse(reply.body().contains("not bound"), reply.body());
        assertFalse(reply.body().contains("IllegalState"), reply.body());
        assertFalse(reply.body().contains(serverDir.toString()), reply.body());
        assertFalse(reply.body().contains(".java"), reply.body());
    }
    @Test
    void noModRouteSendsExceptionTextToTheBrowser() throws Exception {
        Path base = Files.isDirectory(Path.of("src/main")) ? Path.of("src/main")
                : Path.of("watchtower-neoforge-common/src/main");
        for (String file : List.of("http/routes/ModRoutes.java", "ModMutateHttp.java")) {
            String routes = Files.readString(base.resolve("java/dev/mcstatus/watchtower/" + file))
                    .replace("\r\n", "\n");
            for (String line : routes.split("\n")) {
                String code = line.strip();
                if (code.startsWith("//") || code.startsWith("*") || code.contains("logger()")) {
                    continue;
                }
                if (code.contains("DashboardHttpServer.send") || code.contains("addProperty(")
                        || code.contains("sendError(") || code.contains("e.getMessage() != null")) {
                    assertFalse(code.matches(".*\\b(e|ex|failure|error)\\.(getMessage|toString)\\(\\).*"),
                            "an exception's text reaches the browser in " + file + ": " + code);
                }
            }
        }
    }
}
