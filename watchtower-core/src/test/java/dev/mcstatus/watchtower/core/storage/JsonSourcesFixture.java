package dev.mcstatus.watchtower.core.storage;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.LiveSeriesCodes;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Writes all eight JSON sources with known contents, and opens a bare version 2 database for the import. */
final class JsonSourcesFixture {

    record Expected(Map<Source, Long> counts, Map<Source, String> first, Map<Source, String> last) {
    }

    /** Series the fixture fills, with the number of main-file points each gets. */
    static final int MAIN_POINTS = 120;
    static final int STEP_SEC = 10;
    static final String DUPLICATE_MINUTE_TPS = "7.77";

    private JsonSourcesFixture() {
    }

    /** A bare database with the production schema and pragmas, no writer. Skips the test without the driver. */
    static Connection openDatabase(Path dbFile) throws Exception {
        Driver driver = null;
        try {
            driver = SqliteTestSupport.loadRealDriver();
        } catch (Exception | LinkageError e) {
            Assumptions.abort("SQLite driver not available: " + e);
        }
        Connection c = SqliteTestSupport.openFile(dbFile);
        SqlitePragmas.apply(c, SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB, SqlitePragmas.DEFAULT);
        SqliteSchema.createVersion1(c);
        SqliteMigrations.upgrade(c, 1, SqliteMigrations.STEPS);
        return c;
    }

    static long count(Connection c, String sql) throws java.sql.SQLException {
        try (java.sql.Statement st = c.createStatement(); java.sql.ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static Expected write(Path serverDir) throws IOException {
        Path wt = Files.createDirectories(WatchtowerFiles.root(serverDir));
        Map<Source, Long> counts = new EnumMap<>(Source.class);
        Map<Source, String> first = new EnumMap<>(Source.class);
        Map<Source, String> last = new EnumMap<>(Source.class);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        // live: a main file plus a tail. mspt gets a tail point older than its last main point.
        long base = now.getEpochSecond() - 3 * 3600L;
        long lastMain = base + (long) (MAIN_POINTS - 1) * STEP_SEC;
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String name : LiveSeriesCodes.NAMES) {
            series.put(name, new ArrayList<>());
        }
        for (String name : List.of("tps", "mspt", "players")) {
            for (int i = 0; i < MAIN_POINTS; i++) {
                series.get(name).add(new LiveSeriesRetention.Point(base + (long) i * STEP_SEC, 10.0 + i % 7));
            }
        }
        JsonObject latest = new JsonObject();
        latest.addProperty("tps", 20.0);
        LiveHistoryStore.writeSnapshot(wt.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME),
                new LiveHistoryStore.FlushSnapshot(1, STEP_SEC, 2160, latest, series));
        StringBuilder tail = new StringBuilder();
        for (int i = 1; i <= 5; i++) {
            tail.append("{\"s\":\"tps\",\"t\":").append(lastMain + (long) i * STEP_SEC).append(",\"v\":19.5}\n");
        }
        tail.append("{\"s\":\"mspt\",\"t\":").append(lastMain - 100).append(",\"v\":99.0}\n");
        Files.writeString(wt.resolve(WatchtowerFiles.LIVE_HISTORY_TAIL_FILENAME), tail.toString(),
                StandardCharsets.UTF_8);
        counts.put(Source.LIVE, (long) (MAIN_POINTS + 5 + MAIN_POINTS + MAIN_POINTS));
        first.put(Source.LIVE, Long.toString(base));
        last.put(Source.LIVE, Long.toString(lastMain + 5L * STEP_SEC));

        // rollups: 60 minutes, then a second row for minute 10 with a different tps_avg.
        Instant rollupStart = Instant.parse("2026-10-24T09:00:00Z");
        JsonArray rows = new JsonArray();
        for (int i = 0; i < 60; i++) {
            rows.add(rollupRow(rollupStart.plus(i, ChronoUnit.MINUTES), 19.0 + (i % 10) / 10.0));
        }
        JsonObject dup = rollupRow(rollupStart.plus(9, ChronoUnit.MINUTES), Double.parseDouble(DUPLICATE_MINUTE_TPS));
        rows.add(dup);
        JsonObject rollups = new JsonObject();
        rollups.addProperty("schema", 1);
        rollups.addProperty("interval_sec", 60);
        rollups.addProperty("retention_days", 90);
        rollups.add("rows", rows);
        Files.writeString(wt.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME), rollups.toString(),
                StandardCharsets.UTF_8);
        counts.put(Source.ROLLUPS, 60L);
        first.put(Source.ROLLUPS, rollupStart.toString());
        last.put(Source.ROLLUPS, rollupStart.plus(59, ChronoUnit.MINUTES).toString());

