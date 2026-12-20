package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.http.RouteTable;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.OutboundRoutesTestAccess;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R52 T2c: the Internet use list and the player head proxy. */
class OutboundRoutesTest {

    private static final String SEEN = "069a79f444e94726a5befca90e38aaf5";
    private static final String SEEN_DASHED = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
    private static final String STRANGER = "11111111111111111111111111111111";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3, 4};

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicReference<WatchtowerConf> conf = new AtomicReference<>(WatchtowerConf.empty());
    private final AtomicInteger fetches = new AtomicInteger();
    private final AtomicReference<byte[]> upstream = new AtomicReference<>(PNG);
    private final AtomicReference<IOException> upstreamFails = new AtomicReference<>();
    private Path dir;
    private ServerContext context;
    private String owner;
    private String viewer;
    private HttpServer http;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("wt-outbound");
        context = new FakeServerContext(dir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        Internet.useConf(conf::get);
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        owner = cookie(o, AccountRole.OWNER);
        DashboardAuthServices.store().createAccount("viewer", AccountRole.VIEWER, o.id);
        viewer = cookie(DashboardAuthServices.store().findByUsername("viewer"), AccountRole.VIEWER);
    }

    @AfterEach
    void tearDown() {
        if (http != null) {
            http.stop(0);
        }
        Internet.reset();
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private static String cookie(DashboardAuthRecord who, AccountRole role) {
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                who.id, who.username, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);
    }

    private int listen() throws IOException {
        Deps deps = new Deps(Set.of("localhost", "127.0.0.1", "[::1]"), () -> context, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        new RouteTable(OutboundRoutesTestAccess.routes(uuid -> {
            fetches.incrementAndGet();
            if (upstreamFails.get() != null) {
                throw upstreamFails.get();
            }
            return upstream.get();
        }, server -> Set.of(SEEN))).bind(http, deps);
        http.start();
        return http.getAddress().getPort();
    }

    private HttpResponse<byte[]> get(int port, String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static JsonObject json(HttpResponse<byte[]> r) {
        return JsonParser.parseString(new String(r.body(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private void avatarsOn() {
        conf.set(WatchtowerConf.parse("PLAYER_AVATARS=true"));
    }

    @Test
    void ownerSeesList() throws Exception {
        conf.set(WatchtowerConf.parse("INTEL_PACK_URL=https://u:tok@example.org/p?token=abc"));
        int port = listen();
        HttpResponse<byte[]> r = get(port, "/api/outbound", owner);
        assertEquals(200, r.statusCode());
        String text = new String(r.body(), StandardCharsets.UTF_8);
        assertFalse(text.contains("tok"), "user-info and query never reach the list");
        assertFalse(text.contains("token"));
        boolean sawRulebook = false;
        for (var el : json(r).getAsJsonArray("calls")) {
            JsonObject row = el.getAsJsonObject();
            if (row.get("name").getAsString().equals("rulebook")) {
                java.util.Set<String> seen = new java.util.HashSet<>();
                row.getAsJsonArray("hosts").forEach(h -> seen.add(h.getAsString()));
                assertEquals(java.util.Set.of("djinnbanter.github.io", "example.org"), seen);
                sawRulebook = true;
            }
        }
        assertTrue(sawRulebook, "the rulebook row lists the fallback address host");
        JsonArray calls = json(r).getAsJsonArray("calls");
        assertEquals(OutboundCalls.ALL.size(), calls.size());
        JsonObject avatars = null;
        for (var el : calls) {
            if (el.getAsJsonObject().get("name").getAsString().equals("player-avatars")) {
                avatars = el.getAsJsonObject();
            }
        }
        assertEquals("PLAYER_AVATARS", avatars.get("conf_key").getAsString());
        assertEquals("crafthead.net", avatars.getAsJsonArray("hosts").get(0).getAsString());
        assertFalse(avatars.get("on").getAsBoolean());
    }

    @Test
    void viewer403() throws Exception {
        int port = listen();
        assertEquals(403, get(port, "/api/outbound", viewer).statusCode());
        assertEquals(401, get(port, "/api/outbound", null).statusCode());
    }

    @Test
    void listCarriesOffCopy() throws Exception {
        int port = listen();
        assertEquals(OutboundRefused.OFF_COPY, json(get(port, "/api/outbound", owner)).get("off_copy").getAsString());
    }

    @Test
    void avatarUnknownUuid404() throws Exception {
        avatarsOn();
        int port = listen();
        assertEquals(404, get(port, "/api/avatar/" + STRANGER, owner).statusCode());
        assertEquals(0, fetches.get(), "a player this server never saw is never fetched");
    }

    @Test
    void avatarMalformed400() throws Exception {
        avatarsOn();
        int port = listen();
        for (String bad : List.of("not-a-uuid", "..%2F..%2Fetc", SEEN + "0", SEEN.substring(1), "",
                "069a79f4-44e9-4726-a5be-fca90e38aaf",
                // Near misses that only a strict shape check refuses: stray dashes, a non-hex letter, a suffix, a path.
                "069a79f4-44e94726-a5befca9-0e38aaf5", SEEN + "-", "-" + SEEN, "069a79f444e94726a5befca90e38aafg",
                SEEN + ".img", SEEN + "%2Fx", "%20" + SEEN)) {
            assertEquals(400, get(port, "/api/avatar/" + bad, owner).statusCode(), bad);
        }
        assertEquals(0, fetches.get());
    }

    @Test
    void avatarAcceptsUndashed() throws Exception {
        avatarsOn();
        int port = listen();
        HttpResponse<byte[]> plain = get(port, "/api/avatar/" + SEEN, owner);
        assertEquals(200, plain.statusCode());
        assertEquals("image/png", plain.headers().firstValue("Content-Type").orElse(""));
        assertArrayEquals(PNG, plain.body());
        HttpResponse<byte[]> dashed = get(port, "/api/avatar/" + SEEN_DASHED, owner);
        assertEquals(200, dashed.statusCode());
        assertArrayEquals(PNG, dashed.body());
        HttpResponse<byte[]> upper = get(port, "/api/avatar/" + SEEN.toUpperCase(), viewer);
        assertEquals(200, upper.statusCode(), "a viewer sees the same pictures as any signed-in account");
    }

    @Test
    void avatarCached24h() throws Exception {
        avatarsOn();
        int port = listen();
        assertEquals(200, get(port, "/api/avatar/" + SEEN, owner).statusCode());
        assertEquals(200, get(port, "/api/avatar/" + SEEN_DASHED, owner).statusCode());
        assertEquals(1, fetches.get(), "the second look comes from the disk");
        Path cached = WatchtowerPaths.watchtowerRoot(dir).resolve("avatars").resolve(SEEN + ".img");
        assertTrue(Files.isRegularFile(cached));
        Files.setLastModifiedTime(cached, FileTime.from(Instant.now().minusSeconds(25 * 3600)));
        assertEquals(200, get(port, "/api/avatar/" + SEEN, owner).statusCode());
        assertEquals(2, fetches.get(), "a picture older than a day is fetched again");
    }

    @Test
    void halfSignedInSessionIsRefused() throws Exception {
        avatarsOn();
        int port = listen();
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState mustChange = DashboardAuthServices.sessions().createSession(
                o.id, o.username, AccountRole.OWNER, true, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        SessionManager.SessionState totpPending = DashboardAuthServices.sessions().createSession(
                o.id, o.username, AccountRole.OWNER, false, true, false, SessionManager.DEFAULT_TTL_SECONDS);
        for (SessionManager.SessionState half : List.of(mustChange, totpPending)) {
            String cookie = SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(half);
            assertEquals(403, get(port, "/api/avatar/" + SEEN, cookie).statusCode());
        }
        assertEquals(0, fetches.get(), "a half-signed-in session never makes the server call out");
    }

    @Test
    void avatarOffRefuses() throws Exception {
        int port = listen();
        HttpResponse<byte[]> r = get(port, "/api/avatar/" + SEEN, owner);
        assertEquals(403, r.statusCode());
        assertEquals("turned_off", json(r).get("error").getAsString());
        assertEquals(OutboundRefused.OFF_COPY, json(r).get("message").getAsString());
        assertEquals(0, fetches.get());
        assertFalse(Files.exists(WatchtowerPaths.watchtowerRoot(dir).resolve("avatars")));
    }

    /** R52 T7a fix round 2: with avatars off every request is turned_off, a stranger included. */
    @Test
    void avatarOffRefusesAnUnseenPlayerToo() throws Exception {
        int port = listen();
        HttpResponse<byte[]> r = get(port, "/api/avatar/" + STRANGER, owner);
        assertEquals(403, r.statusCode());
        assertEquals("turned_off", json(r).get("error").getAsString());
        assertEquals(0, fetches.get());
    }

    /** R52 T2c minor: crafthead sends PNG; a JPEG body is not an avatar. */
    @Test
    void jpegBodyIsRefused() throws Exception {
        avatarsOn();
        upstream.set(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4, 5});
        int port = listen();
        HttpResponse<byte[]> r = get(port, "/api/avatar/" + SEEN, owner);
        assertEquals(502, r.statusCode());
        assertFalse("image/jpeg".equals(r.headers().firstValue("Content-Type").orElse("")));
    }

    /** R52 T2c minor: a refusal that is not OFF still shows the last good picture. */
    @Test
    void staleCopyServedWhenTheDoorRefuses() throws Exception {
        avatarsOn();
        int port = listen();
        assertEquals(200, get(port, "/api/avatar/" + SEEN, owner).statusCode());
        Path cached = WatchtowerPaths.watchtowerRoot(dir).resolve("avatars").resolve(SEEN + ".img");
        Files.setLastModifiedTime(cached, FileTime.from(Instant.now().minusSeconds(25 * 3600)));
        upstreamFails.set(new OutboundRefused("player-avatars", OutboundRefused.Reason.HOST, "crafthead.net", "no"));
        HttpResponse<byte[]> r = get(port, "/api/avatar/" + SEEN, owner);
        assertEquals(200, r.statusCode());
        assertArrayEquals(PNG, r.body());
    }
}
