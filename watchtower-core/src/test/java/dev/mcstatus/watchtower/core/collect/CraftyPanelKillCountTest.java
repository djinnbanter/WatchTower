package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CraftyPanelKillCountTest {

    @TempDir
    Path tmp;

    private int killCount(String logMsg) throws Exception {
        Path logs = Files.createDirectories(tmp.resolve("logs"));
        JsonObject row = new JsonObject();
        row.addProperty("log_msg", logMsg);
        row.addProperty("time", "");
        Files.writeString(logs.resolve("audit.log"), row + "\n");
        JsonObject staging = new JsonObject();
        staging.add("events", new JsonArray());
        staging.add("optional", new JsonObject());
        CraftyCollector.scanCraftyAudit(staging, 0,
                ReportConfig.builder().craftyApp(tmp.toString()).build());
        return staging.getAsJsonObject("optional").getAsJsonObject("panel_command_counts")
                .get("kill").getAsInt();
    }

    @Test
    void killServerCountsOnce() throws Exception {
        assertEquals(1, killCount("User ran kill_server"));
    }

    @Test
    void skillpackCountsNoKill() throws Exception {
        assertEquals(0, killCount("User ran start_server skillpack"));
    }
}
