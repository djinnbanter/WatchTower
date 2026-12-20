package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The auth handlers and the write gate, run on a small local server. The session for the role checks comes from
 * the {@code X-Test-Role} header, as in {@link StorageRoutesKit}; the real login check is covered by
 * {@link DashboardWriteGateSourceTest}.
 */
class AuthRoutesTest {

    private static final Gson GSON = new Gson();

    /** Handlers that skip requireApiAuth on purpose and answer a write; each must refuse a cross-site request. */
    private static final Map<String, String> NAMED_WRITES = new LinkedHashMap<>();

    static {
        NAMED_WRITES.put("/api/auth/login", "POST");
        NAMED_WRITES.put("/api/auth/totp", "POST");
        NAMED_WRITES.put("/api/auth/logout", "POST");
        NAMED_WRITES.put("/api/auth/change-password", "POST");
        NAMED_WRITES.put("/api/auth/change-username", "POST");
        NAMED_WRITES.put("/api/auth/totp/setup", "POST");
        NAMED_WRITES.put("/api/auth/totp/confirm", "POST");
        NAMED_WRITES.put("/api/auth/totp/disable", "POST");
        NAMED_WRITES.put("/api/auth/recovery/regenerate", "POST");
        NAMED_WRITES.put("/api/accounts/me/minecraft", "POST");
        NAMED_WRITES.put("/api/accounts/me/appearance", "PUT");
    }

