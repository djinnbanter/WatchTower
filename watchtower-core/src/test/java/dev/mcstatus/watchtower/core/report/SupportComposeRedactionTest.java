package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportComposeRedactionTest {

    @TempDir
    Path temp;

    @Test
    void factsBriefAndOpsCacheShareRedactionAndPopulateSystem() throws Exception {
        Path serverDir = temp.resolve("server");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"),
                "[28Jul2026 14:16:32.036] [main/INFO] hello\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"), """
                {
                  "schema_version": 3,
                  "activity": { "events": [
                    { "time": "2026-07-27T19:21:26.395+01:00", "type": "player_join", "detail": "EXAMPLEPLAYER" },
                    { "time": "2026-07-27T19:21:26.395+01:00", "type": "player_join",
                      "detail": "EXAMPLEPLAYER[/192.168.0.235:64169]" },
                    { "time": "2026-07-27T01:04:27,072", "type": "panel_command",
                      "detail": "restart_server for server X with ID: 0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d" }
                  ] },
                  "disk_jump": { "active": true, "disk_use_pct": 57.0, "disk_free_gb": 364.43 },
                  "player_directory": { "players": [
                    { "name": "Apollo951", "uuid": "44dcbd82531f4ca9b3676c78948c4415", "online": false }
                  ], "online_count": 0, "known_count": 1 },
                  "issues_live": [],
                  "crashes": { "entries": [], "unreviewed": 0 }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower,
                serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host",
                "neoforge",
                "crafty",
                true,
                15,
                SupportComposeOptions.quickDefaults(),
                new SupportEnvironmentBuilder.Context("1.2.0", "1.21.1", "neoforge", null,
                        "test-host", "crafty", true, "Linux", "amd64"),
                null,
                "1.2.0",
                "1.21.1",
                null));

        String factsText = Files.readString(result.factsPath(), StandardCharsets.UTF_8);
        String briefText = Files.readString(result.briefPath(), StandardCharsets.UTF_8);
        assertFalse(factsText.contains("192.168.0.235"));
        assertFalse(factsText.contains("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"));
        assertFalse(briefText.contains("192.168.0.235"));
        assertFalse(briefText.contains("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"));
        assertFalse(factsText.contains("44dcbd82531f4ca9b3676c78948c4415"));
        assertTrue(factsText.contains("44dcbd82..."));

        JsonObject facts = JsonParser.parseString(factsText).getAsJsonObject();
        assertEquals(2, facts.getAsJsonArray("events").size());
        assertTrue(facts.has("system"));
        // Host metrics win when the machine can report disk (df on PATH); ops-cache is the fallback.
        // Either way the brief must carry a real number. The fallback value is pinned in SupportFactsMapperTest.
        assertTrue(briefText.matches("(?s).*Disk used: [0-9]+.*"), briefText);
        assertFalse(briefText.contains("Disk used: ?%"));
        assertFalse(briefText.contains("Machine uptime: 0.0 hours"));
        assertTrue(briefText.contains("Panel: unknown"));
        assertFalse(briefText.contains("Panel: DOWN"));

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String ops = readEntry(zip, "watchtower/ops-cache.json");
            assertFalse(ops.contains("192.168.0.235"));
            assertFalse(ops.contains("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"));
            String log = findLogTail(zip);
            assertTrue(log != null);
            assertTrue(log.contains("14:16:32.036"), "timestamp must survive: " + log);
        }
    }

    @Test
    void craftyPanelRunningShowsRunning() throws Exception {
        Path serverDir = temp.resolve("server2");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"), """
                {
                  "schema_version": 3,
                  "activity": { "events": [] },
                  "disk_jump": { "disk_use_pct": 10.0, "disk_free_gb": 100.0 },
                  "issues_live": [],
                  "crashes": { "entries": [], "unreviewed": 0 }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower,
                serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host",
                "neoforge",
                "crafty",
                true,
                15,
                SupportComposeOptions.quickDefaults(),
                null,
                null,
                "1.2.0",
                "1.21.1",
                true));

        String briefText = Files.readString(result.briefPath(), StandardCharsets.UTF_8);
        assertTrue(briefText.contains("Panel: RUNNING"));
        assertFalse(briefText.contains("Panel: DOWN"));
    }

    @Test
    void hangDumpsAreRedactedInZip() throws Exception {
        Path serverDir = temp.resolve("server-hang");
        Path watchtower = serverDir.resolve("watchtower");
        Path hangs = watchtower.resolve("hangs");
        Files.createDirectories(hangs);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "ok\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"),
                "{\"schema_version\":3,\"activity\":{\"events\":[]},\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(hangs.resolve("hang-leak.txt"), """
                "main" #1
                password=super-secret-token
                player at 10.0.0.42 uuid 11111111-2222-3333-4444-555555555555
                """, StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder()
                .includeSpark(false)
                .includeCrashes(false)
                .build();

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower,
                serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host",
                "neoforge",
                "none",
                true,
                15,
                opts,
                null,
                null,
                "1.2.0",
                "1.21.1",
                null));

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String hang = readEntry(zip, "evidence/hangs/hang-leak.txt");
            assertTrue(hang != null && !hang.isBlank());
            assertFalse(hang.contains("super-secret-token"));
            assertFalse(hang.contains("10.0.0.42"));
            assertFalse(hang.contains("11111111-2222-3333-4444-555555555555"));
            assertTrue(hang.contains("[REDACTED]") || hang.contains("[IP_REDACTED]") || hang.contains("[UUID_REDACTED]"));
        }
    }

    @Test
    void snapshotIsRedactedJsonTextNotRawFile() throws Exception {
        Path serverDir = temp.resolve("server-snap");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "ok\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"),
                "{\"schema_version\":3,\"activity\":{\"events\":[]},\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("snapshot.json"), """
                {
                  "note": "password=snapshot-secret",
                  "peer": "192.168.9.9",
                  "id": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
                }
                """, StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder()
                .includeSpark(false)
                .includeCrashes(false)
                .includeSnapshot(true)
                .build();

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower,
                serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host",
                "neoforge",
                "none",
                true,
                15,
                opts,
                null,
                null,
                "1.2.0",
                "1.21.1",
                null));

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String snap = readEntry(zip, "performance/snapshot.json");
            assertTrue(snap != null && !snap.isBlank());
            assertFalse(snap.contains("snapshot-secret"));
            assertFalse(snap.contains("192.168.9.9"));
            assertFalse(snap.contains("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"));
        }
    }

    @Test
    void windowLiveHistoryUnderstandsSeriesShape() throws Exception {
        Path live = temp.resolve("live-history.json");
        Files.writeString(live, """
                {
                  "schema": 1,
                  "latest": { "polled_at": "2026-07-28T12:00:00Z" },
                  "series": {
                    "disk_use_pct": [
                      { "t": "2020-01-01T00:00:00Z", "v": 1.0 },
                      { "t": "2099-01-01T00:00:00Z", "v": 57.0 }
                    ]
                  }
                }
                """, StandardCharsets.UTF_8);

        // Use reflection-free path: FULL with minutes>0 via options and include live history compose
        Path serverDir = temp.resolve("server3");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"),
                "{\"schema_version\":3,\"activity\":{\"events\":[]},\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("live-history.json"),
                Files.readString(live, StandardCharsets.UTF_8), StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder()
                .liveHistoryMinutes(60)
                .includeSpark(false)
                .includeCrashes(false)
                .build();

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower,
                serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host",
                "neoforge",
                "none",
                true,
                15,
                opts,
                null,
                null,
                "1.2.0",
                "1.21.1",
                null));

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String windowed = readEntry(zip, "performance/live-history-window.json");
            assertTrue(windowed.contains("window_minutes"));
            assertFalse(windowed.contains("2020-01-01"));
            assertTrue(windowed.contains("2099-01-01"));
        }
    }

    @Test
    void liveHistoryWindowIncludesTailPoints() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        String windowed = composeLiveHistoryEntry("server-tail-window", 60, newest);
        String newestIso = java.time.Instant.ofEpochSecond(newest).toString();
        assertTrue(windowed.contains("window_minutes"));
        assertTrue(windowed.contains(newestIso), "tail point missing from window: " + windowed);
        assertFalse(windowed.contains("2020-01-01"));
    }

    @Test
    void fullEvidenceLiveHistoryIsOneSchemaOneDocument() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        String text = composeLiveHistoryEntry("server-tail-full", 0, newest);
        com.google.gson.JsonObject doc = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
        assertEquals(1, doc.get("schema").getAsInt());
        assertTrue(text.contains(java.time.Instant.ofEpochSecond(newest).toString()));
        assertEquals(java.util.List.of("schema", "sample_interval_sec", "retention_hours", "latest", "series"),
                new java.util.ArrayList<>(doc.keySet()));
        assertEquals(30, doc.get("sample_interval_sec").getAsInt());
        assertEquals(24, doc.get("retention_hours").getAsInt());
        assertEquals(new JsonObject(), doc.getAsJsonObject("latest"));
        assertEquals(SERIES_NAMES, new java.util.ArrayList<>(doc.getAsJsonObject("series").keySet()));
        // The main file's own point survives next to the tail's.
        assertTrue(text.contains("2020-01-01T00:00:00Z"), "main-file point missing: " + text);
        assertEquals(2, doc.getAsJsonObject("series").getAsJsonArray("disk_use_pct").size());
    }

    private static final java.util.List<String> SERIES_NAMES = java.util.List.of(
            "mspt", "tps", "host_cpu", "cpu_cores", "players", "heap_mb", "gc_pause_pct",
            "mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct", "net_rx_mbps",
            "net_tx_mbps", "disk_read_mb_s", "disk_write_mb_s", "thermal_package", "thermal_ambient");

    private static final String LIVE_ENTRY = "performance/live-history-window.json";
    private static final String MAIN_TEXT =
            "{\"schema\":1,\"sample_interval_sec\":30,\"retention_hours\":24,\"latest\":{},"
                    + "\"series\":{\"disk_use_pct\":[{\"t\":\"2020-01-01T00:00:00Z\",\"v\":1.0}]}}\n";
    /** Bytes that are not UTF-8, so every read of the main file throws an IOException on any OS. */
    private static final byte[] UNREADABLE_MAIN = {'{', (byte) 0xFF, (byte) 0xFE, '}'};

    /** The pack's live-history entry (null when absent) and the manifest's evidence rows. */
    private record LivePack(String entry, com.google.gson.JsonArray evidence) {
        JsonObject row() {
            for (var el : evidence) {
                if (LIVE_ENTRY.equals(el.getAsJsonObject().get("file").getAsString())) {
                    return el.getAsJsonObject();
                }
            }
            return null;
        }
    }

    /** Builds a full-history pack from the given main-file bytes and tail text; either may be null. */
    private LivePack composeLivePack(String dirName, byte[] main, String tail) throws Exception {
        Path serverDir = temp.resolve(dirName);
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"),
                "{\"schema_version\":3,\"activity\":{\"events\":[]},\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        if (main != null) {
            Files.write(watchtower.resolve("live-history.json"), main);
        }
        if (tail != null) {
            Files.writeString(watchtower.resolve("live-history-tail.jsonl"), tail, StandardCharsets.UTF_8);
        }
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder()
                .liveHistoryMinutes(0)
                .includeSpark(false)
                .includeCrashes(false)
                .build();
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host", "neoforge", "none", true, 15, opts, null, null, "1.2.0", "1.21.1", null));
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            ZipEntry e = zip.getEntry(LIVE_ENTRY);
            String entry = e == null ? null : new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
            JsonObject manifest = JsonParser.parseString(readEntry(zip, "manifest.json")).getAsJsonObject();
            return new LivePack(entry, manifest.getAsJsonArray("evidence"));
        }
    }

    private static String tailLine(long epoch, double v) {
        return "{\"s\":\"disk_use_pct\",\"t\":" + epoch + ",\"v\":" + v + "}\n";
    }

    @Test
    void unreadableMainFileStillBuildsThePack() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        LivePack withTail = composeLivePack("server-unreadable-tail", UNREADABLE_MAIN, tailLine(newest, 42.5));
        assertTrue(withTail.entry() != null, "the tail's points ship when the main file cannot be read");
        JsonObject doc = JsonParser.parseString(withTail.entry()).getAsJsonObject();
        assertEquals(1, doc.get("schema").getAsInt());
        assertEquals(SERIES_NAMES, new java.util.ArrayList<>(doc.getAsJsonObject("series").keySet()));
        com.google.gson.JsonArray disk = doc.getAsJsonObject("series").getAsJsonArray("disk_use_pct");
        assertEquals(1, disk.size());
        assertEquals(java.time.Instant.ofEpochSecond(newest).toString(),
                disk.get(0).getAsJsonObject().get("t").getAsString());
        assertTrue(withTail.row().has("included"));

        LivePack noTail = composeLivePack("server-unreadable-none", UNREADABLE_MAIN, null);
        assertEquals(null, noTail.entry());
        assertEquals("live history could not be read", noTail.row().get("skipped").getAsString());
        assertEquals(0, noTail.row().get("bytes").getAsLong());
    }

    @Test
    void corruptMainFileFallsBackAndKeepsThePack() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        byte[] garbage = "this is not json {{{ password=hunter2".getBytes(StandardCharsets.UTF_8);

        // With a tail, its points are the real data: they ship as a schema-1 document.
        LivePack withTail = composeLivePack("server-corrupt-tail", garbage, tailLine(newest, 42.5));
        JsonObject doc = JsonParser.parseString(withTail.entry()).getAsJsonObject();
        assertEquals(1, doc.get("schema").getAsInt());
        assertEquals(1, doc.getAsJsonObject("series").getAsJsonArray("disk_use_pct").size());
        assertTrue(withTail.entry().contains(java.time.Instant.ofEpochSecond(newest).toString()));
        assertFalse(withTail.entry().contains("this is not json"));

        // With no tail points, the main file's text ships, redacted.
        LivePack noTail = composeLivePack("server-corrupt-none", garbage, null);
        assertEquals(SupportRedactor.redactJsonText(new String(garbage, StandardCharsets.UTF_8)), noTail.entry());
        assertFalse(noTail.entry().contains("hunter2"));
        LivePack emptyTail = composeLivePack("server-corrupt-empty", garbage, "\n");
        assertEquals(noTail.entry(), emptyTail.entry());
    }

    @Test
    void writeFailureFallsBackToTheRawMainFile() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        SupportComposer.beforeWholeHistoryWrite = () -> {
            throw new IllegalStateException("write failed");
        };
        try {
            LivePack pack = composeLivePack("server-write-fails",
                    MAIN_TEXT.getBytes(StandardCharsets.UTF_8), tailLine(newest, 42.5));
            assertEquals(SupportRedactor.redactJsonText(MAIN_TEXT), pack.entry());
            assertTrue(pack.row().has("included"));
        } finally {
            SupportComposer.beforeWholeHistoryWrite = null;
        }
    }

    @Test
    void fullEvidenceLiveHistoryIsTheMainFileBytesForTheMergedPoints() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        String text = composeLiveHistoryEntry("server-tail-full-bytes", 0, newest);
        Path live = temp.resolve("server-tail-full-bytes").resolve("watchtower").resolve("live-history.json");
        Path expectedFile = temp.resolve("expected-live-history.json");
        dev.mcstatus.watchtower.core.live.LiveHistoryStore.writeSnapshot(expectedFile,
                dev.mcstatus.watchtower.core.live.LiveHistoryFiles.readMergedSnapshot(live));
        assertEquals(SupportRedactor.redactJsonText(Files.readString(expectedFile, StandardCharsets.UTF_8)), text);
    }

    @Test
    void liveHistoryWindowKeepsItsKeys() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        String windowed = composeLiveHistoryEntry("server-tail-window-keys", 60, newest);
        JsonObject doc = JsonParser.parseString(windowed).getAsJsonObject();
        assertEquals(java.util.List.of("window_minutes", "cutoff_epoch", "schema", "sample_interval_sec",
                "retention_hours", "latest", "series"), new java.util.ArrayList<>(doc.keySet()));
        assertEquals(60, doc.get("window_minutes").getAsInt());
        assertEquals(17, doc.getAsJsonObject("series").size());
        assertEquals(1, doc.getAsJsonObject("series").getAsJsonArray("disk_use_pct").size());
    }

    /** Builds a pack with a main history file plus a tail whose newest point is {@code tailEpoch}. */
    private String composeLiveHistoryEntry(String dirName, int minutes, long tailEpoch) throws Exception {
        Path serverDir = temp.resolve(dirName);
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"),
                "{\"schema_version\":3,\"activity\":{\"events\":[]},\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("live-history.json"), """
                {"schema":1,"sample_interval_sec":30,"retention_hours":24,"latest":{},"series":{"disk_use_pct":[{"t":"2020-01-01T00:00:00Z","v":1.0}]}}
                """, StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("live-history-tail.jsonl"),
                "{\"s\":\"disk_use_pct\",\"t\":" + tailEpoch + ",\"v\":42.5}\n", StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder()
                .liveHistoryMinutes(minutes)
                .includeSpark(false)
                .includeCrashes(false)
                .build();
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir,
                watchtower.resolve("ops-cache.json"),
                watchtower.resolve("performance-rollups.json"),
                "test-host", "neoforge", "none", true, 15, opts, null, null, "1.2.0", "1.21.1", null));
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            return readEntry(zip, "performance/live-history-window.json");
        }
    }

    private static String readEntry(ZipFile zip, String name) throws Exception {
        ZipEntry e = zip.getEntry(name);
        assertTrue(e != null, "missing " + name);
        return new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
    }

    private static String findLogTail(ZipFile zip) throws Exception {
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.getName().contains("latest.log") || e.getName().startsWith("evidence/logs/")) {
                return new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
