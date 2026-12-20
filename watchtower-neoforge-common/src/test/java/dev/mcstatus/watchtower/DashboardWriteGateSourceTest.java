package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.RequestPolicy;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every state-changing dashboard route goes through the same-site gate (spec 3.9, 3.10). R42 moved the gate into
 * {@code RequestPolicy}, so this reads the live route table, not the old lambda list in the server class.
 */
class DashboardWriteGateSourceTest {

    private static final String PKG = "src/main/java/dev/mcstatus/watchtower/";

    /** Heartbeat authenticates with its own bearer token and has no browser session to forge. */
    private static final Set<String> TOKEN_AUTH = Set.of("handleBackupHeartbeat");

    /** These two keep their real handlers so the test can sign in; AuthRoutesTest covers their gate. */
    private static final Set<String> SIGN_IN = Set.of("/api/auth/login", "/api/auth/change-password");

    /** Auth handlers that answer a write and check the site themselves, before reading anything. */
    static final List<String> SELF_GATED = List.of(
            "handleLogin", "handleTotp", "handleLogout", "handleChangePassword", "handleChangeUsername",
            "handleTotpSetup", "handleTotpConfirm", "handleTotpDisable", "handleRecoveryRegenerate",
            "handleMyMinecraftLink", "handleMyAppearance");

    private static String read(String file) throws Exception {
        return Files.readString(Path.of(PKG + file)).replace("\r\n", "\n");
    }

    /** From the method signature to the closing brace of the method. */
    private static String body(String src, String signatureRegex) {
        Matcher m = Pattern.compile(signatureRegex).matcher(src);
        assertTrue(m.find(), "no method matching " + signatureRegex);
        int end = src.indexOf("\n    }\n", m.end());
        assertTrue(end > 0, signatureRegex);
        return src.substring(m.start(), end);
    }

    /** Names from {@code names} whose method in {@code src} does not call the same-site check. */
    static List<String> handlersWithoutSiteCheck(String src, List<String> names) {
        List<String> bad = new ArrayList<>();
        for (String name : names) {
            Matcher m = Pattern.compile("public static void " + name + "\\(HttpExchange ex[,)]").matcher(src);
            if (!m.find()) {
                bad.add(name);
                continue;
            }
            Matcher next = Pattern.compile("\\n    (?:(?:private|public|protected|static) )+[\\w<>\\[\\]]+ \\w+\\(")
                    .matcher(src);
            int end = next.find(m.end()) ? next.start() : src.length();
            if (!src.substring(m.end(), end).contains("rejectCrossSite(ex)")) {
                bad.add(name);
            }
        }
        return bad;
    }

    @Test
    void aHandlerWithoutTheSiteCheckIsFound() {
        String planted = """
                    public static void handleSafe(HttpExchange ex) throws IOException {
                        if (rejectCrossSite(ex)) { return; }
                    }

                    public static void handleLeaky(HttpExchange ex) throws IOException {
                        sendText(ex, 200, "x");
                    }
                """;
        assertEquals(List.of("handleLeaky", "handleGone"),
                handlersWithoutSiteCheck(planted, List.of("handleSafe", "handleLeaky", "handleGone")));
    }

    @Test
    void everyAuthWriteHandlerRunsTheSiteCheck() throws Exception {
        assertEquals(List.of(), handlersWithoutSiteCheck(read("DashboardAuthHttp.java"), SELF_GATED));
    }

    @Test
    void theOldPerRouteGateIsGone() throws Exception {
        String server = read("DashboardHttpServer.java");
        assertFalse(server.contains("requireApiAuth("), "the policy is the one gate now");
        assertFalse(server.contains("SELF_AUDITED"), "the route row says who audits itself");
    }

    private static String writeMethod(Route route) {
        return route.methods().stream()
                .filter(m -> !m.equals("GET") && !m.equals("HEAD"))
                .sorted()
                .findFirst()
                .orElse(null);
    }

