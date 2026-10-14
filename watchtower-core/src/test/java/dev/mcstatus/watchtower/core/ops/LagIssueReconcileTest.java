package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A report rebuilds lag issue entries from the incident files. It must not undo a resolution.
 */
class LagIssueReconcileTest {

    @TempDir
    Path serverDir;

    @Test
    void reportReconcileKeepsAResolvedLagIssueResolved() throws Exception {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        String resolvedId = writeIncident("2026-10-13T10-00-00Z", now.minusMinutes(30));
        String openId = writeIncident("2026-10-13T10-20-00Z", now.minusMinutes(10));

        JsonObject resolved = new JsonObject();
        resolved.addProperty("id", "LAG-" + resolvedId);
        resolved.addProperty("incident_id", resolvedId);
        resolved.addProperty("time", now.minusMinutes(30).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        resolved.addProperty("resolved", true);
        resolved.addProperty("resolved_at_epoch", 1791900000L);
        JsonArray entries = new JsonArray();
        entries.add(resolved);
        JsonObject lag = new JsonObject();
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, entries);
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);

        OpsCacheWriter.reconcileLagIssues(serverDir, Instant.now().getEpochSecond() - 86400, cache, now);

        JsonObject afterResolved = entry(cache, resolvedId);
        assertTrue(afterResolved.get("resolved").getAsBoolean(),
                "a report must not re-open a lag issue that was already resolved");
        assertEquals(1791900000L, afterResolved.get("resolved_at_epoch").getAsLong());
        assertFalse(entry(cache, openId).get("resolved").getAsBoolean(),
                "an incident the cache had not seen starts unresolved");
    }

    private String writeIncident(String id, ZonedDateTime pinnedAt) throws Exception {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", id);
        incident.addProperty("pinned_at", pinnedAt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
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
        return id;
    }

    private static JsonObject entry(JsonObject cache, String incidentId) {
        for (var el : cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES)
                .getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES)) {
            JsonObject e = el.getAsJsonObject();
            if (incidentId.equals(e.has("incident_id") ? e.get("incident_id").getAsString() : null)) {
                return e;
            }
        }
        throw new AssertionError("no lag issue entry for " + incidentId);
    }
}
