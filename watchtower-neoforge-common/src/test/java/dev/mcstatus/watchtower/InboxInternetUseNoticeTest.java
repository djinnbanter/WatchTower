package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.http.routes.IssueRoutes;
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
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T7a (D-87): the one-time Overview notice for the calls that are now off. It rides the inbox, shows while the
 * saved flag says it is pending, and goes away for good once it is dismissed.
 */
class InboxInternetUseNoticeTest {

    private static final Gson GSON = new Gson();

    @TempDir
    Path server;
    private HttpServer http;
    private String owner;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        ModRuntime.set(ctx, null);
        DashboardAuthServices.init(ctx);
        ModRuntime.bindServices(null, new WatchtowerScheduler());
        DashboardAuthRecord o = DashboardAuthServices.store().ownerAccount();
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                o.id, o.username, AccountRole.OWNER, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        owner = SessionManager.COOKIE_NAME + "=" + DashboardAuthServices.sessions().cookieValue(state);

        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> ctx, () -> {},
                DashboardAudit::record, () -> null);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        for (Route route : IssueRoutes.routes(deps)) {
            if (route.path().startsWith("/api/inbox")) {
                http.createContext(route.path(), RequestPolicy.wrap(route, deps)).getFilters()
                        .add(new AnswerAlwaysFilter());
            }
        }
        http.start();
    }

    @AfterEach
    void stop() {
        http.stop(0);
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
        DashboardAuthServices.setAuditPathForTest(null);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + http.getAddress().getPort() + path;
    }

    private JsonObject inbox() throws Exception {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(url("/api/inbox")))
                .header("Cookie", owner).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return GSON.fromJson(r.body(), JsonObject.class);
    }

    private static JsonObject find(JsonObject inbox, String id) {
        JsonArray items = inbox.getAsJsonArray("items");
        for (JsonElement el : items) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void noFlagNoNotice() throws Exception {
        assertNull(find(inbox(), "internet-use"));
    }

    @Test
    void pendingNoticeShowsWithPlainWordsAndWhereToTurnItOn() throws Exception {
        OutboundUpgradeNotice.onBoot(WatchtowerPaths.statePath(server), WatchtowerConf.empty(), false);
        JsonObject item = find(inbox(), "internet-use");
        assertNotNull(item, "the notice is in the inbox");
        assertEquals("internet_use", item.get("kind").getAsString());
        assertEquals("info", item.get("severity").getAsString());
        assertEquals("?tab=settings&panel=internet", item.get("href").getAsString());
        assertTrue(item.get("body").getAsString().contains("Internet use"), item.get("body").getAsString());
        JsonArray calls = item.getAsJsonObject("meta").getAsJsonArray("calls");
        assertEquals(2, calls.size());
    }

    @Test
    void dismissingItShowsItOnceAndClearsTheFlag() throws Exception {
        Path state = WatchtowerPaths.statePath(server);
        OutboundUpgradeNotice.onBoot(state, WatchtowerConf.empty(), false);
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(URI.create(url("/api/inbox/dismiss")))
                .header("Cookie", owner).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"internet-use\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        assertNull(find(inbox(), "internet-use"));
        assertEquals(List.of(), OutboundUpgradeNotice.pending(state));
        assertEquals(List.of(), OutboundUpgradeNotice.onBoot(state, WatchtowerConf.empty(), false),
                "a later boot does not bring it back");
        assertNull(find(inbox(), "internet-use"));
    }
}
