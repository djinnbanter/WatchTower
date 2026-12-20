package dev.mcstatus.watchtower.core.report;


import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.SqliteSnapshotStore;
import dev.mcstatus.watchtower.core.live.PerformanceRollupWriter;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rev 3 section 15: a Support pack built from the database equals the pack built from JSON files. */
class SqliteSupportExportTest {

    private static final String COMPOSE_STAMP = "\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}_\\d{3}";
    /** Stamps that differ per compose, plus live host readings (Linux reads /proc, so they move between two composes). */
    private static final String VOLATILE_LINE =
            "(?m)^.*\"(generated_at|created_at|composed_at|evaluated_at|generated|records_source"
                    + "|computed_at|uptime_seconds|load_1m_per_core|host_cpu_pct_now|host_cpu_pct_avg|java_cpu_pct_of_machine"
                    + "|mem_available_gb|swap_used_mb|java_rss_gb|java_uptime_sec|java_cpu_pct_avg"
                    + "|java_cpu_cores_equiv|mem_used_gb|disk_free_gb)\".*$";

    private static final String LOAD_AVG_ARRAY = "(?s)\"load_avg\": \\[.*?\\]";

    /** The same live host readings as they print in the plain-text brief. */
    private static final String VOLATILE_TEXT_LINE =
            "(?m)^.*(Machine uptime|RAM available|Load \\(queue depth|Swap used|Host utilization).*$";

    private static final String OPS = """
            {
              "schema_version": 3,
              "activity": { "events": [] },
              "issues_live": [],
              "server": { "loader": "neoforge", "note": "peer 203.0.113.9 password=hunter2" },
              "crashes": { "entries": [], "unreviewed": 0 }
            }
            """;

    @TempDir
    Path temp;

    private static JsonObject row(String ts, String marker) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts);
        r.addProperty("tps_avg", 19.9);
        r.addProperty("marker", marker);
        return r;
    }

    private Path fileServer(String name, List<JsonObject> rows) throws IOException {
        Path server = emptyServer(name);
        Path wt = server.resolve("watchtower");
        Files.writeString(wt.resolve("ops-cache.json"), OPS, StandardCharsets.UTF_8);
        PerformanceRollupWriter.writeFile(wt.resolve("performance-rollups.json"), 90, rows);
        return server;
    }

    private Path emptyServer(String name) throws IOException {
        Path server = temp.resolve(name);
        Files.createDirectories(server.resolve("watchtower"));
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs/latest.log"), "ok\n", StandardCharsets.UTF_8);
        return server;
    }

    private SupportComposer.ComposeResult compose(Path server, SupportSources sources) throws IOException {
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder().liveHistoryMinutes(0).includeSpark(false).includeCrashes(false).build();
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                server.resolve("watchtower"), server, sources, "test-host", "neoforge", "none", true, 15,
                opts, null, null, "1.2.0", "1.21.1", null));
    }

    /** The server path as a support pack shows it: the user folder name becomes [USER] (R66 Task 5). */
    private static String userFolderHidden(String path) {
        return path.replaceFirst("(?i)^([A-Za-z]:[\\\\/]Users[\\\\/])[^\\\\/]+", "$1[USER]")
                .replaceFirst("^(/(?:home|Users)/)[^/]+", "$1[USER]");
    }

    /** Entry text keyed by name, with compose timestamps, the server path and the records source label taken out. */
    private static Map<String, String> normalized(Path zip, Path server) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            for (var en = z.entries(); en.hasMoreElements();) {
                ZipEntry e = en.nextElement();
                String hidden = userFolderHidden(server.toString());
                String text = new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)
                        .replace(server.toString().replace("\\", "\\\\"), "SERVER")
                        .replace(server.toString(), "SERVER")
                        .replace(hidden.replace("\\", "\\\\"), "SERVER")
                        .replace(hidden, "SERVER")
                        .replaceAll("Generated: [0-9: -]+", "Generated: NOW")
                        .replaceAll(COMPOSE_STAMP, "TS")
                        .replaceAll(LOAD_AVG_ARRAY, "\"load_avg\": VOLATILE")
                        .replaceAll(VOLATILE_LINE, "VOLATILE-LINE")
                        .replaceAll(VOLATILE_TEXT_LINE, "VOLATILE-TEXT-LINE");
                out.put(e.getName().replaceAll(COMPOSE_STAMP, "TS"), text);
            }
        }
        return out;
    }

    @Test
    void sqlitePackEqualsJsonPackForSameData() throws Exception {
        List<JsonObject> rows = List.of(
                row(Instant.now().minusSeconds(600).toString(), "one"),
                row(Instant.now().minusSeconds(300).toString(), "two"));

        Path jsonServer = fileServer("json", rows);
        SupportComposer.ComposeResult jsonPack = compose(jsonServer, SupportSources.forServer(jsonServer, "files"));

        Path dbServer = emptyServer("db");
        SqliteStoreFixture fixture = SqliteStoreFixture.open(Files.createDirectories(temp.resolve("fixture")));
        try {
            SqliteOpsStore ops = SqliteOpsStore.open(fixture.writer(), null);
            JsonObject seed = JsonParser.parseString(OPS).getAsJsonObject();
            ops.save(change -> {
                for (var e : seed.entrySet()) {
                    change.document().add(e.getKey(), e.getValue());
                }
            });
            SqliteMetricsStore metrics = new SqliteMetricsStore(fixture.writer());
            metrics.configureRollups(dbServer.resolve("watchtower/performance-rollups.json"), 90, true);
            for (JsonObject r : rows) {
                metrics.appendRollup(r.deepCopy());
            }
            StorageTestHooks.flush(fixture.writer());
            SupportSources sources = new SupportSources(
                    ops, metrics, SqliteStateStore.open(fixture.writer()),
                    SqliteSnapshotStore.open(fixture.writer()), () -> null,
                    SqliteReportStore.open(fixture.writer()), "database");

            SupportComposer.ComposeResult dbPack = compose(dbServer, sources);

            Map<String, String> expected = normalized(jsonPack.zipPath(), jsonServer);
            Map<String, String> actual = normalized(dbPack.zipPath(), dbServer);
            assertEquals(expected.keySet(), actual.keySet());
            for (String name : expected.keySet()) {
                assertEquals(expected.get(name), actual.get(name), "entry differs: " + name);
            }
            String all = String.join("\n", actual.values());
            assertTrue(all.contains("two"));
            assertFalse(all.contains("203.0.113.9"));
            assertFalse(all.contains("hunter2"));
        } finally {
            fixture.close();
        }
    }
}
