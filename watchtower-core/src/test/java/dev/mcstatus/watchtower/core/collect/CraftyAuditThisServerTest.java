package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * R53 T4c part A: the panel audit log covers every server on the panel; only this server's rows count.
 * Fixture: samples/collect/crafty-other-server-audit (real row shape: "... for server NAME with ID: uuid").
 */
class CraftyAuditThisServerTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "crafty-other-server-audit", "crafty")
            .toAbsolutePath().normalize();
    private static final String OURS = "aaaaaaaa-1111-4222-8333-444444444444";

    private static JsonObject scan(ReportConfig cfg) {
        JsonObject staging = new JsonObject();
        staging.add("events", new JsonArray());
        staging.add("optional", new JsonObject());
        CraftyCollector.scanCraftyAudit(staging, 0, cfg);
        return staging;
    }

    private static int count(JsonObject staging, String key) {
        return staging.getAsJsonObject("optional").getAsJsonObject("panel_command_counts").get(key).getAsInt();
    }

    @Test
    void craftyCountsThisServer() {
        JsonObject staging = scan(ReportConfig.builder().craftyApp(FIX.toString()).craftyServerUuid(OURS).build());
        assertEquals(1, count(staging, "kill"), "the other server's kill is not ours");
        assertEquals(1, count(staging, "start"));
        assertEquals(0, count(staging, "restart"), "the other server's restart is not ours");
    }

    @Test
    void serverFolderNamedByUuidIsEnoughToFilter() {
        // Crafty keeps each server in servers/<uuid>; no explicit setting needed.
        Path serverDir = Path.of("crafty", "servers", OURS);
        JsonObject staging = scan(ReportConfig.builder().craftyApp(FIX.toString())
                .serverDir(serverDir.toString()).build());
        assertEquals(1, count(staging, "kill"));
    }

    @Test
    void rowWithNoServerIdIsKept() {
        JsonObject staging = scan(ReportConfig.builder().craftyApp(FIX.toString()).craftyServerUuid(OURS).build());
        assertEquals(1, count(staging, "stop"), "a row that names no server cannot be proven to be another server's");
    }

    @Test
    void otherServersCommandsStayOutOfTheCommandList() {
        JsonObject staging = scan(ReportConfig.builder().craftyApp(FIX.toString()).craftyServerUuid(OURS).build());
        String all = staging.getAsJsonObject("optional").getAsJsonArray("crafty_commands").toString();
        assertFalse(all.contains("Other Pack"), all);
        assertFalse(staging.get("events").toString().contains("Other Pack"));
    }

    @Test
    void noServerIdKnownCountsEverything() {
        JsonObject staging = scan(ReportConfig.builder().craftyApp(FIX.toString()).build());
        assertEquals(2, count(staging, "kill"), "with no id to filter by, nothing can be told apart");
    }
}
