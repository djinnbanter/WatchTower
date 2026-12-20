package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * R65 T1: a route keeps its role and right when the check moves from the handler to the row. The before table is the
 * live table at 2b636d74 plus the rule each handler enforced itself.
 */
class RouteAccessTableTest {

    /** The three WIRE-01 rows and the four WIRE-06 rows are the only ones the rulings change. */
    private static final Map<String, String> RULED = Map.of(
            "/api/issues/ack", "CAPABILITY crashes.review",
            "/api/issues/acknowledge-all", "CAPABILITY crashes.review",
            "/api/inbox/dismiss", "CAPABILITY crashes.review",
            "/api/mods/mutate/quarantine", "CAPABILITY mods.disable",
            "/api/crashes/report", "ROLE_ADMIN",
            "/api/crashes/context", "ROLE_ADMIN",
            "/api/fs/list", "ROLE_ADMIN",
            "/api/fs/roots", "ROLE_ADMIN");

    private static String key(String path, Collection<String> methods) {
        return path + " " + String.join(",", new TreeSet<>(methods));
    }

    private static Map<String, String> before() throws Exception {
        try (InputStream in = RouteAccessTableTest.class.getResourceAsStream("/route-access-before.json")) {
            assertNotNull(in, "route-access-before.json is on the test classpath");
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Map<String, String> out = new LinkedHashMap<>();
            JsonArray rows = root.getAsJsonArray("routes");
            for (JsonElement el : rows) {
                JsonObject row = el.getAsJsonObject();
                List<String> methods = new ArrayList<>();
                row.getAsJsonArray("methods").forEach(m -> methods.add(m.getAsString()));
                String rule = row.get("access").getAsString();
                if (row.has("handler_check")) {
                    JsonObject check = row.getAsJsonObject("handler_check");
                    rule = check.get("access").getAsString()
                            + (check.has("capability") ? " " + check.get("capability").getAsString() : "");
                }
                out.put(key(row.get("path").getAsString(), methods), rule);
            }
            return out;
        }
    }

    /** The write_checked and self_audited flags of each route at 2b636d74, keyed like {@link #before()}. */
    private static Map<String, String> beforeFlags() throws Exception {
        try (InputStream in = RouteAccessTableTest.class.getResourceAsStream("/route-access-before.json")) {
            assertNotNull(in, "route-access-before.json is on the test classpath");
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Map<String, String> out = new LinkedHashMap<>();
            for (JsonElement el : root.getAsJsonArray("routes")) {
                JsonObject row = el.getAsJsonObject();
                List<String> methods = new ArrayList<>();
                row.getAsJsonArray("methods").forEach(m -> methods.add(m.getAsString()));
                assertTrue(row.has("write_checked") && row.has("self_audited"), row.toString());
                out.put(key(row.get("path").getAsString(), methods), "writeChecked=" + row.get("write_checked").getAsBoolean()
                        + " selfAudited=" + row.get("self_audited").getAsBoolean());
            }
            return out;
        }
    }

    private static Map<String, Route> live() {
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        Map<String, Route> out = new LinkedHashMap<>();
        for (Route route : DashboardHttpServer.dashboardRoutes(deps)) {
            out.put(key(route.path(), route.methods()), route);
        }
        return out;
    }

    @Test
    void everyRouteKeepsItsAccessExceptTheRulings() throws Exception {
        Map<String, String> before = before();
        Map<String, Route> live = live();
        assertEquals(before.keySet(), live.keySet(), "a route was added or removed");
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Route> e : live.entrySet()) {
            Route route = e.getValue();
            String now = route.access().name()
                    + (route.access() == Access.CAPABILITY ? " " + route.capability() : "");
            String path = route.path();
            String expected = RULED.getOrDefault(path, before.get(e.getKey()));
            if (!expected.equals(now)) {
                changed.add(e.getKey() + ": expected " + expected + " but the row says " + now);
            }
        }
        assertTrue(changed.isEmpty(), String.join("\n", changed));
    }

    @Test
    void everyRouteKeepsItsWriteCheckAndAuditFlags() throws Exception {
        Map<String, String> before = beforeFlags();
        Map<String, Route> live = live();
        assertEquals(before.keySet(), live.keySet(), "a route was added or removed");
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, Route> e : live.entrySet()) {
            String now = "writeChecked=" + e.getValue().writeChecked() + " selfAudited=" + e.getValue().selfAudited();
            if (!before.get(e.getKey()).equals(now)) {
                changed.add(e.getKey() + ": before " + before.get(e.getKey()) + " but the row says " + now);
            }
        }
        assertTrue(changed.isEmpty(), String.join(System.lineSeparator(), changed));
    }

    @Test
    void rulebookWriteRowsStayWriteChecked() {
        Map<String, Route> live = live();
        for (String path : List.of("/api/rulebook/rules/switch", "/api/rulebook/update")) {
            Route route = live.get(key(path, List.of("POST")));
            assertNotNull(route, path);
            assertEquals(Access.FULL_SESSION, route.access(), path);
            assertTrue(route.writeChecked(), path + " must be write-gated by the row");
        }
    }
}
