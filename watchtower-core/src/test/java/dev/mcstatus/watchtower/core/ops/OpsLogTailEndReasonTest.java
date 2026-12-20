package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The live tail puts the reason on the leave event, so the ledger can keep it. */
class OpsLogTailEndReasonTest {

    @TempDir
    Path server;

    @Test
    void leaveEventsCarryTheReasonTheLostConnectionLineGave() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        Path fixture = Path.of("").toAbsolutePath();
        for (String up : new String[] {"", "..", "../.."}) {
            Path p = fixture.resolve(up).resolve("samples/fixtures/player-end-reasons/logs/latest.log").normalize();
            if (Files.isRegularFile(p)) {
                Files.copy(p, logs.resolve("latest.log"));
                break;
            }
        }
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(server.toString(), 200, 0);
        Map<String, String> reasons = new LinkedHashMap<>();
        for (JsonObject ev : scan.activityEvents()) {
            if ("player_leave".equals(ev.get("type").getAsString())) {
                reasons.put(ev.get("detail").getAsString(),
                        ev.has("end_reason") ? ev.get("end_reason").getAsString() : "none");
            }
        }
        assertEquals("left", reasons.get("Alice"));
        assertEquals("timed_out", reasons.get("Bob"));
        assertEquals("kicked", reasons.get("Carol"));
        assertEquals("none", reasons.get("Erin"), "no lost connection line, so no reason is invented");
    }
}
