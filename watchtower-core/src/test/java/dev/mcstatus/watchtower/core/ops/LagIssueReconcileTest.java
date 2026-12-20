package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Only the live lag detector writes lag_issues. A report used to rebuild the entries from the incident
 * files. These tests held that rebuild to account (a resolved entry stays resolved, the streak seconds stay). Now a
 * report must leave the block exactly as the live path wrote it, and add none when there is none.
 */
class LagIssueReconcileTest {

    @TempDir
    Path dir;

    @Test
    void reportLeavesAResolvedLagIssueAndTheStreakAsTheyWere() throws Exception {
        Path serverDir = serverWithIncident("2026-10-13T10-20-00Z");
        JsonObject resolved = new JsonObject();
        resolved.addProperty("id", "LAG-2026-10-13T10-00-00Z");
        resolved.addProperty("incident_id", "2026-10-13T10-00-00Z");
        resolved.addProperty("resolved", true);
        resolved.addProperty("resolved_at_epoch", 1791900000L);
        JsonArray entries = new JsonArray();
        entries.add(resolved);
        JsonObject lag = new JsonObject();
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, entries);
        lag.addProperty(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS, 42);
        JsonOpsStore store = new JsonOpsStore(dir.resolve("ops-cache.json"), dir.resolve("state.json"));
        StatusStamp.save(store, save -> save.document().add(OpsCacheSchema.LAG_ISSUES, lag.deepCopy()));

        JsonObject after = OpsCacheWriter.reconcileFromFacts(store, dir.resolve("state.json"),
                dir.resolve("no-rollups.json"), facts(serverDir), 72);

        assertEquals(lag, after.getAsJsonObject(OpsCacheSchema.LAG_ISSUES),
                "a report must not rebuild, reopen or add to the live lag issues");
    }

    @Test
    void reportAddsNoLagIssuesWhenThereWereNone() throws Exception {
        Path serverDir = serverWithIncident("2026-10-13T10-20-00Z");
        JsonOpsStore store = new JsonOpsStore(dir.resolve("ops-cache.json"), dir.resolve("state.json"));

        JsonObject after = OpsCacheWriter.reconcileFromFacts(store, dir.resolve("state.json"),
                dir.resolve("no-rollups.json"), facts(serverDir), 72);

        assertFalse(after.has(OpsCacheSchema.LAG_ISSUES), "an incident file alone must not raise a live lag issue");
    }

    private static JsonObject facts(Path serverDir) {
        JsonObject f = JsonParser.parseString("{\"issues\":[]}").getAsJsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        f.add("meta", meta);
        return f;
    }

    private Path serverWithIncident(String id) throws Exception {
        Path serverDir = Files.createDirectories(dir.resolve("server"));
        ZonedDateTime pinned = ZonedDateTime.now(ZoneId.systemDefault()).minusMinutes(10);
        JsonObject incident = new JsonObject();
        incident.addProperty("id", id);
        incident.addProperty("pinned_at", pinned.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        incident.addProperty("source", "auto");
        incident.addProperty("trigger", "auto_mspt");
        incident.addProperty("severity", "warning");
        incident.addProperty("tps", 12.5);
        incident.addProperty("mspt", 80.0);
        incident.addProperty("players_online", 0);
        incident.add("players", new JsonArray());
        incident.add("context", new JsonObject());
        incident.addProperty("narrative", "MSPT hit 80ms with TPS 12.5.");
        incident.add("findings", new JsonArray());
        IncidentWriter.write(WatchtowerFiles.incidentsDir(serverDir), incident, 50);
        return serverDir;
    }
}