    @Test
    void everyWriteRowRefusesACrossSiteRequestExceptTheHeartbeat() throws Exception {
        Path tmp = Files.createTempDirectory("gate");
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(tmp));
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map<String, AtomicBoolean> reached = new LinkedHashMap<>();
        Map<String, Route> writes = new LinkedHashMap<>();
        ModMutateRunnerTest.FakeServer fake = new ModMutateRunnerTest.FakeServer(tmp);
        Deps deps = new Deps(Set.of("127.0.0.1", "localhost", "[::1]"), () -> fake, () -> {
        }, DashboardAudit::record, () -> null);
        AuthRoutesKit kit = null;
        try {
            for (Route route : DashboardHttpServer.dashboardRoutes(deps)) {
                if (SIGN_IN.contains(route.path())) {
                    http.createContext(route.path(), route.path().endsWith("login")
                                    ? DashboardAuthHttp::handleLogin : DashboardAuthHttp::handleChangePassword)
                            .getFilters().add(new AnswerAlwaysFilter());
                    continue;
                }
                if (writeMethod(route) == null) {
                    continue;
                }
                AtomicBoolean flag = new AtomicBoolean();
                reached.put(route.path(), flag);
                writes.put(route.path(), route);
                Route stub = new Route(route.path(), route.methods(), route.access(), route.capability(),
                        route.bodyCap(), route.upload(), route.selfAudited(), route.changesOverview(),
                        route.writeChecked(), false, req -> {
                            flag.set(true);
                            DashboardAuthHttp.sendText(req.exchange(), 200, "ok");
                        });
                http.createContext(route.path(), RequestPolicy.wrap(stub, deps))
                        .getFilters().add(new AnswerAlwaysFilter());
            }
            http.start();
            kit = new AuthRoutesKit(tmp, http.getAddress().getPort());
            kit.makeOwnerReady();
            String cookie = kit.ownerSession().cookie();
            HttpClient client = HttpClient.newHttpClient();
            List<String> accepted = new ArrayList<>();
            List<String> tokenRows = new ArrayList<>();
            for (Route route : writes.values()) {
                if (route.access() == Access.TOKEN) {
                    tokenRows.add(route.path());
                    continue;
                }
                String method = writeMethod(route);
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.getAddress().getPort()
                                        + route.path()))
                                .header("Cookie", cookie)
                                .header("Origin", "http://evil.example")
                                .header("Content-Type", "application/json")
                                .method(method, HttpRequest.BodyPublishers.ofString("{}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 403 || reached.get(route.path()).get()) {
                    accepted.add(method + " " + route.path() + " -> " + response.statusCode());
                }
            }
            assertEquals(List.of(), accepted, "write rows that let a cross-site request through");
            assertEquals(List.of("/api/backups/heartbeat"), tokenRows);
        } finally {
            if (kit != null) {
                kit.close();
            }
            http.stop(0);
            DashboardAuthServices.setAuditPathForTest(null);
        }
    }

    @Test
    void theHeartbeatRowUsesItsOwnToken() throws Exception {
        String backups = read("http/routes/BackupRoutes.java");
        int heartbeat = backups.indexOf("\"/api/backups/heartbeat\"");
        assertTrue(heartbeat >= 0, "heartbeat row");
        int handlerRef = backups.indexOf("BackupRoutes::handleBackupHeartbeat", heartbeat);
        assertTrue(handlerRef > heartbeat, backups.substring(heartbeat, Math.min(backups.length(), heartbeat + 400)));
        String row = backups.substring(heartbeat, handlerRef);
        assertTrue(row.contains("Access.TOKEN"), row);
        for (String handler : TOKEN_AUTH) {
            String method = body(backups, "void " + handler + "\\(Request req\\)");
            assertTrue(method.contains("requireBackupWebhookAuth("), handler);
        }
    }

    /** R65 T1: the row holds the admin rule; the handler no longer repeats it. */
    @Test
    void supportBundleAndLogsContentNeedAdminOrOwner() throws Exception {
        String logs = read("http/routes/LogsRoutes.java");
        int content = logs.indexOf("\"/api/logs/content\"");
        assertTrue(content >= 0, "content row");
        int logsHandlerRef = logs.indexOf("LogsRoutes::handleLogsContent", content);
        assertTrue(logsHandlerRef > content, logs.substring(content, Math.min(logs.length(), content + 400)));
        String logsRow = logs.substring(content, logsHandlerRef);
        assertTrue(logsRow.contains("Access.ROLE_ADMIN"), logsRow);
        assertFalse(logsRow.contains("Access.FULL_SESSION"), logsRow);
        String logsMethod = body(logs, "void handleLogsContent\\(Request req\\)");
        assertFalse(logsMethod.contains("requireAdminOrOwner("), "the row holds the role check");

        String reports = read("http/routes/ReportRoutes.java");
        int bundle = reports.indexOf("\"/api/support/bundle\"");
        assertTrue(bundle >= 0, "bundle row");
        int handlerRef = reports.indexOf("ReportRoutes::handleSupportBundle", bundle);
        assertTrue(handlerRef > bundle, reports.substring(bundle, Math.min(reports.length(), bundle + 400)));
        String row = reports.substring(bundle, handlerRef);
        assertTrue(row.contains("Access.ROLE_ADMIN"), row);
        assertFalse(row.contains("Access.FULL_SESSION"), row);
        String method = body(reports, "void handleSupportBundle\\(Request req\\)");
        assertFalse(method.contains("requireAdminOrOwner("), "the row holds the role check");
    }

    @Test
    void sameSiteChecksLiveInDashboardAuthHttp() throws Exception {
        String auth = read("DashboardAuthHttp.java");
        assertTrue(auth.contains("static boolean isSameSiteJson(HttpExchange ex)"));
        assertTrue(auth.contains("static boolean isSameSiteUpload(HttpExchange ex)"));
        assertFalse(read("StorageRoutes.java").contains("static boolean isSameSiteJson("), "moved, not copied");
    }
}