    @TempDir
    Path server;
    private HttpServer http;
    private final HttpClient client = HttpClient.newHttpClient();
    private AuthRoutesKit kit;

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(server));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ctx("/api/auth/login", DashboardAuthHttp::handleLogin);
        ctx("/api/auth/totp", DashboardAuthHttp::handleTotp);
        ctx("/api/auth/logout", DashboardAuthHttp::handleLogout);
        ctx("/api/auth/change-password", DashboardAuthHttp::handleChangePassword);
        ctx("/api/auth/change-username", DashboardAuthHttp::handleChangeUsername);
        ctx("/api/auth/totp/setup", ex -> DashboardAuthHttp.handleTotpSetup(ex, "Test"));
        ctx("/api/auth/totp/confirm", DashboardAuthHttp::handleTotpConfirm);
        ctx("/api/auth/totp/disable", DashboardAuthHttp::handleTotpDisable);
        ctx("/api/auth/recovery/regenerate", DashboardAuthHttp::handleRecoveryRegenerate);
        ctx("/api/accounts/me/minecraft", DashboardAuthHttp::handleMyMinecraftLink);
        ctx("/api/accounts/me/appearance", DashboardAuthHttp::handleMyAppearance);
        rowCtx("/api/mods/configs");
        ctx("/gate", ex -> {
            if (DashboardAuthHttp.rejectCrossSite(ex)) {
                return;
            }
            DashboardAuthHttp.sendText(ex, 200, "ok");
        });
        ctx("/api/spark/upload", ex -> {
            if (DashboardAuthHttp.rejectCrossSite(ex)) {
                return;
            }
            DashboardAuthHttp.sendText(ex, 200, "ok");
        });
        ctx("/limited", ex -> {
            AccountRole role = AccountRole.fromWire(ex.getRequestHeaders().getFirst("X-Test-Role"));
            SessionManager.SessionState session = new SessionManager.SessionState("s1", "acct", "user", role,
                    0L, Long.MAX_VALUE, false, false, false);
            ex.setAttribute("wt.session", session);
            if (!DashboardAuthHttp.requireAdminOrOwner(ex, session)) {
                return;
            }
            DashboardAuthHttp.sendText(ex, 200, "ok");
        });
        http.start();
        kit = new AuthRoutesKit(server, http.getAddress().getPort());
    }

    /** The live route row for {@code path}, behind the real policy, so the row cap is the one under test. */
    private void rowCtx(String path) {
        dev.mcstatus.watchtower.http.routes.Deps deps = new dev.mcstatus.watchtower.http.routes.Deps(
                java.util.Set.of("127.0.0.1", "localhost", "[::1]"), () -> new ModMutateRunnerTest.FakeServer(server),
                () -> {
                }, DashboardAudit::record, () -> null);
        for (dev.mcstatus.watchtower.http.Route route : DashboardHttpServer.dashboardRoutes(deps)) {
            if (route.path().equals(path)) {
                http.createContext(path, dev.mcstatus.watchtower.http.RequestPolicy.wrap(route, deps));
                return;
            }
        }
        throw new IllegalStateException("no route row " + path);
    }

    private com.sun.net.httpserver.HttpContext ctx(String path, com.sun.net.httpserver.HttpHandler handler) {
        com.sun.net.httpserver.HttpContext context = http.createContext(path, handler);
        context.getFilters().add(new AnswerAlwaysFilter());
        return context;
    }

    @AfterEach
    void stop() {
        kit.close();
        http.stop(0);
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private record Reply(int code, String body) {
        String error() {
            JsonObject json = GSON.fromJson(body, JsonObject.class);
            return json != null && json.has("error") ? json.get("error").getAsString() : null;
        }
    }

    private Reply call(String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + http.getAddress().getPort() + path));
        headers.forEach(request::header);
        request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body());
    }

    @Test
    void crossSiteLoginRefused() throws Exception {
        Reply reply = call("POST", "/api/auth/login", "{\"username\":\"a\",\"password\":\"b\"}",
                Map.of("Content-Type", "application/json", "Sec-Fetch-Site", "cross-site"));
        assertEquals(403, reply.code());
        assertEquals("cross_site", reply.error());
    }

    @Test
    void everyNamedAuthWriteRefusesCrossSite() throws Exception {
        for (Map.Entry<String, String> route : NAMED_WRITES.entrySet()) {
            Reply reply = call(route.getValue(), route.getKey(), "{}",
                    Map.of("Content-Type", "application/json", "Origin", "https://evil.example"));
            assertEquals(403, reply.code(), route.getKey());
            assertEquals("cross_site", reply.error(), route.getKey());
        }
    }

    @Test
    void gateAllowsBodylessPostWithoutContentType() throws Exception {
        assertEquals(200, call("POST", "/gate", null, Map.of("Sec-Fetch-Site", "same-origin")).code());
        assertEquals(200, call("POST", "/gate", null, Map.of()).code());
    }

    @Test
    void gateRequiresJsonWhenThereIsABody() throws Exception {
        assertEquals(200, call("POST", "/gate", "{}", Map.of("Content-Type", "application/json")).code());
        Reply form = call("POST", "/gate", "a=b", Map.of("Content-Type", "application/x-www-form-urlencoded"));
        assertEquals(403, form.code());
        assertEquals("cross_site", form.error());
        assertEquals(403, call("POST", "/gate", "x", Map.of("Content-Type", "text/plain")).code());
    }

    @Test
    void gateRefusesCrossSiteHeaders() throws Exception {
        assertEquals(403, call("POST", "/gate", null, Map.of("Sec-Fetch-Site", "cross-site")).code());
        assertEquals(403, call("POST", "/gate", null, Map.of("Sec-Fetch-Site", "same-site")).code());
        assertEquals(403, call("POST", "/gate", "{}", Map.of("Content-Type", "application/json",
                "Origin", "https://evil.example")).code());
        assertEquals(200, call("POST", "/gate", "{}", Map.of("Content-Type", "application/json",
                "Origin", "http://127.0.0.1:" + http.getAddress().getPort())).code());
    }

    @Test
    void uploadTypeAllowedOnSparkUploadOnly() throws Exception {
        Map<String, String> binary = Map.of("Content-Type", "application/octet-stream", "Sec-Fetch-Site", "same-origin");
        assertEquals(200, call("POST", "/api/spark/upload", "bytes", binary).code());
        assertEquals(403, call("POST", "/gate", "bytes", binary).code());
        assertEquals(403, call("POST", "/api/spark/upload", "bytes",
                Map.of("Content-Type", "application/octet-stream", "Sec-Fetch-Site", "cross-site")).code());
    }

    private static final String VIEWER_PASSWORD = "viewer-pass-12345";

    private String viewerCookie() throws Exception {
        kit.makeOwnerReady();
        var store = kit.store();
        String ownerId = store.findByUsername(AuthRoutesKit.OWNER_NAME).id;
        store.createAccount("vera", AccountRole.VIEWER, ownerId);
        store.setPassword(store.findByUsername("vera").id, VIEWER_PASSWORD.toCharArray());
        return kit.login("vera", VIEWER_PASSWORD).cookie();
    }

    private Reply putAppearance(String body, String cookie) throws Exception {
        return call("PUT", "/api/accounts/me/appearance", body,
                Map.of("Content-Type", "application/json", "Cookie", cookie));
    }

    @Test
    void viewerSavesOwnZoneOnly() throws Exception {
        String cookie = viewerCookie();
        Reply reply = putAppearance("{\"theme\":\"\",\"timezone\":\"Asia/Tokyo\","
                + "\"username\":\"" + AuthRoutesKit.OWNER_NAME + "\"}", cookie);
        assertEquals(200, reply.code(), reply.body());
        assertEquals("Asia/Tokyo", GSON.fromJson(reply.body(), JsonObject.class).get("ui_timezone").getAsString());
        assertEquals("Asia/Tokyo", kit.store().findByUsername("vera").ui_timezone);
        assertEquals(null, kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).ui_timezone);
    }

    @Test
    void nullZoneClearsItAndBlankOrAbsentKeepsIt() throws Exception {
        String cookie = viewerCookie();
        assertEquals(200, putAppearance("{\"timezone\":\"Asia/Tokyo\"}", cookie).code());

        Reply blank = putAppearance("{\"theme\":\"dark\",\"timezone\":\"\"}", cookie);
        assertEquals(200, blank.code(), blank.body());
        assertEquals("Asia/Tokyo", kit.store().findByUsername("vera").ui_timezone);
        Reply absent = putAppearance("{\"theme\":\"light\"}", cookie);
        assertEquals(200, absent.code(), absent.body());
        assertEquals("Asia/Tokyo", kit.store().findByUsername("vera").ui_timezone);

        Reply cleared = putAppearance("{\"timezone\":null}", cookie);
        assertEquals(200, cleared.code(), cleared.body());
        assertTrue(!GSON.fromJson(cleared.body(), JsonObject.class).has("ui_timezone"), cleared.body());
        assertEquals(null, kit.store().findByUsername("vera").ui_timezone);
        assertEquals("light", kit.store().findByUsername("vera").ui_theme);

        // Clearing an already unset zone is fine, and {} still has nothing to save.
        assertEquals(200, putAppearance("{\"timezone\":null}", cookie).code());
        assertEquals(400, putAppearance("{}", cookie).code());
    }

    @Test
    void badZoneRefused() throws Exception {
        String cookie = viewerCookie();
        Reply reply = putAppearance("{\"timezone\":\"Mars/Base\"}", cookie);
        assertEquals(400, reply.code());
        assertEquals("invalid_appearance", reply.error());
        String message = GSON.fromJson(reply.body(), JsonObject.class).get("message").getAsString();
        assertTrue(message.contains("time zone") && message.contains("Mars/Base"), message);
        assertEquals(null, kit.store().findByUsername("vera").ui_timezone);
        assertEquals(400, putAppearance("{}", cookie).code());
    }

    @Test
    void appearanceValueThatIsNotTextIsA400NotA500() throws Exception {
        String cookie = viewerCookie();
        for (String body : new String[] {"{\"timezone\":{\"a\":1}}", "{\"timezone\":[\"UTC\"]}", "{\"theme\":{}}", "{\"accent\":[1]}"}) {
            Reply reply = putAppearance(body, cookie);
            assertEquals(400, reply.code(), body);
            assertEquals("invalid_appearance", reply.error(), body);
            String message = GSON.fromJson(reply.body(), JsonObject.class).get("message").getAsString();
            assertEquals(dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.common.appearance_bad_value", java.util.Map.of()), message);
            assertTrue(!"text.common.appearance_bad_value".equals(message), "message is the bare key id: the rulebook key is missing");
        }
    }

    @Test
    void badThemeAndAccentSpeakPlainly() throws Exception {
        String cookie = viewerCookie();
        Reply theme = putAppearance("{\"theme\":\"neon\"}", cookie);
        assertEquals(400, theme.code());
        String t = GSON.fromJson(theme.body(), JsonObject.class).get("message").getAsString();
        assertTrue(t.contains("\"neon\"") && t.contains("Pick light, dark, black or system"), t);
        Reply accent = putAppearance("{\"accent\":\"plaid\"}", cookie);
        assertEquals(400, accent.code());
        String a = GSON.fromJson(accent.body(), JsonObject.class).get("message").getAsString();
        assertTrue(a.contains("\"plaid\"") && a.contains("Pick signal, amber"), a);
    }

    @Test
    void bodyCapped() throws Exception {
        String cookie = viewerCookie();
        Reply reply = putAppearance("{\"timezone\":\"" + "a".repeat(70_000) + "\"}", cookie);
        assertEquals(413, reply.code());
        assertEquals(null, kit.store().findByUsername("vera").ui_timezone);
    }

    @Test
    void sessionCarriesZoneOnlyWhenSet() throws Exception {
        kit.makeOwnerReady();
        var owner = kit.store().findByUsername(AuthRoutesKit.OWNER_NAME);
        SessionManager.SessionState state = new SessionManager.SessionState("s1", owner.id, owner.username,
                AccountRole.OWNER, 0L, Long.MAX_VALUE, false, false, false);
        assertFalse(DashboardAuthHttp.buildSessionJson(state, null).has("ui_timezone"));
        kit.store().updateAppearance(owner.id, null, null, "Europe/Paris");
        assertEquals("Europe/Paris",
                DashboardAuthHttp.buildSessionJson(state, null).get("ui_timezone").getAsString());
    }

    @Test
    void displayPrefsSaveOverHttpAndComeBackOnTheSession() throws Exception {
        String cookie = viewerCookie();
        Reply saved = putAppearance("{\"density\":\"roomy\",\"scanlines\":true,\"clock\":\"12h\"}", cookie);
        assertEquals(200, saved.code(), saved.body());
        JsonObject out = GSON.fromJson(saved.body(), JsonObject.class);
        assertEquals("roomy", out.get("ui_density").getAsString());
        assertTrue(out.get("ui_scanlines").getAsBoolean());
        assertEquals("12h", out.get("ui_clock").getAsString());
        var vera = kit.store().findByUsername("vera");
        assertEquals("roomy", vera.ui_density);
        assertTrue(vera.scanlinesOn());
        assertEquals("12h", vera.ui_clock);

        SessionManager.SessionState state = new SessionManager.SessionState("s2", vera.id, vera.username,
                AccountRole.VIEWER, 0L, Long.MAX_VALUE, false, false, false);
        JsonObject session = DashboardAuthHttp.buildSessionJson(state, null);
        assertEquals("roomy", session.get("ui_density").getAsString());
        assertTrue(session.get("ui_scanlines").getAsBoolean());
        assertEquals("12h", session.get("ui_clock").getAsString());
    }

    @Test
    void sessionLeavesOutDisplayPrefsUntilTheAccountSavesThem() throws Exception {
        kit.makeOwnerReady();
        var owner = kit.store().findByUsername(AuthRoutesKit.OWNER_NAME);
        SessionManager.SessionState state = new SessionManager.SessionState("s3", owner.id, owner.username,
                AccountRole.OWNER, 0L, Long.MAX_VALUE, false, false, false);
        JsonObject session = DashboardAuthHttp.buildSessionJson(state, null);
        assertFalse(session.has("ui_density"));
        assertFalse(session.has("ui_scanlines"));
        assertFalse(session.has("ui_clock"));
        kit.store().updateAppearance(owner.id, null, null, null, false, null, Boolean.FALSE, null);
        session = DashboardAuthHttp.buildSessionJson(state, null);
        assertFalse(session.get("ui_scanlines").getAsBoolean());
        assertFalse(session.has("ui_density"));
    }

    @Test
    void badDisplayPrefsAreA400AndChangeNothing() throws Exception {
        String cookie = viewerCookie();
        assertEquals(200, putAppearance("{\"density\":\"compact\"}", cookie).code());
        Reply density = putAppearance("{\"density\":\"tiny\"}", cookie);
        assertEquals(400, density.code());
        assertEquals("invalid_appearance", density.error());
        String d = GSON.fromJson(density.body(), JsonObject.class).get("message").getAsString();
        assertTrue(d.contains("\"tiny\"") && d.contains("Pick compact, comfortable or roomy"), d);
        Reply clock = putAppearance("{\"clock\":\"25h\"}", cookie);
        assertEquals(400, clock.code());
        String c = GSON.fromJson(clock.body(), JsonObject.class).get("message").getAsString();
        assertTrue(c.contains("\"25h\"") && c.contains("Pick 24h, 12h or off"), c);
        for (String body : new String[] {"{\"scanlines\":\"yes\"}", "{\"scanlines\":1}", "{\"scanlines\":{}}",
                "{\"density\":{}}", "{\"clock\":[1]}"}) {
            Reply reply = putAppearance(body, cookie);
            assertEquals(400, reply.code(), body);
            assertEquals("invalid_appearance", reply.error(), body);
        }
        assertEquals("compact", kit.store().findByUsername("vera").densityOrDefault());
        assertFalse(kit.store().findByUsername("vera").scanlinesOn());
    }

    /** P6: the font choice is saved per account, comes back in the reply and on the session, and only when set. */
    @Test
    void fontSavesOverHttpAndComesBackOnTheSession() throws Exception {
        String cookie = viewerCookie();
        var before = kit.store().findByUsername("vera");
        SessionManager.SessionState state = new SessionManager.SessionState("s4", before.id, before.username,
                AccountRole.VIEWER, 0L, Long.MAX_VALUE, false, false, false);
        assertFalse(DashboardAuthHttp.buildSessionJson(state, null).has("ui_font"));

        Reply saved = putAppearance("{\"font\":\"Atkinson\"}", cookie);
        assertEquals(200, saved.code(), saved.body());
        assertEquals("atkinson", GSON.fromJson(saved.body(), JsonObject.class).get("ui_font").getAsString());
        assertEquals("atkinson", kit.store().findByUsername("vera").ui_font);
        assertEquals("atkinson",
                DashboardAuthHttp.buildSessionJson(state, null).get("ui_font").getAsString());

        // another field alone leaves the font as it is
        assertEquals(200, putAppearance("{\"theme\":\"black\"}", cookie).code());
        assertEquals("atkinson", kit.store().findByUsername("vera").ui_font);
        assertEquals(200, putAppearance("{\"font\":\"opendyslexic\"}", cookie).code());
        assertEquals("opendyslexic", kit.store().findByUsername("vera").ui_font);
    }

    /** Beta.4 task 7.1: spacing and motion are saved per account and come back on the reply and the session. */
    @Test
    void spacingAndMotionSaveOverHttpAndComeBackOnTheSession() throws Exception {
        String cookie = viewerCookie();
        var before = kit.store().findByUsername("vera");
        SessionManager.SessionState state = new SessionManager.SessionState("s6", before.id, before.username,
                AccountRole.VIEWER, 0L, Long.MAX_VALUE, false, false, false);
        JsonObject none = DashboardAuthHttp.buildSessionJson(state, null);
        assertFalse(none.has("ui_spacing"));
        assertFalse(none.has("ui_motion"));

        Reply saved = putAppearance("{\"spacing\":\"roomy\",\"motion\":\"reduce\",\"density\":\"compact\"}", cookie);
        assertEquals(200, saved.code(), saved.body());
        JsonObject reply = GSON.fromJson(saved.body(), JsonObject.class);
        assertEquals("roomy", reply.get("ui_spacing").getAsString());
        assertEquals("reduce", reply.get("ui_motion").getAsString());
        assertEquals("compact", reply.get("ui_density").getAsString());
        JsonObject session = DashboardAuthHttp.buildSessionJson(state, null);
        assertEquals("roomy", session.get("ui_spacing").getAsString());
        assertEquals("reduce", session.get("ui_motion").getAsString());

        // an unknown value falls back to the default instead of failing
        Reply odd = putAppearance("{\"spacing\":\"huge\",\"motion\":\"wobbly\"}", cookie);
        assertEquals(200, odd.code(), odd.body());
        assertEquals("normal", kit.store().findByUsername("vera").ui_spacing);
        assertEquals("system", kit.store().findByUsername("vera").ui_motion);
    }

    /** Gate-fix (review M7): a hand-edited value that is not a font never reaches the page. */
    @Test
    void anUnknownStoredFontIsNotSentOnTheSession() throws Exception {
        viewerCookie();
        var account = kit.store().findByUsername("vera");
        SessionManager.SessionState state = new SessionManager.SessionState("s5", account.id, account.username,
                AccountRole.VIEWER, 0L, Long.MAX_VALUE, false, false, false);
        account.ui_font = "comic";
        assertEquals("comic", kit.store().findByUsername("vera").ui_font, "the test edits the stored record");
        assertFalse(DashboardAuthHttp.buildSessionJson(state, null).has("ui_font"));
        account.ui_font = "Atkinson";
        assertEquals("atkinson", DashboardAuthHttp.buildSessionJson(state, null).get("ui_font").getAsString());
    }

    @Test
    void unknownFontIsA400AndChangesNothing() throws Exception {
        String cookie = viewerCookie();
        assertEquals(200, putAppearance("{\"font\":\"system\"}", cookie).code());
        Reply bad = putAppearance("{\"font\":\"comic-sans\"}", cookie);
        assertEquals(400, bad.code());
        assertEquals("invalid_appearance", bad.error());
        String message = GSON.fromJson(bad.body(), JsonObject.class).get("message").getAsString();
        assertTrue(message.contains("\"comic-sans\"")
                && message.contains("Pick watchtower, system, atkinson or opendyslexic"), message);
        assertEquals(400, putAppearance("{\"font\":{}}", cookie).code());
        assertEquals("system", kit.store().findByUsername("vera").ui_font);
    }

    private static com.sun.net.httpserver.Headers headers(String... pairs) {
        com.sun.net.httpserver.Headers h = new com.sun.net.httpserver.Headers();
        for (int i = 0; i < pairs.length; i += 2) {
            h.add(pairs[i], pairs[i + 1]);
        }
        return h;
    }

    @Test
    void anythingButAZeroLengthCountsAsABody() {
        assertFalse(DashboardAuthHttp.hasBody(headers()));
        assertFalse(DashboardAuthHttp.hasBody(headers("Content-Length", "0")));
        assertFalse(DashboardAuthHttp.hasBody(headers("Content-Length", " 0 ")));
        assertTrue(DashboardAuthHttp.hasBody(headers("Content-Length", "12")));
        assertTrue(DashboardAuthHttp.hasBody(headers("Content-Length", "-5")));
        assertTrue(DashboardAuthHttp.hasBody(headers("Content-Length", "abc")));
        assertTrue(DashboardAuthHttp.hasBody(headers("Transfer-Encoding", "chunked")));
        assertTrue(DashboardAuthHttp.hasBody(headers("Transfer-Encoding", "chunked", "Content-Length", "0")));
    }

    /** The two GET handlers (support bundle, raw log content) both call this helper; the source test pins that. */
    @Test
    void viewerGetsForbiddenOnBundleAndLogsContent() throws Exception {
        Reply reply = call("GET", "/limited", null, Map.of("X-Test-Role", "viewer"));
        assertEquals(403, reply.code());
        assertEquals("forbidden", reply.error());
    }

    @Test
    void adminAndOwnerKeepAccess() throws Exception {
        assertEquals(200, call("GET", "/limited", null, Map.of("X-Test-Role", "admin")).code());
        assertEquals(200, call("GET", "/limited", null, Map.of("X-Test-Role", "owner")).code());
    }

    // --- R37 task 4: 2FA replay and guess limit, through the real sign-in path ---

    private AuthRoutesKit.Reply signInToCodePrompt() throws Exception {
        AuthRoutesKit.Reply session = kit.ownerSession();
        assertEquals(200, session.code());
        assertTrue(session.body().get("totp_required").getAsBoolean());
        return session;
    }

    @Test
    void replayedCodeRefusedAtSignIn() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String code = kit.code(secret);
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", code), signInToCodePrompt().cookie()).code());
        AuthRoutesKit.Reply replay = kit.post("/api/auth/totp", AuthRoutesKit.json("code", code), signInToCodePrompt().cookie());
        assertEquals(401, replay.code());
        assertEquals("invalid_code", replay.error());
    }

    @Test
    void fifthWrongCodeRevokesTheSession() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String cookie = signInToCodePrompt().cookie();
        for (int i = 0; i < 4; i++) {
            assertEquals(401, kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie).code());
        }
        AuthRoutesKit.Reply fifth = kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie);
        assertEquals(401, fifth.code());
        assertEquals("session_expired", fifth.error());
        // the revoked session cannot try a good code either
        AuthRoutesKit.Reply after = kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), cookie);
        assertEquals(401, after.code());
        assertEquals("unauthorized", after.error());
    }

    @Test
    void tenWrongCodesLockTheAccountWith429() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        for (int session = 0; session < 2; session++) {
            String cookie = signInToCodePrompt().cookie();
            for (int i = 0; i < 5; i++) {
                kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie);
            }
        }
        AuthRoutesKit.Reply locked = kit.post("/api/auth/totp",
                AuthRoutesKit.json("code", kit.code(secret)), signInToCodePrompt().cookie());
        assertEquals(429, locked.code());
        assertEquals("Too many codes tried. Wait 15 minutes, then sign in again.", locked.message());
        kit.advance(15 * 60 + 1);
        assertEquals(200, kit.post("/api/auth/totp",
                AuthRoutesKit.json("code", kit.code(secret)), signInToCodePrompt().cookie()).code());
    }

    @Test
    void wrongRecoveryCodesCountTowardTheSameLimit() throws Exception {
        kit.makeOwnerReady();
        kit.enableTotp();
        String cookie = signInToCodePrompt().cookie();
        for (int i = 0; i < 4; i++) {
            assertEquals(401, kit.post("/api/auth/totp",
                    "{\"code\":\"WRONG-CODE\",\"recovery\":true}", cookie).code());
        }
        AuthRoutesKit.Reply fifth = kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie);
        assertEquals("session_expired", fifth.error());
    }

    // --- R37 task 5: half-signed sessions and setting 2FA up again ---

    @Test
    void totpPendingCannotChangePassword() throws Exception {
        kit.makeOwnerReady();
        kit.enableTotp();
        AuthRoutesKit.Reply pending = signInToCodePrompt();
        AuthRoutesKit.Reply change = kit.post("/api/auth/change-password",
                AuthRoutesKit.json("current_password", AuthRoutesKit.OWNER_PASSWORD,
                        "new_password", "another-long-pass-2"), pending.cookie());
        assertEquals(403, change.code());
        assertEquals("totp_required", change.error());
        assertTrue(kit.store().verifyPassword(kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id,
                AuthRoutesKit.OWNER_PASSWORD.toCharArray()));
    }

    /** R42 review I3: the first-run password change makes the session fully signed in, so the poll must start. */
    @Test
    void passwordChangeStartsTheOpsPoll() throws Exception {
        ModMutateRunnerTest.FakeServer pollServer = new ModMutateRunnerTest.FakeServer(server);
        OpsPollScheduler.get().bind(pollServer);
        try {
            assertFalse(OpsPollScheduler.get().isPollActive(), "bind alone does not start the poll");
            AuthRoutesKit.Reply first = kit.login("watchtower", kit.firstPassword());
            assertFalse(OpsPollScheduler.get().isPollActive(), "a must-change session does not start the poll");
            kit.post("/api/auth/change-password", AuthRoutesKit.json("current_password", kit.firstPassword(),
                    "new_password", AuthRoutesKit.OWNER_PASSWORD, "username", AuthRoutesKit.OWNER_NAME),
                    first.cookie());
            assertTrue(OpsPollScheduler.get().isPollActive(), "the password change starts the poll");
        } finally {
            OpsPollScheduler.get().unbind();
        }
    }

    /** Pin test: this check already existed before R37; it must keep holding. */
    @Test
    void mustChangeNeedsCurrentPassword() throws Exception {
        AuthRoutesKit.Reply first = kit.login("watchtower", kit.firstPassword());
        assertTrue(first.body().get("must_change_password").getAsBoolean());
        AuthRoutesKit.Reply wrong = kit.post("/api/auth/change-password",
                AuthRoutesKit.json("current_password", "not-the-password", "new_password", "a-fresh-long-pass",
                        "username", "boss"), first.cookie());
        assertEquals(401, wrong.code());
        assertEquals("invalid_password", wrong.error());
    }

    @Test
    void setupAgainNeedsPasswordAndCode() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String cookie = kit.ownerSession().cookie();
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), cookie).code());
        kit.advance(30);

        assertEquals(403, kit.post("/api/auth/totp/setup", "{}", cookie).code());
        assertEquals(403, kit.post("/api/auth/totp/setup",
                AuthRoutesKit.json("code", kit.code(secret)), cookie).code());
        assertEquals(403, kit.post("/api/auth/totp/setup",
                AuthRoutesKit.json("current_password", AuthRoutesKit.OWNER_PASSWORD), cookie).code());
        assertEquals(403, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", "wrong-password-x", "code", kit.code(secret)), cookie).code());
        assertEquals(403, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", AuthRoutesKit.OWNER_PASSWORD, "code", "000000"), cookie).code());
        assertEquals(200, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", AuthRoutesKit.OWNER_PASSWORD, "code", kit.code(secret)), cookie).code());
    }

    @Test
    void firstSetupNeedsThePasswordButNoCode() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        assertEquals(403, kit.post("/api/auth/totp/setup", "{}", cookie).code());
        assertEquals(200, kit.post("/api/auth/totp/setup",
                AuthRoutesKit.json("current_password", AuthRoutesKit.OWNER_PASSWORD), cookie).code());
    }

    @Test
    void setupAgainKeepsTotpOn() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String cookie = kit.ownerSession().cookie();
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), cookie).code());
        kit.advance(30);
        assertEquals(200, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", AuthRoutesKit.OWNER_PASSWORD, "code", kit.code(secret)), cookie).code());

        String ownerId = kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id;
        assertTrue(kit.store().totpEnabled(ownerId));
        kit.advance(30);
        assertEquals(200, kit.post("/api/auth/totp",
                AuthRoutesKit.json("code", kit.code(secret)), signInToCodePrompt().cookie()).code());
    }

    @Test
    void pendingSetupExpires() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.ownerSession().cookie();
        AuthRoutesKit.Reply begun = kit.post("/api/auth/totp/setup",
                AuthRoutesKit.json("current_password", AuthRoutesKit.OWNER_PASSWORD), cookie);
        String secret = begun.body().get("secret").getAsString();
        kit.advance(11 * 60);
        AuthRoutesKit.Reply late = kit.post("/api/auth/totp/confirm", AuthRoutesKit.json("code", kit.code(secret)), cookie);
        assertEquals(400, late.code());
        assertFalse(kit.store().totpEnabled(kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id));
    }

    // --- R37 fix round 1 ---

    private static final String OWNER_PW = AuthRoutesKit.OWNER_PASSWORD;

    private java.util.List<dev.mcstatus.watchtower.core.audit.AuditEvent> auditRows() throws Exception {
        var store = dev.mcstatus.watchtower.core.audit.AuditStores.at(DashboardAuthServices.auditPath());
        store.flush();
        return store.recent(200);
    }

    @Test
    void mustChangeWithTwoFaSignsInGivesCodeThenChangesPassword() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String ownerId = kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id;
        var creds = kit.store().resetAccountPassword(ownerId, false);
        kit.advance(60);
        AuthRoutesKit.Reply in = kit.login(creds.username(), creds.password());
        assertEquals(200, in.code());
        assertTrue(in.body().get("must_change_password").getAsBoolean());
        assertTrue(in.body().get("totp_required").getAsBoolean(), "code comes before the password change");
        // not yet allowed to change the password
        AuthRoutesKit.Reply early = kit.post("/api/auth/change-password", AuthRoutesKit.json(
                "current_password", creds.password(), "new_password", "a-brand-new-long-pass-3"), in.cookie());
        assertEquals(403, early.code());
        assertEquals("totp_required", early.error());
        AuthRoutesKit.Reply coded = kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), in.cookie());
        assertEquals(200, coded.code());
        assertTrue(coded.body().get("must_change_password").getAsBoolean());
        AuthRoutesKit.Reply changed = kit.post("/api/auth/change-password", AuthRoutesKit.json(
                "current_password", creds.password(), "new_password", "a-brand-new-long-pass-3",
                "username", AuthRoutesKit.OWNER_NAME), in.cookie());
        assertEquals(200, changed.code(), changed.error());
    }

    @Test
    void everyCodeRouteCountsOnTheSessionAndAccountLimit() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String cookie = kit.ownerSession().cookie();
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), cookie).code());
        kit.advance(30);
        // 1 setup, wrong password
        assertEquals(403, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", "wrong-password-x", "code", kit.code(secret)), cookie).code());
        // 2 setup, wrong code
        assertEquals(403, kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", OWNER_PW, "code", "000000"), cookie).code());
        // 3 disable, wrong password
        assertEquals(400, kit.post("/api/auth/totp/disable", AuthRoutesKit.json(
                "password", "wrong-password-x", "code", kit.code(secret)), cookie).code());
        // 4 regenerate, wrong code
        assertEquals(400, kit.post("/api/auth/recovery/regenerate", AuthRoutesKit.json(
                "password", OWNER_PW, "code", "000000"), cookie).code());
        // 5 anything wrong ends the session
        AuthRoutesKit.Reply fifth = kit.post("/api/auth/totp/disable", AuthRoutesKit.json(
                "password", OWNER_PW, "code", "000000"), cookie);
        assertEquals(401, fifth.code());
        assertEquals("session_expired", fifth.error());
        assertTrue(kit.store().totpEnabled(kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id));
    }

    @Test
    void lockFromSignInGuessesAlsoBlocksSetupDisableAndRegenerate() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String full = kit.ownerSession().cookie();
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), full).code());
        kit.advance(30);
        for (int session = 0; session < 2; session++) {
            String cookie = signInToCodePrompt().cookie();
            for (int i = 0; i < 5; i++) {
                kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie);
            }
        }
        String good = kit.code(secret);
        AuthRoutesKit.Reply setup = kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", OWNER_PW, "code", good), full);
        assertEquals(429, setup.code());
        assertEquals("too_many_codes", setup.error());
        assertEquals(429, kit.post("/api/auth/totp/disable", AuthRoutesKit.json(
                "password", OWNER_PW, "code", good), full).code());
        assertEquals(429, kit.post("/api/auth/recovery/regenerate", AuthRoutesKit.json(
                "password", OWNER_PW, "code", good), full).code());
        assertTrue(kit.store().totpEnabled(kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id));
    }

    @Test
    void reusedCodeOnSetupSaysSo() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        String cookie = kit.ownerSession().cookie();
        String c = kit.code(secret);
        assertEquals(200, kit.post("/api/auth/totp", AuthRoutesKit.json("code", c), cookie).code());
        AuthRoutesKit.Reply again = kit.post("/api/auth/totp/setup", AuthRoutesKit.json(
                "current_password", OWNER_PW, "code", c), cookie);
        assertEquals(403, again.code());
        assertEquals("code_reused", again.error());
        assertEquals("That code was just used. Wait for the next one, then try again.", again.message());
    }

    @Test
    void codeFailuresAndLocksAreAuditedAsLoginFailed() throws Exception {
        kit.makeOwnerReady();
        String secret = kit.enableTotp();
        for (int session = 0; session < 2; session++) {
            String cookie = signInToCodePrompt().cookie();
            for (int i = 0; i < 5; i++) {
                kit.post("/api/auth/totp", AuthRoutesKit.json("code", "000000"), cookie);
            }
        }
        kit.post("/api/auth/totp", AuthRoutesKit.json("code", kit.code(secret)), signInToCodePrompt().cookie());
        var rows = auditRows().stream().filter(r -> "login_failed".equals(r.event())).toList();
        assertEquals(9, rows.stream().filter(r -> "2fa_code".equals(r.detail())).count());
        assertEquals(2, rows.stream().filter(r -> "2fa_locked".equals(r.detail())).count());
        assertTrue(rows.stream().allMatch(r -> "failed".equals(r.result())));
        assertEquals(AuthRoutesKit.OWNER_NAME, rows.get(0).actor());
    }

    // --- R37 task 6: lockout per account, equal time, audit ---

    private java.util.List<dev.mcstatus.watchtower.core.audit.AuditEvent> failedLoginRows() throws Exception {
        DashboardAuthServices.failedLoginAudit().flushAll();
        return auditRows().stream()
                .filter(r -> "login_failed".equals(r.event()) && "password".equals(r.detail() == null ? null
                        : r.detail().split(",")[0]))
                .toList();
    }

    @Test
    void failedLoginAuditTrimmed() throws Exception {
        String longName = "n".repeat(3500);
        assertEquals(401, kit.login(longName, "nope").code());
        var rows = failedLoginRows();
        assertEquals(1, rows.size());
        assertEquals(64, rows.get(0).actor().length());
    }

    @Test
    void failedLoginAuditRateLimited() throws Exception {
        for (int i = 0; i < 50; i++) {
            int code = kit.login("guesser", "nope" + i).code();
            assertTrue(code == 401 || code == 429, "attempt " + i + " got " + code);
        }
        var rows = failedLoginRows();
        assertEquals(1, rows.size());
        assertEquals("password, count=50", rows.get(0).detail());
        assertEquals("guesser", rows.get(0).actor());
    }

    @Test
    void consoleResetClearsTheOwnersAccountLockout() throws Exception {
        kit.makeOwnerReady();
        for (int i = 0; i < 5; i++) {
            assertEquals(401, kit.login(AuthRoutesKit.OWNER_NAME, "wrong" + i).code());
        }
        assertTrue(DashboardAuthServices.rateLimiter().isBlocked("203.0.113.9", AuthRoutesKit.OWNER_NAME),
                "the account is locked from any address");
        DashboardAuthServices.resetOwnerPassword(false);
        assertFalse(DashboardAuthServices.rateLimiter().isBlocked("203.0.113.9", AuthRoutesKit.OWNER_NAME),
                "the console reset lifts the account lock");
    }

    @Test
    void changePasswordGuessesAreCappedAndTheLockHoldsTheRightPassword() throws Exception {
        kit.makeOwnerReady();
        String cookie = kit.login(AuthRoutesKit.OWNER_NAME, AuthRoutesKit.OWNER_PASSWORD).cookie();
        for (int i = 0; i < 5; i++) {
            AuthRoutesKit.Reply wrong = kit.post("/api/auth/change-password",
                    AuthRoutesKit.json("current_password", "guess" + i, "new_password", "a-fresh-long-pass"), cookie);
            assertEquals(401, wrong.code());
            assertEquals("invalid_password", wrong.error());
        }
        AuthRoutesKit.Reply blocked = kit.post("/api/auth/change-password",
                AuthRoutesKit.json("current_password", "guess-six", "new_password", "a-fresh-long-pass"), cookie);
        assertEquals(429, blocked.code());
        assertEquals("too_many_attempts", blocked.error());
        // The right password is refused too while the lock lasts, and the password stays as it was.
        AuthRoutesKit.Reply right = kit.post("/api/auth/change-password",
                AuthRoutesKit.json("current_password", AuthRoutesKit.OWNER_PASSWORD,
                        "new_password", "a-fresh-long-pass"), cookie);
        assertEquals(429, right.code());
        assertTrue(kit.store().verifyPassword(kit.store().findByUsername(AuthRoutesKit.OWNER_NAME).id,
                AuthRoutesKit.OWNER_PASSWORD.toCharArray()));
        var rows = failedLoginRows();
        assertTrue(rows.stream().anyMatch(r -> AuthRoutesKit.OWNER_NAME.equals(r.actor())));
    }

    @Test
    void accountLockoutBlocksTheRightPasswordToo() throws Exception {
        kit.makeOwnerReady();
        for (int i = 0; i < 5; i++) {
            assertEquals(401, kit.login(AuthRoutesKit.OWNER_NAME, "wrong" + i).code());
        }
        AuthRoutesKit.Reply held = kit.login(AuthRoutesKit.OWNER_NAME, AuthRoutesKit.OWNER_PASSWORD);
        assertEquals(429, held.code());
        assertEquals("too_many_attempts", held.error());
    }

    @Test
    void unknownNameCostsOneHashAndKnownNameCostsNone() throws Exception {
        kit.makeOwnerReady();
        long before = DashboardAuthHttp.dummyHashRunsForTest();
        assertEquals(401, kit.login("nobody-here", "x").code());
        assertEquals(before + 1, DashboardAuthHttp.dummyHashRunsForTest());
        assertEquals(401, kit.login(AuthRoutesKit.OWNER_NAME, "wrong").code());
        assertEquals(before + 1, DashboardAuthHttp.dummyHashRunsForTest());
    }

    @Test
    void sweeperStartsWithAuthServicesAndStopsWithThem() {
        assertTrue(DashboardAuthServices.sweeperRunningForTest());
        kit.close();
        assertFalse(DashboardAuthServices.sweeperRunningForTest());
    }

    private Map<String, String> writeHeaders() throws Exception {
        return Map.of("Content-Type", "application/json", "Sec-Fetch-Site", "same-origin",
                "Cookie", kit.ownerSession().cookie());
    }

    private static String saveBody(String content) {
        JsonObject body = new JsonObject();
        body.addProperty("path", "config/none.toml");
        body.addProperty("expected_mtime", 1L);
        body.addProperty("content", content);
        return GSON.toJson(body);
    }

    @Test
    void tooLargeModConfigSaveAnswers413NotA500() throws Exception {
        kit.makeOwnerReady();
        Reply reply = call("PUT", "/api/mods/configs", saveBody("x".repeat(RequestBodies.CONFIG_SAVE + 10)),
                writeHeaders());
        assertEquals(413, reply.code());
        assertEquals("too_large", reply.error());
    }

    @Test
    void modConfigSaveCapFitsTheLargestFileTheFormCanOpen() throws Exception {
        assertTrue(RequestBodies.CONFIG_SAVE >= 2 * dev.mcstatus.watchtower.core.config.ModConfigService
                .MAX_CONTENT_BYTES + 64 * 1024);
        kit.makeOwnerReady();
        // Quotes double under JSON escaping: the body is over 1 MiB but the file is exactly the form's limit.
        String quotes = "\"".repeat(dev.mcstatus.watchtower.core.config.ModConfigService.MAX_CONTENT_BYTES);
        String body = saveBody(quotes);
        assertTrue(body.length() > RequestBodies.CONFIG, "the escaped body is over the old 1 MiB cap");
        Reply reply = call("PUT", "/api/mods/configs", body, writeHeaders());
        assertTrue(reply.code() != 413 && reply.code() != 500,
                "the body is read; the missing file is the answer, got " + reply.code() + " " + reply.body());
    }

    @Test
    void loginBodyOverCapIs413() throws Exception {
        String huge = "{\"username\":\"a\",\"password\":\"" + "p".repeat(RequestBodies.AUTH + 10) + "\"}";
        Reply reply = call("POST", "/api/auth/login", huge, Map.of("Content-Type", "application/json"));
        assertEquals(413, reply.code());
        assertEquals("Request too large.", reply.body());
        // a body inside the cap still signs in (wrong password here, so 401, not 413)
        assertEquals(401, kit.login("a", "b").code());
    }
}
