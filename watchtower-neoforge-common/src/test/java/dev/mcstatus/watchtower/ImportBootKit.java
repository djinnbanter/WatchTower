package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.StorageNotices;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/** Shared set-up for the storage tests that move JSON records into the database and back. */
final class ImportBootKit {

    static final int ISSUES = 4;
    static final int AUDIT_EVENTS = 25;
    static final int INCIDENTS = 3;
    static final int REPORTS = 2;

    private ImportBootKit() {
    }

    static Path nativeDir() {
        return Path.of(System.getProperty("watchtower.test.nativeDir"));
    }

    static SqliteDriverLoader.ResourceSource realSource() throws Exception {
        byte[] jar = SqliteJarBytes.get();
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(jar)) {
            hex.append(String.format("%02x", b));
        }
        byte[] props = ("version=3.46.1.3\nsha256=" + hex + "\n").getBytes(StandardCharsets.UTF_8);
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(jar);
            }
            if (SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(props);
            }
            return null;
        };
    }

    static void conf(Path server, String text) throws IOException {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, text, StandardCharsets.UTF_8);
    }

    static Map<String, String> readConf(Path server) throws IOException {
        return WatchtowerConf.read(WatchtowerPaths.confPath(server)).present();
    }

    /** Forgets every binding and notice a test made. */
    static void reset(Path server) {
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        OpsStores.unbindServer(server);
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
        WatchtowerStorage.resetHealthForTest();
        WatchtowerStorage.engineOpenForTest = null;
        WatchtowerStorage.freeBytesForTest = null;
        WatchtowerStorage.importStopForTest = null;
        StorageNotices.clear();
    }

    /** Writes the JSON records of a small, real-looking server: four issues, 25 audit rows, three incidents, two reports. */
    static void writeJsonRecords(Path server) throws IOException {
        Path wt = Files.createDirectories(WatchtowerFiles.root(server));

        JsonObject ops = new JsonObject();
        ops.addProperty("schema_version", 3);
        ops.addProperty("updated_at", "2026-10-24T09:00:00Z");
        ops.addProperty("ops_cache_seq", 7);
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

        JsonObject state = new JsonObject();
        state.addProperty("ops_cache_seq", 7);
        state.addProperty("report_sequence", 12);
        Files.writeString(wt.resolve(WatchtowerFiles.STATE_FILENAME), state.toString(), StandardCharsets.UTF_8);

        Gson gson = new Gson();
        StringBuilder audit = new StringBuilder();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        for (int i = 0; i < AUDIT_EVENTS; i++) {
            String at = now.minus(AUDIT_EVENTS - i, ChronoUnit.MINUTES).toString();
            audit.append(gson.toJson(new AuditEvent(at, "login", "wtadmin", "u1", "admin", null, "from test",
                    "127.0.0.1", AuditEvent.OK))).append('\n');
        }
        Files.writeString(wt.resolve(WatchtowerFiles.AUDIT_LOG_FILENAME), audit.toString(), StandardCharsets.UTF_8);

        Path incidents = Files.createDirectories(wt.resolve(WatchtowerFiles.INCIDENTS_DIR));
        for (String id : List.of("2026-10-22-a001", "2026-10-23-b002", "2026-10-24-c003")) {
            JsonObject incident = new JsonObject();
            incident.addProperty("id", id);
            incident.addProperty("pinned_at", id.substring(0, 10) + "T08:00:00Z");
            incident.addProperty("source", "auto");
            incident.addProperty("trigger", "low_tps");
            incident.addProperty("severity", "warning");
            incident.addProperty("note", "Fixture incident " + id);
            Files.writeString(incidents.resolve(id + ".json"), incident.toString(), StandardCharsets.UTF_8);
        }

        for (String id : List.of("2026-10-23-0800", "2026-10-24-0800")) {
            JsonObject facts = new JsonObject();
            facts.addProperty("schema", 1);
            facts.addProperty("generated_at", id);
            Files.writeString(wt.resolve(ReportNames.factsName(id)), facts.toString(), StandardCharsets.UTF_8);
            Files.writeString(wt.resolve(ReportNames.briefName(id)), "Brief for " + id, StandardCharsets.UTF_8);
        }
    }

    static int issueCount(Path server) throws IOException {
        var doc = WatchtowerStorage.handle(server).ops().readDocument();
        return doc.has("issues_live") ? doc.getAsJsonArray("issues_live").size() : 0;
    }
}
