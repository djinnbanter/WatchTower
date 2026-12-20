package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import dev.mcstatus.watchtower.runtime.ModRuntime;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T7a: the Internet use switches in {@code POST /api/settings}. The owner may change them, any other signed-in
 * role is refused, every change is audited, and a name or value the list does not know is a plain 400.
 */
class SettingsInternetUseHttpTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private String owner;
    private String admin;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        ModRuntime.set(ctx, null);
        DashboardAuthServices.init(ctx);
        ModRuntime.bindServices(null, new WatchtowerScheduler());
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        owner = cookie(o, AccountRole.OWNER);
        DashboardAuthServices.store().createAccount("helper", AccountRole.ADMIN, o.id);
        admin = cookie(DashboardAuthServices.store().findByUsername("helper"), AccountRole.ADMIN);

        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        Route settings = SettingsRoutes.routes(deps).stream()
                .filter(route -> "/api/settings".equals(route.path()))
                .findFirst()
                .orElseThrow();
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/settings", RequestPolicy.wrap(settings, deps)).getFilters().add(new AnswerAlwaysFilter());
        http.start();
    }

    @AfterEach
    void stop() {
        http.stop(0);
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private static String cookie(DashboardAuthRecord who, AccountRole role) {
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                who.id, who.username, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);
    }

    private HttpResponse<String> post(String cookie, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                        + "/api/settings"))
                .header("Content-Type", "application/json")
                .header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private List<AuditEvent> settingsRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500).stream()
                .filter(e -> "settings_changed".equals(e.event()))
                .toList();
    }

    private Path writeConf(String text) throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, text, StandardCharsets.UTF_8);
        return conf;
    }

    @Test
    void ownerAllowedAndEveryChangeIsAudited() throws Exception {
        Path conf = writeConf("# kept\nLOOKBACK_HOURS=12\n");
        HttpResponse<String> reply = post(owner, "{\"internetUse\":{\"MOD_MUTATE_ENABLED\":true,"
                + "\"SPARK_BYTEBIN_IMPORT\":true,\"PLAYER_AVATARS\":true,\"RULEBOOK_UPDATES\":false,"
                + "\"UPDATE_CHECK\":true,\"MODRINTH_LOOKUP\":true}}");
        assertEquals(200, reply.statusCode(), reply.body());
        String text = Files.readString(conf);
        for (String line : List.of("MOD_MUTATE_ENABLED=true", "SPARK_BYTEBIN_IMPORT=true", "PLAYER_AVATARS=true",
                "RULEBOOK_UPDATES=off", "UPDATE_CHECK=true", "MODRINTH_LOOKUP=true", "# kept")) {
            assertTrue(text.contains(line), line + " in:\n" + text);
        }
        List<AuditEvent> rows = settingsRows();
        assertEquals(1, rows.size());
        String detail = String.valueOf(rows.get(0).detail());
        assertTrue(detail.contains("mod_mutate_enabled false -> true"), detail);
        assertTrue(detail.contains("player_avatars false -> true"), detail);
        assertTrue(detail.contains("spark_bytebin_import false -> true"), detail);
        assertTrue(detail.contains("rulebook_updates true -> false"), detail);

        HttpResponse<String> off = post(owner, "{\"internetUse\":{\"PLAYER_AVATARS\":false}}");
        assertEquals(200, off.statusCode(), off.body());
        assertTrue(Files.readString(conf).contains("PLAYER_AVATARS=false"));
        assertEquals(2, settingsRows().size());
    }

    @Test
    void nonOwnerIsRefusedAndNothingChanges() throws Exception {
        Path conf = writeConf("LOOKBACK_HOURS=12\n");
        byte[] before = Files.readAllBytes(conf);
        for (String body : new String[] {
                "{\"internetUse\":{\"PLAYER_AVATARS\":true}}",
                "{\"updateCheck\":true}",
                "{\"modrinthLookup\":true}",
                "{\"rulebookUpdates\":false}"}) {
            HttpResponse<String> reply = post(admin, body);
            assertEquals(403, reply.statusCode(), body + " -> " + reply.body());
            assertEquals("owner_required", GSON.fromJson(reply.body(), JsonObject.class).get("error").getAsString());
            assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)), body);
        }
        assertEquals(List.of(), settingsRows(), "a refused change is not audited as a change");

        HttpResponse<String> other = post(admin, "{\"lookbackHours\":24}");
        assertEquals(200, other.statusCode(), "an admin still saves the settings that are not Internet use");
        assertTrue(Files.readString(conf).contains("LOOKBACK_HOURS=24"));
    }

    @Test
    void unknownKeyOrBadValueIsRefusedWithAPlain400() throws Exception {
        Path conf = writeConf("LOOKBACK_HOURS=12\n");
        byte[] before = Files.readAllBytes(conf);
        for (String body : new String[] {
                "{\"internetUse\":{\"NOT_A_KEY\":true}}",
                "{\"internetUse\":{\"LOOKBACK_HOURS\":true}}",
                "{\"internetUse\":{\"PLAYER_AVATARS\":\"yes\"}}",
                "{\"internetUse\":{\"PLAYER_AVATARS\":null}}",
                "{\"internetUse\":{\"INTEL_PACK_URL\":\"http://packs.example/p.json\"}}",
                "{\"internetUse\":{\"INTEL_PACK_URL\":5}}",
                "{\"internetUse\":[\"PLAYER_AVATARS\"]}"}) {
            HttpResponse<String> reply = post(owner, body);
            assertEquals(400, reply.statusCode(), body + " -> " + reply.body());
            String error = GSON.fromJson(reply.body(), JsonObject.class).get("error").getAsString();
            assertFalse(error.isBlank(), body);
            assertFalse(error.startsWith("text."), "the refusal text resolves: " + error);
            assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)), body);
        }
        assertEquals(List.of(), settingsRows());
    }

    @Test
    void thePackAddressIsSetInTheConfFileOnly() throws Exception {
        Path conf = writeConf("INTEL_PACK_URL=https://packs.example/p.json\n");
        byte[] before = Files.readAllBytes(conf);
        HttpResponse<String> reply = post(owner, "{\"internetUse\":{\"INTEL_PACK_URL\":\"https://other.example/p.json\"}}");
        assertEquals(400, reply.statusCode(), reply.body());
        assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)));
    }

    /** A conf with the three older Internet use keys at known values, and the Desk's whole-form body for it. */
    private static final String DESK_FORM = "{\"lookbackHours\":24,\"updateCheck\":false,\"modrinthLookup\":true,"
            + "\"internetUse\":{\"PLAYER_AVATARS\":false,\"MOD_MUTATE_ENABLED\":false}}";

    @Test
    void adminSavingTheWholeDeskFormWithUnchangedInternetValuesGets200() throws Exception {
        Path conf = writeConf("MODRINTH_LOOKUP=true\nUPDATE_CHECK=false\nRULEBOOK_UPDATES=off\n");
        HttpResponse<String> reply = post(admin, DESK_FORM);
        assertEquals(200, reply.statusCode(), reply.body());
        assertTrue(Files.readString(conf).contains("LOOKBACK_HOURS=24"));
    }

    @Test
    void adminChangingOneInternetValueIsRefused() throws Exception {
        Path conf = writeConf("MODRINTH_LOOKUP=true\nUPDATE_CHECK=false\nRULEBOOK_UPDATES=off\n");
        byte[] before = Files.readAllBytes(conf);
        HttpResponse<String> reply = post(admin, DESK_FORM.replace("\"updateCheck\":false", "\"updateCheck\":true"));
        assertEquals(403, reply.statusCode(), reply.body());
        assertEquals("owner_required", GSON.fromJson(reply.body(), JsonObject.class).get("error").getAsString());
        assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf)));
        HttpResponse<String> nested = post(admin, "{\"internetUse\":{\"PLAYER_AVATARS\":true}}");
        assertEquals(403, nested.statusCode(), nested.body());
    }

    @Test
    void ownerSavingInternetUseMarksTheUpgradeNoticeShown() throws Exception {
        writeConf("MODRINTH_LOOKUP=true\nUPDATE_CHECK=false\n");
        java.nio.file.Path state = WatchtowerPaths.statePath(server);
        dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.onBoot(state,
                dev.mcstatus.watchtower.core.config.WatchtowerConf.empty(), false);
        assertEquals(2, dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.pending(state).size());
        assertEquals(200, post(owner, DESK_FORM).statusCode());
        assertEquals(2, dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.pending(state).size(),
                "a save that changes no Internet value leaves the notice");
        assertEquals(200, post(owner, "{\"internetUse\":{\"UPDATE_CHECK\":true}}").statusCode());
        assertEquals(List.of(), dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.pending(state));
    }

    private List<AuditEvent> deniedRows() {
        return AuditStores.at(WatchtowerFiles.auditLog(server)).recent(500).stream()
                .filter(e -> "write_denied".equals(e.event()))
                .toList();
    }

    @Test
    void refusedChangeIsAuditedAsDeniedAndANoOpSaveIsNot() throws Exception {
        writeConf("MODRINTH_LOOKUP=true\nUPDATE_CHECK=false\n");
        assertEquals(200, post(admin, DESK_FORM).statusCode());
        assertEquals(List.of(), deniedRows(), "a no-op full-form save is not a denial");
        assertEquals(403, post(admin, "{\"internetUse\":{\"PLAYER_AVATARS\":true}}").statusCode());
        List<AuditEvent> rows = deniedRows();
        assertEquals(1, rows.size());
        String text = String.valueOf(rows.get(0).target()) + String.valueOf(rows.get(0).detail());
        assertFalse(text.contains("PLAYER_AVATARS"), "no key or value in the row: " + text);
    }
}