        // ops: the shape of samples/fixtures/ops-cache/weekly-digest-positive.json
        JsonObject ops = new JsonObject();
        ops.addProperty("schema_version", 3);
        ops.addProperty("updated_at", "2026-10-24T09:00:00Z");
        ops.addProperty("ops_cache_seq", 7);
        JsonObject crashes = new JsonObject();
        crashes.addProperty("scanned_at", "2026-10-24T09:00:00Z");
        crashes.addProperty("count", 2);
        ops.add("crashes", crashes);
        JsonObject brief = new JsonObject();
        brief.addProperty("headline", "Two crashes since yesterday");
        ops.add("brief", brief);
        JsonObject digest = new JsonObject();
        digest.addProperty("week", "2026-W43");
        ops.add("facts_digest", digest);
        JsonArray issues = new JsonArray();
        for (String key : List.of("CANT_KEEP_UP", "LOW_DISK", "MOD_DRIFT", "OLD_CRASH")) {
            JsonObject issue = new JsonObject();
            issue.addProperty("id", key);
            issue.addProperty("key", key);
            issue.addProperty("severity", "warning");
            issue.addProperty("status", "open");
            issues.add(issue);
        }
        ops.add("issues_live", issues);
        Files.writeString(wt.resolve(WatchtowerFiles.OPS_CACHE_FILENAME), ops.toString(), StandardCharsets.UTF_8);
        counts.put(Source.OPS, 4L);

        // state: six top-level keys, one of them the ops-cache counter
        JsonObject state = new JsonObject();
        state.addProperty("ops_cache_seq", 7);
        state.addProperty("last_lag_incident_at", 1_790_000_000L);
        JsonObject ack = new JsonObject();
        ack.addProperty("CANT_KEEP_UP", "2026-10-23T10:00:00Z");
        state.add("issue_ack", ack);
        JsonObject baseline = new JsonObject();
        baseline.addProperty("disk_free_gb", 364.4);
        state.add("disk_baseline", baseline);
        JsonArray mods = new JsonArray();
        mods.add("create-0.5.1");
        state.add("last_mods_snapshot", mods);
        state.addProperty("report_sequence", 12);
        Files.writeString(wt.resolve(WatchtowerFiles.STATE_FILENAME), state.toString(), StandardCharsets.UTF_8);
        counts.put(Source.STATE, 6L);

