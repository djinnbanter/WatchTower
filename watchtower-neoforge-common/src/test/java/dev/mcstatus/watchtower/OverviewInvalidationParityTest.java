package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.routes.Deps;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R42 review M2: a write that dropped the Overview cache before R42 still drops it, so the Overview does not show
 * the state from before a mod change, a config edit, a report run or a restore test.
 */
class OverviewInvalidationParityTest {

    /**
     * Writes that dropped the Overview before R42 and, by the R42 spec, no longer do: they run a question or a
     * check and change nothing the Overview shows. Anything else that dropped it must still drop it.
     */
    private static final Set<String> NOT_OVERVIEW_STATE = Set.of(
            "/api/support/compose", "/api/support/quality-gate", "/api/onboarding/audit",
            "/api/onboarding/discovery/start", "/api/weekly-digest", "/api/incidents/pin",
            "/api/modrinth/scan",
            "/api/mods/forensics/find-class", "/api/mods/forensics/find-package",
            "/api/mods/forensics/scan-corrupt");

    @Test
    void everyWriteThatDroppedTheOverviewStillDropsIt() throws Exception {
        Deps deps = new Deps(Set.of(), () -> null, () -> {
        }, (event, session, target, detail, ip) -> {
        }, () -> null);
        Map<String, Route> live = new HashMap<>();
        for (Route route : DashboardHttpServer.dashboardRoutes(deps)) {
            live.put(route.path(), route);
        }
        List<String> lost = new ArrayList<>();
        try (InputStream in = getClass().getResourceAsStream("/routes-before.json")) {
            assertTrue(in != null);
            JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            for (JsonElement element : root.getAsJsonArray("routes")) {
                JsonObject row = element.getAsJsonObject();
                boolean writes = false;
                for (JsonElement method : row.getAsJsonArray("methods")) {
                    writes |= !method.getAsString().equals("GET") && !method.getAsString().equals("HEAD");
                }
                if (!writes || !row.get("dropsOverview").getAsBoolean()) {
                    continue;
                }
                String path = row.get("path").getAsString();
                Route now = live.get(path);
                assertTrue(now != null, path);
                // Self-service rows (own password, own appearance) never touched the Overview.
                if (!now.changesOverview() && !path.startsWith("/api/auth/") && !path.startsWith("/api/accounts")
                        && !NOT_OVERVIEW_STATE.contains(path)) {
                    lost.add(path);
                }
            }
        }
        assertEquals(List.of(), lost);
    }
}
