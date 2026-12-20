package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class DashboardBootTest {

    private static final String WEBHOOK_TOKEN = "boot-test-token";
    private static final int MAX_SENT_BODY = 2_000_000;

    /** Paths left out of one check: today's status is not the one that check wants. */
    private static final Map<String, Set<String>> KNOWN = Map.of(
            "noSession", Set.of(),
            "viewerWrite", Set.of(),
            "crossSite", Set.of(),
            "wrongMethod", Set.of(),
            // The fixture installs no rulebook, so these two answer 500 before the cap matters. A check with a
            // rulebook installed belongs to the rulebook route tests.
            "overCap", Set.of("/api/rulebook/rules/switch", "/api/rulebook/update"));

    /** HEAD counts as allowed only when it matches GET and the status is not 405 or 500. None do. */
    private static final Set<String> HEAD_ALLOWED = Set.of();

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;
    private List<Route> routes;
    private int port;
    private String ownerCookie;
    private String viewerCookie;

    @BeforeEach
    void start() throws Exception {
        Path conf = WatchtowerFiles.conf(serverDir);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_WEBHOOK_TOKEN=" + WEBHOOK_TOKEN + "\nUPDATE_CHECK=false\n",
                StandardCharsets.UTF_8);

        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);

        DashboardAuthRecord owner = DashboardAuthServices.store().findByUsername(DashboardAuthRecord.DEFAULT_USERNAME);
        assertTrue(owner != null, "default owner");
        DashboardAuthServices.store().setPassword(owner.id, "owner-boot-pass-1".toCharArray());
        String viewerName = DashboardAuthServices.store()
                .createAccount("viewer", AccountRole.VIEWER, owner.id).username();
        DashboardAuthRecord viewer = DashboardAuthServices.store().findByUsername(viewerName);
        assertTrue(viewer != null, "viewer account");
        DashboardAuthServices.store().setPassword(viewer.id, "viewer-boot-pass-1".toCharArray());
        ownerCookie = openSession(owner, AccountRole.OWNER);
        viewerCookie = openSession(viewer, AccountRole.VIEWER);

        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
        port = dashboard.boundPort();
        assertTrue(port > 0, "dashboard did not bind");
        routes = loadRoutes();
    }

    @AfterEach
    void stop() {
        if (dashboard != null) {
            dashboard.stop();
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    @Test
    void noSessionGets401() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            if ("public".equals(route.auth)) {
                continue;
            }
            if (known("noSession", route.path)) {
                continue;
            }
            Reply reply = exchange(route.methods.get(0), route.path, null, Site.PLAIN, null, null, null, false);
            if (reply.status != 401) {
                failures.add(line("noSession", route.path, reply, 401));
            }
        }
        finish("noSession", failures);
    }

    @Test
    void viewerWriteGets403() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            if (!"requireApiAuth".equals(route.auth)) {
                continue;
            }
            if (route.write() && !known("viewerWrite", route.path)) {
                Reply reply = exchange(route.writeMethod(), route.path, viewerCookie, Site.SAME,
                        null, null, null, false);
                if (reply.status != 403) {
                    failures.add(line("viewerWrite", route.path, reply, 403));
                }
            }
            if (route.ownerOrAdmin() && route.methods.contains("GET") && !known("viewerWrite", route.path)) {
                Reply reply = exchange("GET", route.path, viewerCookie, Site.SAME, null, null, null, false);
                if (reply.status != 403) {
                    failures.add(line("viewerWrite", route.path + " GET", reply, 403));
                }
            }
        }
        finish("viewerWrite", failures);
    }

    @Test
    void wrongMethodGets405() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            if (known("wrongMethod", route.path)) {
                continue;
            }
            Reply reply = exchange("DELETE", route.path, ownerCookie, Site.SAME, null, null, null, false);
            if (reply.status != 405) {
                failures.add(line("wrongMethod", route.path, reply, 405));
            }
        }
        finish("wrongMethod", failures);
    }

    @Test
    void crossSiteWriteGets403() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            if (!route.checksSameSite() || known("crossSite", route.path)) {
                continue;
            }
            Reply reply = exchange(route.writeMethod(), route.path, ownerCookie, Site.FOREIGN,
                    null, null, null, false);
            if (reply.status != 403) {
                failures.add(line("crossSite", route.path, reply, 403));
            }
        }
        finish("crossSite", failures);
    }

    @Test
    void overCapGets413() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            if (route.bodyCap == null || known("overCap", route.path)) {
                continue;
            }
            int size = route.bodyCap + 1;
            byte[] body = size <= MAX_SENT_BODY ? new byte[size] : null;
            Integer declared = body == null ? size : null;
            String type = "/api/spark/upload".equals(route.path)
                    ? "application/octet-stream" : "application/json";
            boolean webhook = "/api/backups/heartbeat".equals(route.path);
            Reply reply = exchange(route.writeMethod(), route.path, ownerCookie, Site.SAME,
                    type, body, declared, webhook);
            if (reply.status != 413) {
                failures.add(line("overCap", route.path, reply, 413));
            }
        }
        finish("overCap", failures);
    }

    @Test
    void headStillAllowedWhereItWas() throws Exception {
        TreeSet<String> allowed = new TreeSet<>();
        List<String> failures = new ArrayList<>();
        for (Route route : routes) {
            Reply get = exchange("GET", route.path, ownerCookie, Site.PLAIN, null, null, null, false);
            Reply head = exchange("HEAD", route.path, ownerCookie, Site.PLAIN, null, null, null, false);
            if (get.error != null || head.error != null) {
                failures.add(route.path + " GET " + get.status + " " + get.error
                        + " HEAD " + head.status + " " + head.error);
                continue;
            }
            if (get.status == head.status && get.status != 405 && get.status != 500) {
                allowed.add(route.path);
            }
        }
        if (!failures.isEmpty()) {
            finish("head", failures);
        }
        assertEquals(HEAD_ALLOWED, allowed);
    }

    @Test
    void liveDoesNotParseFactsEachPoll() throws Exception {
        FactsCache.resetForTests();
        Path reportDir = WatchtowerFiles.reportDir(serverDir);
        Files.createDirectories(reportDir);
        Files.writeString(reportDir.resolve(ReportNames.factsName("boot-live")),
                "{\"meta\":{\"hostname\":\"boot-live\"}}\n", StandardCharsets.UTF_8);
        for (int i = 0; i < 10; i++) {
            Reply reply = exchange("GET", "/api/live", ownerCookie, Site.PLAIN, null, null, null, false);
            assertEquals(200, reply.status, "live poll " + i);
        }
        assertEquals(1, FactsCache.parseCount());
    }

    @Test
    void noAbsolutePathsInResponses() throws Exception {
        String abs = serverDir.toAbsolutePath().normalize().toString();
        String absSlash = abs.replace('\\', '/');
        List<String> hits = new ArrayList<>();
        for (Route route : routes) {
            if (!route.methods.contains("GET")) {
                continue;
            }
            Full full = readFull("GET", route.path);
            if (full.body == null || full.body.isBlank()) {
                continue;
            }
            String trimmed = full.body.stripLeading();
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                continue;
            }
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(full.body);
            } catch (RuntimeException ignored) {
                continue;
            }
            walkAbsolute(route.path, parsed, abs, absSlash, hits);
        }
        if (!hits.isEmpty()) {
            fail("absolute paths\n" + String.join("\n", hits));
        }
    }

    @Test
    void crashContextSameAnswerForMissingAndOutside() throws Exception {
        Full missing = readFull("GET", "/api/crashes/context?file=missing-crash.txt");
        Full outside = readFull("GET", "/api/crashes/context?file=..%2Foutside.txt");
        assertEquals(404, missing.status);
        assertEquals(404, outside.status);
        assertEquals(missing.body, outside.body);
        JsonObject body = JsonParser.parseString(missing.body).getAsJsonObject();
        assertEquals("not_found", body.get("error").getAsString());
        assertEquals("Crash not found", body.get("message").getAsString());
    }

    @Test
    void crashContextNeverAnswers500ForOddIds() throws Exception {
        for (String q : new String[] {
                "file=missing-crash.txt", "file=zz-missing.txt", "file=a%2Ab.txt", "file=a%3Ab.txt", "file=..%5Coutside.txt", "file=external-kill-not-a-time"}) {
            Full full = readFull("GET", "/api/crashes/context?" + q);
            assertEquals(404, full.status, q + " " + full.body);
            assertEquals("Crash not found",
                    JsonParser.parseString(full.body).getAsJsonObject().get("message").getAsString(), q);
        }
        Full kill = readFull("GET",
                "/api/crashes/context?file=external-kill-2026-11-06T10%3A34%3A19.987825900Z&minutes=10");
        assertEquals(200, kill.status);
    }

    @Test
    void oddFileNamesNeverReach500OrHangOnTheFileRoutes() throws Exception {
        String[] odd = {"a%3Ab.txt", "C%3Ax", "x%3Ay.log", "a%2Ab.log", "a%3Fb.log", "a%00b.log", "a%3Cb.txt", "CON.log", "nul.txt"};
        for (String name : odd) {
            for (String route : new String[] {
                    "/api/crashes/report?file=", "/api/logs/content?file=", "/api/soft-hang/dump?file="}) {
                Full full = readFull("GET", route + name);
                assertTrue(full.status >= 400 && full.status < 500, route + name + " -> " + full.status + " " + full.body);
            }
            Full facts = readFull("GET", "/api/reports/get?facts=watchtower-facts-" + name.replace(".txt", "").replace(".log", "") + ".json");
            assertTrue(facts.status >= 400 && facts.status < 500, "facts " + name + " -> " + facts.status + " " + facts.body);
        }
    }

    @Test
    void externalKillContextHasAPreCrashObject() throws Exception {
        Full kill = readFull("GET",
                "/api/crashes/context?file=external-kill-2026-11-06T10%3A34%3A19.987825900Z&minutes=10");
        assertEquals(200, kill.status);
        JsonObject body = JsonParser.parseString(kill.body).getAsJsonObject();
        assertTrue(body.get("pre_crash").isJsonObject(), kill.body);
        assertTrue(body.getAsJsonObject("pre_crash").size() > 0, kill.body);
    }

    private static void walkAbsolute(String where, JsonElement element, String abs, String absSlash, List<String> hits) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                walkAbsolute(where + "." + entry.getKey(), entry.getValue(), abs, absSlash, hits);
            }
            return;
        }
        if (element.isJsonArray()) {
            int i = 0;
            for (JsonElement child : element.getAsJsonArray()) {
                walkAbsolute(where + "[" + i + "]", child, abs, absSlash, hits);
                i++;
            }
            return;
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return;
        }
        String value = element.getAsString();
        if (underServer(value, abs, absSlash)) {
            hits.add(where + "=" + value);
        }
    }

    private static boolean underServer(String value, String abs, String absSlash) {
        if (value.equals(abs) || value.equals(absSlash)) {
            return true;
        }
        return value.startsWith(abs + "\\") || value.startsWith(abs + "/") || value.startsWith(absSlash + "/");
    }

    private static void finish(String check, List<String> failures) {
        if (!failures.isEmpty()) {
            fail(check + "\n" + String.join("\n", failures));
        }
    }

    private static String line(String check, String path, Reply reply, int wanted) {
        String error = reply.error == null ? "" : " " + reply.error;
        return check + " " + path + " today=" + reply.status + " wanted=" + wanted + error;
    }

    private static boolean known(String check, String path) {
        Set<String> paths = KNOWN.get(check);
        return paths != null && paths.contains(path);
    }

    private static String openSession(DashboardAuthRecord account, AccountRole role) {
        SessionManager.SessionState state = DashboardAuthServices.sessions().createSession(
                account.id, account.username, role, false, false, false, SessionManager.DEFAULT_TTL_SECONDS);
        return DashboardAuthServices.sessions().cookieValue(state);
    }

    private static List<Route> loadRoutes() throws IOException {
        try (InputStream in = DashboardBootTest.class.getResourceAsStream("/routes-before.json")) {
            assertTrue(in != null, "routes-before.json is on the test classpath");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            assertEquals(128, root.get("ctxCount").getAsInt());
            JsonArray rows = root.getAsJsonArray("routes");
            List<Route> loaded = new ArrayList<>();
            for (JsonElement element : rows) {
                JsonObject row = element.getAsJsonObject();
                List<String> methods = new ArrayList<>();
                for (JsonElement method : row.getAsJsonArray("methods")) {
                    methods.add(method.getAsString());
                }
                JsonElement cap = row.get("bodyCap");
                Integer bodyCap = cap == null || cap.isJsonNull() ? null : cap.getAsInt();
                JsonElement role = row.get("roleOrCapability");
                loaded.add(new Route(
                        row.get("path").getAsString(),
                        List.copyOf(methods),
                        row.get("auth").getAsString(),
                        role == null || role.isJsonNull() ? null : role.getAsString(),
                        bodyCap));
            }
            assertEquals(126, loaded.size());
            return List.copyOf(loaded);
        }
    }

    private Reply exchange(String method, String path, String cookie, Site site, String contentType,
            byte[] body, Integer declaredLength, boolean backupToken) {
        int length = body != null ? body.length : (declaredLength != null ? declaredLength : -1);
        StringBuilder headers = new StringBuilder();
        headers.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        headers.append("Host: 127.0.0.1\r\n");
        headers.append("Connection: close\r\n");
        if (cookie != null) {
            headers.append("Cookie: ").append(SessionManager.COOKIE_NAME).append('=').append(cookie).append("\r\n");
        }
        if (site == Site.SAME) {
            headers.append("Sec-Fetch-Site: same-origin\r\n");
        } else if (site == Site.FOREIGN) {
            headers.append("Origin: http://evil.example\r\n");
        }
        if (contentType != null) {
            headers.append("Content-Type: ").append(contentType).append("\r\n");
        }
        if (backupToken) {
            headers.append("X-Watchtower-Backup-Token: ").append(WEBHOOK_TOKEN).append("\r\n");
        }
        if (length >= 0) {
            headers.append("Content-Length: ").append(length).append("\r\n");
        }
        headers.append("\r\n");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
            socket.setSoTimeout(8_000);
            OutputStream out = socket.getOutputStream();
            out.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            Thread writer = null;
            if (body != null && body.length > 0) {
                writer = new Thread(() -> {
                    try {
                        out.write(body);
                        out.flush();
                    } catch (IOException ignored) {
                        // the server can answer and close before the whole body is sent
                    }
                }, "dashboard-boot-body");
                writer.setDaemon(true);
                writer.start();
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = reader.readLine();
            if (writer != null) {
                writer.join(2_000);
            }
            if (statusLine == null) {
                return new Reply(-1, "no status line");
            }
            String[] parts = statusLine.split(" ");
            if (parts.length < 2) {
                return new Reply(-1, statusLine);
            }
            return new Reply(Integer.parseInt(parts[1]), null);
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new Reply(-1, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private enum Site {
        PLAIN, SAME, FOREIGN
    }

    private record Reply(int status, String error) {
    }

    private record Full(int status, String body) {
    }

    private Full readFull(String method, String path) {
        StringBuilder headers = new StringBuilder();
        headers.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        headers.append("Host: 127.0.0.1\r\n");
        headers.append("Connection: close\r\n");
        headers.append("Cookie: ").append(SessionManager.COOKIE_NAME).append('=').append(ownerCookie).append("\r\n");
        headers.append("\r\n");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
            socket.setSoTimeout(8_000);
            OutputStream out = socket.getOutputStream();
            out.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                raw.write(buf, 0, n);
            }
            byte[] bytes = raw.toByteArray();
            int split = indexOfHeaderEnd(bytes);
            if (split < 0) {
                return new Full(-1, "");
            }
            String head = new String(bytes, 0, split, StandardCharsets.ISO_8859_1);
            int lineEnd = head.indexOf('\n');
            String statusLine = lineEnd < 0 ? head : head.substring(0, lineEnd).trim();
            String[] parts = statusLine.split(" ");
            int status = parts.length < 2 ? -1 : Integer.parseInt(parts[1]);
            int bodyAt = split + 4;
            String body = new String(bytes, bodyAt, bytes.length - bodyAt, StandardCharsets.UTF_8);
            return new Full(status, body);
        } catch (IOException | RuntimeException e) {
            return new Full(-1, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static int indexOfHeaderEnd(byte[] bytes) {
        for (int i = 0; i + 3 < bytes.length; i++) {
            if (bytes[i] == '\r' && bytes[i + 1] == '\n' && bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private record Route(String path, List<String> methods, String auth, String role, Integer bodyCap) {
        boolean write() {
            for (String method : methods) {
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    return true;
                }
            }
            return false;
        }

        boolean ownerOrAdmin() {
            return "owner".equals(role) || "admin".equals(role);
        }

        boolean checksSameSite() {
            return write() && !"webhook token".equals(auth);
        }

        String writeMethod() {
            for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
                if (methods.contains(method)) {
                    return method;
                }
            }
            return methods.get(0);
        }
    }
}