        // audit: 25 events, one per minute, oldest first in the file
        Gson gson = new Gson();
        StringBuilder audit = new StringBuilder();
        String firstAt = null;
        String lastAt = null;
        for (int i = 0; i < 25; i++) {
            String at = now.minus(25 - i, ChronoUnit.MINUTES).toString();
            firstAt = firstAt == null ? at : firstAt;
            lastAt = at;
            audit.append(gson.toJson(new AuditEvent(at, "login", "wtadmin", "u1", "admin", null, "from test",
                    "127.0.0.1", AuditEvent.OK))).append('\n');
        }
        Files.writeString(wt.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME), audit.toString(), StandardCharsets.UTF_8);
        counts.put(Source.AUDIT, 25L);
        first.put(Source.AUDIT, firstAt);
        last.put(Source.AUDIT, lastAt);

        // incidents: three files named after their ids
        Path incidents = Files.createDirectories(wt.resolve(WatchtowerFiles.INCIDENTS_DIR));
        List<String> incidentIds = List.of("2026-10-22-a001", "2026-10-23-b002", "2026-10-24-c003");
        for (String id : incidentIds) {
            JsonObject incident = new JsonObject();
            incident.addProperty("id", id);
            incident.addProperty("pinned_at", id.substring(0, 10) + "T08:00:00Z");
            incident.addProperty("source", "auto");
            incident.addProperty("trigger", "low_tps");
            incident.addProperty("severity", "warning");
            incident.addProperty("note", "Fixture incident " + id);
            Files.writeString(incidents.resolve(id + ".json"), incident.toString(), StandardCharsets.UTF_8);
        }
        counts.put(Source.INCIDENTS, 3L);
        first.put(Source.INCIDENTS, incidentIds.get(0));
        last.put(Source.INCIDENTS, incidentIds.get(2));

        // reports: two facts files, each with a brief
        List<String> reportIds = List.of("2026-10-23-0800", "2026-10-24-0800");
        for (String id : reportIds) {
            JsonObject facts = new JsonObject();
            facts.addProperty("schema", 1);
            facts.addProperty("generated_at", id);
            Files.writeString(wt.resolve(ReportNames.factsName(id)), facts.toString(), StandardCharsets.UTF_8);
            Files.writeString(wt.resolve(ReportNames.briefName(id)), "Brief for " + id, StandardCharsets.UTF_8);
        }
        counts.put(Source.REPORTS, 2L);
        first.put(Source.REPORTS, reportIds.get(0));
        last.put(Source.REPORTS, reportIds.get(1));

        // snapshots
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("polled_at", now.minusSeconds(30).toString());
        snapshot.addProperty("tps", 20.0);
        Files.writeString(wt.resolve(WatchtowerFiles.SNAPSHOT_FILENAME), snapshot.toString(), StandardCharsets.UTF_8);
        JsonObject platform = new JsonObject();
        platform.addProperty("os", "Windows 11");
        Files.writeString(wt.resolve(WatchtowerFiles.PLATFORM_FILENAME), platform.toString(), StandardCharsets.UTF_8);
        counts.put(Source.SNAPSHOTS, 2L);
        first.put(Source.SNAPSHOTS, "platform");
        last.put(Source.SNAPSHOTS, "snapshot");

        return new Expected(counts, first, last);
    }

    private static JsonObject rollupRow(Instant minute, double tpsAvg) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", minute.toString());
        row.addProperty("tps_avg", tpsAvg);
        row.addProperty("mspt_avg", 31.5);
        row.addProperty("players_max", 4);
        row.addProperty("world_save_pulse", false);
        row.addProperty("low_tps_flag", false);
        return row;
    }

    /** Replaces the source with text that is not JSON. For the incidents folder, adds one broken file. */
    static void writeBroken(Path serverDir, Source s) throws IOException {
        Path wt = WatchtowerFiles.root(serverDir);
        String broken = "{ not json";
        switch (s) {
            case LIVE -> Files.writeString(wt.resolve(WatchtowerFiles.LIVE_HISTORY_FILENAME), broken);
            case ROLLUPS -> Files.writeString(wt.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME), broken);
            case OPS -> Files.writeString(wt.resolve(WatchtowerFiles.OPS_CACHE_FILENAME), broken);
            case STATE -> Files.writeString(wt.resolve(WatchtowerFiles.STATE_FILENAME), broken);
            case AUDIT -> Files.writeString(wt.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME), broken + "\n");
            case INCIDENTS -> Files.writeString(
                    Files.createDirectories(wt.resolve(WatchtowerFiles.INCIDENTS_DIR)).resolve("2026-09-30-a1b2.json"),
                    broken);
            case REPORTS -> Files.writeString(wt.resolve(ReportNames.factsName("2026-10-24-0800")), broken);
            case SNAPSHOTS -> Files.writeString(wt.resolve(WatchtowerFiles.SNAPSHOT_FILENAME), broken);
        }
    }
}
