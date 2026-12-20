package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.PerformanceRollupWriter;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportFromStoresTest {

    private static final String OPS = """
            {
              "schema_version": 3,
              "activity": { "events": [] },
              "issues_live": [],
              "server": { "loader": "neoforge", "note": "peer 203.0.113.9" },
              "crashes": { "entries": [], "unreviewed": 0 }
            }
            """;

    @TempDir
    Path temp;

    private static JsonObject row(String marker) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", Instant.now().toString());
        r.addProperty("tps_avg", 19.9);
        r.addProperty("marker", marker);
        return r;
    }

    private Path fileServer(String name) throws IOException {
        Path server = temp.resolve(name);
        Path wt = server.resolve("watchtower");
        Files.createDirectories(wt);
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs/latest.log"), "ok\n", StandardCharsets.UTF_8);
        Files.writeString(wt.resolve("ops-cache.json"), OPS, StandardCharsets.UTF_8);
        PerformanceRollupWriter.writeFile(wt.resolve("performance-rollups.json"), 90, List.of(row("flushed")));
        return server;
    }

    private SupportSources memorySources(String... markers) throws IOException {
        InMemoryMetricsStore metrics = new InMemoryMetricsStore();
        metrics.configureRollups(null, 90, true);
        for (String m : markers) {
            metrics.appendRollup(row(m));
        }
        return new SupportSources(
                InMemoryOpsStore.seeded(JsonParser.parseString(OPS).getAsJsonObject(), null),
                metrics,
                new InMemoryStateStore(),
                new InMemorySnapshotStore(),
                () -> null,
                new InMemoryReportStore(),
                "memory");
    }

    private SupportComposer.ComposeResult compose(Path out, Path server, SupportSources sources) throws IOException {
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                out, server, sources, "test-host", "neoforge", "none", true, 15));
    }

    private SupportComposer.ComposeResult composeFull(Path out, Path server, SupportSources sources) throws IOException {
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder().liveHistoryMinutes(0).includeSpark(false).includeCrashes(false).build();
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                out, server, sources, "test-host", "neoforge", "none", true, 15, opts, null, null,
                "1.2.0", "1.21.1", null));
    }

    private static List<String> names(Path zip) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            z.stream().map(ZipEntry::getName).forEach(out::add);
        }
        return out;
    }

    private static String entry(Path zip, String name) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            ZipEntry e = z.getEntry(name);
            assertNotNull(e, "missing " + name);
            return new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static TreeSet<String> stable(List<String> names) {
        TreeSet<String> out = new TreeSet<>();
        for (String n : names) {
            out.add(n.replaceAll("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}_\\d{3}", "TS"));
        }
        return out;
    }

    private static List<String> listing(Path dir) throws IOException {
        try (var s = Files.list(dir)) {
            return new ArrayList<>(s.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void sameEntryNamesForFileAndMemorySources() throws Exception {
        Path fileServer = fileServer("files");
        Path memServer = fileServer("mem");

        SupportComposer.ComposeResult a = compose(
                fileServer.resolve("watchtower"), fileServer, SupportSources.forServer(fileServer, "files"));
        SupportComposer.ComposeResult b = compose(
                memServer.resolve("watchtower"), memServer, memorySources("flushed"));

        // The facts and brief names carry the compose timestamp, so compare them with it removed.
        assertEquals(stable(names(a.zipPath())), stable(names(b.zipPath())));
    }

    @Test
    void writesNothingIntoWatchtowerDir() throws Exception {
        Path server = fileServer("quiet");
        Path wt = server.resolve("watchtower");
        List<String> before = listing(wt);

        SupportComposer.ComposeResult result = compose(wt, server, memorySources("a"));

        List<String> after = listing(wt);
        after.removeAll(before);
        assertEquals(List.of(result.zipPath().getFileName().toString()), after);
    }

    @Test
    void redactionIdenticalAcrossSources() throws Exception {
        Path fileServer = fileServer("redact-files");
        Path memServer = fileServer("redact-mem");
        SupportComposer.ComposeResult a = compose(fileServer.resolve("watchtower"), fileServer,
                SupportSources.forServer(fileServer, "files"));
        SupportComposer.ComposeResult b = compose(
                memServer.resolve("watchtower"), memServer, memorySources("flushed"));

        String opsA = entry(a.zipPath(), "watchtower/ops-cache.json");
        String opsB = entry(b.zipPath(), "watchtower/ops-cache.json");
        assertEquals(opsA, opsB);
        assertFalse(opsA.contains("203.0.113.9"));
    }

    @Test
    void rollupsIncludeUnflushedRow() throws Exception {
        Path server = fileServer("unflushed");
        SupportComposer.ComposeResult result = compose(server.resolve("watchtower"), server,
                memorySources("older", "newest-unflushed-row"));
        String rollups = entry(result.zipPath(), "performance/performance-rollups.json");
        assertTrue(rollups.contains("newest-unflushed-row"));
        assertTrue(rollups.indexOf("older") < rollups.indexOf("newest-unflushed-row"));
    }

    @Test
    void manifestRecordsSource() throws Exception {
        Path server = fileServer("manifest");
        SupportComposer.ComposeResult result = compose(server.resolve("watchtower"), server, memorySources("a"));
        JsonObject manifest = JsonParser.parseString(entry(result.zipPath(), "manifest.json")).getAsJsonObject();
        assertEquals("memory", manifest.get("records_source").getAsString());
    }

    private static String allEntries(Path zip) throws IOException {
        StringBuilder all = new StringBuilder();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            for (var en = z.entries(); en.hasMoreElements();) {
                ZipEntry e = en.nextElement();
                all.append(new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        return all.toString();
    }

    @Test
    void assignmentSecretsInsideOpsStringValuesAreRedacted() throws Exception {
        Path server = fileServer("assign-ops");
        JsonObject ops = JsonParser.parseString(OPS).getAsJsonObject();
        ops.getAsJsonObject("server").addProperty("note", "startup args password=hunter2 done");
        InMemoryMetricsStore metrics = new InMemoryMetricsStore();
        metrics.configureRollups(null, 90, true);
        metrics.appendRollup(row("a"));
        SupportSources sources = new SupportSources(
                InMemoryOpsStore.seeded(ops, null), metrics, new InMemoryStateStore(),
                new InMemorySnapshotStore(), () -> null, new InMemoryReportStore(), "memory");
        SupportComposer.ComposeResult result = composeFull(server.resolve("watchtower"), server, sources);
        assertFalse(allEntries(result.zipPath()).contains("hunter2"));
    }

    @Test
    void assignmentSecretsInsideStateStringValuesAreRedacted() throws Exception {
        Path server = fileServer("assign-state");
        JsonObject state = new JsonObject();
        state.addProperty("last_command", "run token=hunter2 now");
        InMemoryMetricsStore metrics = new InMemoryMetricsStore();
        metrics.configureRollups(null, 90, true);
        metrics.appendRollup(row("a"));
        SupportSources sources = new SupportSources(
                InMemoryOpsStore.seeded(JsonParser.parseString(OPS).getAsJsonObject(), null), metrics,
                InMemoryStateStore.seeded(state), new InMemorySnapshotStore(), () -> null,
                new InMemoryReportStore(), "memory");
        SupportComposer.ComposeResult result = composeFull(server.resolve("watchtower"), server, sources);
        String zip = allEntries(result.zipPath());
        assertTrue(zip.contains("last_command"), "state extra should be present");
        assertFalse(zip.contains("hunter2"));
    }

    private static String packManifestText(SupportComposer.ComposeResult result) throws IOException {
        return entry(result.zipPath(), "manifest.json");
    }

    @Test
    void noLiveHistoryYetLeavesNoCouldNotBeReadNote() throws Exception {
        Path server = fileServer("no-live");
        SupportComposer.ComposeResult result = composeFull(server.resolve("watchtower"), server,
                SupportSources.forServer(server, "files"));
        assertFalse(packManifestText(result).contains("live history could not be read"));
        assertFalse(names(result.zipPath()).contains("performance/live-history-window.json"));
    }

    @Test
    void liveHistoryReadFailureLeavesTheNote() throws Exception {
        Path server = fileServer("live-throws");
        InMemoryMetricsStore metrics = new InMemoryMetricsStore();
        metrics.configureRollups(null, 90, true);
        metrics.appendRollup(row("a"));
        SupportSources sources = new SupportSources(
                InMemoryOpsStore.seeded(JsonParser.parseString(OPS).getAsJsonObject(), null), metrics,
                new InMemoryStateStore(), new InMemorySnapshotStore(),
                () -> {
                    throw new IllegalStateException("disk gone");
                },
                new InMemoryReportStore(), "memory");
        SupportComposer.ComposeResult result = composeFull(server.resolve("watchtower"), server, sources);
        assertTrue(packManifestText(result).contains("live history could not be read"));
    }

    @Test
    void catalogSizesMatchWhatThePackContains() throws Exception {
        Path server = fileServer("catalog-sizes");
        JsonObject state = new JsonObject();
        state.addProperty("last_command", "run token=hunter2 now");
        state.addProperty("password", "secret-pw");
        state.addProperty("note", "a <b> & c");
        JsonObject ops = JsonParser.parseString(OPS).getAsJsonObject();
        ops.getAsJsonObject("server").addProperty("note", "startup args password=hunter2 done");
        InMemoryMetricsStore metrics = new InMemoryMetricsStore();
        metrics.configureRollups(null, 90, true);
        metrics.appendRollup(row("a"));
        SupportSources sources = new SupportSources(
                InMemoryOpsStore.seeded(ops, null), metrics, InMemoryStateStore.seeded(state),
                InMemorySnapshotStore.seeded(java.util.Map.of("snapshot", "{\"a\": 1,\n  \"ip\": \"203.0.113.9\"}"),
                        java.util.Map.of()),
                () -> null, new InMemoryReportStore(), "memory");

        SupportComposer.ComposeResult result = composeFull(server.resolve("watchtower"), server, sources);
        JsonObject stores = SupportBundleCatalog.build(
                new SupportBundleCatalog.Request(server, sources, null)).getAsJsonObject("stores");

        java.util.Map<String, String> zipNameByStore = java.util.Map.of(
                "ops_cache", "watchtower/ops-cache.json",
                "performance_rollups", "performance/performance-rollups.json",
                "state", "watchtower/state-safe.json",
                "snapshot", "performance/snapshot.json");
        for (var e : zipNameByStore.entrySet()) {
            long inPack = entry(result.zipPath(), e.getValue()).getBytes(StandardCharsets.UTF_8).length;
            assertEquals(inPack, stores.getAsJsonObject(e.getKey()).get("size").getAsLong(),
                    "catalog size for " + e.getKey() + " should equal the text in " + e.getValue());
        }
    }

    @Test
    void noDataThrows() throws Exception {
        Path server = fileServer("empty");
        SupportSources empty = new SupportSources(
                new InMemoryOpsStore(), new InMemoryMetricsStore(), new InMemoryStateStore(),
                new InMemorySnapshotStore(), () -> null, new InMemoryReportStore(), "memory");
        IOException e = assertThrows(IOException.class, () -> compose(server.resolve("watchtower"), server, empty));
        assertEquals("No ops-cache or performance rollups to compose", e.getMessage());
    }
}
