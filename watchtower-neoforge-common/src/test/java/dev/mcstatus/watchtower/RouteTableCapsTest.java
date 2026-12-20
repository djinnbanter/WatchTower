package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** A route row names its body cap from RequestBodies; a handler never reads the body itself. */
class RouteTableCapsTest {

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;
    private String ownerCookie;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(),
                LoggerFactory.getLogger("RouteTableCapsTest"));
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        SessionManager.SessionState s = DashboardAuthServices.sessions().createSession(
                DashboardAuthServices.store().ownerAccount().id, "owner", AccountRole.OWNER, false, false, false,
                SessionManager.DEFAULT_TTL_SECONDS);
        ownerCookie = DashboardAuthServices.sessions().cookieValue(s);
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

    private static Path mainBase() {
        Path base = Path.of("src/main/java/dev/mcstatus/watchtower");
        return Files.isDirectory(base) ? base : Path.of("watchtower-neoforge-common").resolve(base);
    }

    private static List<Path> routeSources() throws Exception {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> all = Stream.concat(Files.list(mainBase().resolve("http/routes")), Files.list(mainBase()))) {
            all.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
        }
        return files;
    }

    private static Set<Integer> constants() throws Exception {
        Set<Integer> out = new HashSet<>();
        for (Field f : RequestBodies.class.getDeclaredFields()) {
            if (Modifier.isPublic(f.getModifiers()) && Modifier.isStatic(f.getModifiers())
                    && f.getType() == int.class) {
                out.add(f.getInt(null));
            }
        }
        return out;
    }

    private static List<Route> live() {
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        return DashboardHttpServer.dashboardRoutes(deps);
    }

    @Test
    void noLiteralCaps() throws Exception {
        Pattern row = Pattern.compile(
                "new Route\\(\\s*[^,]+,\\s*(?:Set\\.of\\([^)]*\\)|[^,]+),\\s*Access\\.\\w+,\\s*[^,]+,"
                        + "\\s*([^,]+),\\s*Upload\\.", Pattern.DOTALL);
        List<String> bad = new ArrayList<>();
        int seen = 0;
        for (Path file : routeSources()) {
            Matcher m = row.matcher(Files.readString(file).replace("\r\n", "\n"));
            while (m.find()) {
                seen++;
                String cap = m.group(1).trim();
                if (!cap.equals("0") && !cap.startsWith("RequestBodies.")) {
                    bad.add(file.getFileName() + ": " + cap);
                }
            }
        }
        assertTrue(seen > 100, "the scan found the rows: " + seen);
        assertTrue(bad.isEmpty(), String.join("\n", bad));
        Set<Integer> allowed = constants();
        allowed.add(0);
        for (Route route : live()) {
            assertTrue(allowed.contains(route.bodyCap()), route.path() + " has cap " + route.bodyCap());
        }
    }

    @Test
    void noHandlerReadsItsOwnBody() throws Exception {
        List<String> banned = List.of("RequestBodies.read(", "RequestBodies.readString(", "getRequestBody()",
                "ReplayBody");
        List<String> hits = new ArrayList<>();
        for (Path file : routeSources()) {
            String name = file.getFileName().toString();
            // RequestBodies is the one reader; auth bodies are outside the body-size cap and keep DashboardAuthHttp.parseBody.
            if (name.equals("RequestBodies.java") || name.equals("DashboardAuthHttp.java")) {
                continue;
            }
            for (String line : Files.readString(file).replace("\r\n", "\n").split("\n")) {
                String code = line.strip();
                if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) {
                    continue;
                }
                for (String needle : banned) {
                    if (code.contains(needle)) {
                        hits.add(file.getFileName() + ": " + code);
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), String.join("\n", hits));
    }

    @Test
    void sparkUploadCapLivesOnTheRow() {
        Route row = live().stream().filter(r -> r.path().equals("/api/spark/upload")).findFirst().orElseThrow();
        assertEquals(RequestBodies.SPARK_UPLOAD, row.bodyCap());
    }

    @Test
    void suppressCapOnTheRow() throws Exception {
        for (String path : List.of("/api/issues/suppress", "/api/issues/unsuppress")) {
            HttpResponse<String> reply = post(path, "x".repeat(4097));
            assertEquals(413, reply.statusCode(), path);
            assertTrue(reply.headers().firstValue("Content-Type").orElse("").startsWith("application/json"), path);
            JsonObject body = JsonParser.parseString(reply.body()).getAsJsonObject();
            assertEquals("too_large", body.get("error").getAsString(), path);
        }
    }

    @Test
    void heartbeatOverCapIs413() throws Exception {
        Route row = live().stream().filter(r -> r.path().equals("/api/backups/heartbeat")).findFirst().orElseThrow();
        assertEquals(16 * 1024, row.bodyCap());
        HttpResponse<String> reply = post("/api/backups/heartbeat", "x".repeat(16 * 1024 + 1));
        assertEquals(413, reply.statusCode(), reply.body());
    }

    /** Moved here from RulebookRoutesTest.oversizedSwitchBodyIs413PlainText: the row holds the cap now. */
    @Test
    void rulebookWriteBodiesOverCapAre413() throws Exception {
        for (String path : List.of("/api/rulebook/rules/switch", "/api/rulebook/update")) {
            Route row = live().stream().filter(r -> r.path().equals(path)).findFirst().orElseThrow();
            assertEquals(RequestBodies.SMALL, row.bodyCap(), path);
            HttpResponse<String> reply = post(path, "{\"id\":\"" + "x".repeat(20_000) + "\"}");
            assertEquals(413, reply.statusCode(), path);
            assertTrue(reply.body().contains("too_large"), reply.body());
        }
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + dashboard.boundPort() + path))
                .header("Cookie", SessionManager.COOKIE_NAME + "=" + ownerCookie)
                .header("Content-Type", "application/json")
                .header("Sec-Fetch-Site", "same-origin")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
