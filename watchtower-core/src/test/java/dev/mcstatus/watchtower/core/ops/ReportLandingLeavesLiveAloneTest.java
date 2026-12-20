package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Ruling: a health report never feeds the live Issues list or anything a live reader uses. A report that
 * lands on a cache with an empty issues_live leaves it empty, and writes no report_reconcile_at, report_health or
 * lag_issues block, and none of its mod error rows reach the live ones. Historical report rows count too. Found on the VM boots (g13r5, item 4). Both engines.
 */
class ReportLandingLeavesLiveAloneTest {

    @TempDir
    Path dir;

    private SqliteWriter writer;

    @AfterEach
    void close() throws Exception {
        if (writer != null) {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private JsonObject facts(Path serverDir) {
        JsonObject f = JsonParser.parseString("{\"health\":{\"status\":\"critical\"},\"issues\":["
                + "{\"id\":\"issue.lag.mspt-now\",\"severity\":\"warning\",\"message\":\"MSPT is high.\"},"
                + "{\"id\":\"issue.lag.tps-low\",\"severity\":\"warning\",\"message\":\"TPS is low.\"},"
                + "{\"id\":\"issue.backup.not-found\",\"severity\":\"warning\",\"message\":\"No backup found.\"},"
                + "{\"id\":\"issue.server.abnormal-stop\",\"severity\":\"warning\",\"message\":\"The last stop was not clean.\",\"historical\":true},"
                + "{\"id\":\"issue.crash.report-waiting\",\"severity\":\"critical\",\"message\":\"A crash report is waiting.\",\"historical\":true}],"
                + "\"optional\":{\"mod_log_errors\":[{\"mod_id\":\"examplemod\",\"total\":4,\"top_category\":\"logger_error\"}]}}")
                .getAsJsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        f.add("meta", meta);
        return f;
    }

    private Path serverWithALagIncident() throws Exception {
        Path serverDir = Files.createDirectories(dir.resolve("server"));
        ZonedDateTime pinned = ZonedDateTime.now(ZoneId.systemDefault()).minusMinutes(10);
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-10-13T10-20-00Z");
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

    private void assertLiveUntouched(OpsStore store, Path state, String engine) throws Exception {
        // A live scan has run: issues_live is present and empty, with its own stamp.
        String liveStamp = "2026-11-22T04:23:06.780+00:00";
        StatusStamp.save(store, save -> {
            save.document().add(IssuesLiveSchema.ISSUES_LIVE, new JsonArray());
            save.document().addProperty(IssuesLiveSchema.ISSUES_LIVE_UPDATED_AT, liveStamp);
        });
        Path serverDir = serverWithALagIncident();

        JsonObject after = OpsCacheWriter.reconcileFromFacts(store, state, dir.resolve("no-rollups.json"),
                facts(serverDir), 72);

        assertEquals(0, IssuesLiveStore.readAll(after).size(), engine + ": the report opened live issues");
        assertEquals(liveStamp, after.get(IssuesLiveSchema.ISSUES_LIVE_UPDATED_AT).getAsString(),
                engine + ": the report moved the live issues stamp");
        assertFalse(after.has("report_reconcile_at"), engine + ": report_reconcile_at written");
        assertFalse(after.has("report_health"), engine + ": report_health written");
        assertFalse(after.has(OpsCacheSchema.LAG_ISSUES), engine + ": the report built lag_issues");
        JsonObject stored = store.readDocument();
        assertEquals(0, IssuesLiveStore.readAll(stored).size(), engine + ": stored issues_live not empty");
        assertFalse(stored.has(OpsCacheSchema.LAG_ISSUES), engine + ": stored lag_issues");
        assertFalse(after.has(OpsCacheSchema.MOD_LOG_ERRORS), engine + ": the report wrote mod_log_errors");
        assertFalse(after.has(OpsCacheSchema.MOD_ISSUES), engine + ": the report wrote mod_issues");
    }

    @Test
    void jsonEngineKeepsIssuesLiveEmpty() throws Exception {
        Path state = dir.resolve("state.json");
        assertLiveUntouched(new JsonOpsStore(dir.resolve("ops-cache.json"), state), state, "json");
    }

    @Test
    void sqliteEngineKeepsIssuesLiveEmpty() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        Path state = dir.resolve("state.json");
        assertLiveUntouched(SqliteOpsStore.open(writer, state), state, "sqlite");
    }
}
