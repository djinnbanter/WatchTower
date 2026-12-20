package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.SupportEnvironmentBuilder;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.report.SupportSourcesTestAccess;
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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

        String factsText = result.factsJson();
        String briefText = result.briefText();
        assertFalse(factsText.contains("192.168.0.235"));
        assertFalse(factsText.contains("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"));
        assertFalse(briefText.contains("192.168.0.235"));
        assertFalse(briefText.contains("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"));
        assertFalse(factsText.contains("44dcbd82531f4ca9b3676c78948c4415"));
        assertTrue(factsText.contains("[UUID_REDACTED]"));
        assertFalse(factsText.contains("44dcbd82..."));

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
    void sameTokenInOpsAndFacts() throws Exception {
        Path serverDir = temp.resolve("server-same-token");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"), """
                {
                  "schema_version": 3,
                  "activity": { "events": [] },
                  "player_directory": { "players": [
                    { "name": "PackTester", "uuid": "3f2a9c1e-4b6d-4e8a-9c0d-112233445566",
                      "last_uuid": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                      "ip": "203.0.113.10", "last_ip": "203.0.113.11", "online": false }
                  ], "online_count": 0, "known_count": 1 },
                  "issues_live": [],
                  "crashes": { "entries": [], "unreviewed": 0 }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir,
                SupportSourcesTestAccess.forServer(serverDir, "files"),
                "test-host", "neoforge", "none", true, 15,
                SupportComposeOptions.quickDefaults(), null, null, "1.2.0", "1.21.1", null));

        String factsText = result.factsJson();
        String opsText;
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            opsText = readEntry(zip, "watchtower/ops-cache.json");
        }
        JsonObject opsRoot = JsonParser.parseString(opsText).getAsJsonObject();
        JsonObject factsRoot = JsonParser.parseString(factsText).getAsJsonObject().getAsJsonObject("optional");
        assertPackPlayer(opsRoot, opsText);
        assertPackPlayer(factsRoot, factsText);
    }

    private static void assertPackPlayer(JsonObject holder, String text) {
        JsonObject player = holder.getAsJsonObject("player_directory").getAsJsonArray("players")
                .get(0).getAsJsonObject();
        assertEquals("[UUID_REDACTED]", player.get("uuid").getAsString());
        assertEquals("[UUID_REDACTED]", player.get("last_uuid").getAsString());
        assertEquals("[IP_REDACTED]", player.get("ip").getAsString());
        assertEquals("[IP_REDACTED]", player.get("last_ip").getAsString());
        assertEquals("PackTester", player.get("name").getAsString());
        assertFalse(text.contains("3f2a9c1e-4b6d-4e8a-9c0d-112233445566"));
        assertFalse(text.contains("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"));
        assertFalse(text.contains("203.0.113.10"));
        assertFalse(text.contains("[UUID_RE..."));
    }

    @Test
    void mapperBackstopRedactsRawPlayerFields() {
        JsonObject ops = JsonParser.parseString("""
                {
                  "schema_version": 3,
                  "issues_live": [],
                  "crashes": { "entries": [], "unreviewed": 0 },
                  "player_directory": { "players": [
                    { "name": "3f2a9c1e4b6d4e8a9c0d112233445566", "uuid": "3f2a9c1e-4b6d-4e8a-9c0d-112233445566",
                      "ip": "203.0.113.10" },
                    { "name": "PackTester", "uuid": "[UUID_REDACTED]", "ip": "[IP_REDACTED]" }
                  ] }
                }
                """).getAsJsonObject();
        JsonObject facts = SupportFactsMapper.fromOpsCache(ops, new SupportFactsMapper.Context(
                "server", "test-host", "neoforge", "none", true, 15, "1.2.0", "1.21.1", null), null);
        com.google.gson.JsonArray players = facts.getAsJsonObject("optional")
                .getAsJsonObject("player_directory").getAsJsonArray("players");
        JsonObject first = players.get(0).getAsJsonObject();
        assertEquals("[UUID_REDACTED]", first.get("uuid").getAsString());
        assertEquals("[IP_REDACTED]", first.get("ip").getAsString());
        assertEquals("[UUID_REDACTED]", first.get("name").getAsString());
        JsonObject second = players.get(1).getAsJsonObject();
        assertEquals("[UUID_REDACTED]", second.get("uuid").getAsString());
        assertEquals("[IP_REDACTED]", second.get("ip").getAsString());
        assertEquals("PackTester", second.get("name").getAsString());
    }

    private static final String HEX32 = "3f2a9c1e4b6d4e8a9c0d112233445566";
    private static final String SHA256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";

    /** Composes a pack whose ops-cache carries {@code extraOpsJson} (members after "activity"); returns {ops, facts} texts. */
    private String[] composeOpsAndFacts(String dirName, String extraOpsJson) throws Exception {
        Path serverDir = temp.resolve(dirName);
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "x\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"), "{\"schema_version\":3,\"activity\":{\"events\":[]},"
                + extraOpsJson + "\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0}}",
                StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir,
                SupportSourcesTestAccess.forServer(serverDir, "files"),
                "test-host", "neoforge", "none", true, 15,
                SupportComposeOptions.quickDefaults(), null, null, "1.2.0", "1.21.1", null));
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            return new String[] {readEntry(zip, "watchtower/ops-cache.json"), result.factsJson()};
        }
    }

    @Test
    void missingPlayerDirectoryStillComposes() throws Exception {
        String[] both = composeOpsAndFacts("server-no-dir", "");
        assertFalse(JsonParser.parseString(both[0]).getAsJsonObject().has("player_directory"));
        JsonObject optional = JsonParser.parseString(both[1]).getAsJsonObject().getAsJsonObject("optional");
        assertFalse(optional != null && optional.has("player_directory"));
    }

    @Test
    void emptyPlayersArray() throws Exception {
        String[] both = composeOpsAndFacts("server-empty-players",
                "\"player_directory\":{\"players\":[],\"online_count\":0,\"known_count\":0},");
        JsonObject ops = JsonParser.parseString(both[0]).getAsJsonObject();
        JsonObject facts = JsonParser.parseString(both[1]).getAsJsonObject().getAsJsonObject("optional");
        assertEquals(0, ops.getAsJsonObject("player_directory").getAsJsonArray("players").size());
        assertEquals(0, facts.getAsJsonObject("player_directory").getAsJsonArray("players").size());
    }

    @Test
    void countsStay() throws Exception {
        String[] both = composeOpsAndFacts("server-counts",
                "\"player_directory\":{\"players\":[],\"online_count\":3,\"known_count\":40},");
        JsonObject root = JsonParser.parseString(both[1]).getAsJsonObject();
        assertEquals(3, root.getAsJsonObject("optional").getAsJsonObject("player_directory")
                .get("online_count").getAsInt());
        assertEquals(40, root.getAsJsonObject("optional").getAsJsonObject("player_directory")
                .get("known_count").getAsInt());
        assertEquals(3, root.getAsJsonObject("minecraft").get("players_online").getAsInt());
        assertEquals(40, root.getAsJsonObject("minecraft").get("unique_players").getAsInt());
    }

    @Test
    void undashedUuidIsRedacted() throws Exception {
        String[] both = composeOpsAndFacts("server-undashed",
                "\"note\":\"" + SHA256 + "\",\"player_directory\":{\"players\":[{\"name\":\"" + HEX32
                        + "\",\"uuid\":\"" + HEX32 + "\",\"online\":false}],\"online_count\":0,\"known_count\":1},");
        for (String text : both) {
            assertFalse(text.contains(HEX32), text);
            JsonObject holder = JsonParser.parseString(text).getAsJsonObject();
            if (holder.has("optional")) {
                holder = holder.getAsJsonObject("optional");
            }
            JsonObject player = holder.getAsJsonObject("player_directory").getAsJsonArray("players")
                    .get(0).getAsJsonObject();
            assertEquals("[UUID_REDACTED]", player.get("uuid").getAsString());
            assertEquals("[UUID_REDACTED]", player.get("name").getAsString());
        }
        assertTrue(both[0].contains(SHA256), "sha256 must stay whole in ops");
    }

    @Test
    void namedPlayerKeepsName() throws Exception {
        String[] both = composeOpsAndFacts("server-named-undashed",
                "\"player_directory\":{\"players\":[{\"name\":\"PackTester\",\"uuid\":\"" + HEX32
                        + "\",\"online\":false}],\"online_count\":0,\"known_count\":1},");
        for (String text : both) {
            assertFalse(text.contains(HEX32), text);
            JsonObject holder = JsonParser.parseString(text).getAsJsonObject();
            if (holder.has("optional")) {
                holder = holder.getAsJsonObject("optional");
            }
            JsonObject player = holder.getAsJsonObject("player_directory").getAsJsonArray("players")
                    .get(0).getAsJsonObject();
            assertEquals("[UUID_REDACTED]", player.get("uuid").getAsString());
            assertEquals("PackTester", player.get("name").getAsString());
        }
    }

    @Test
    void statePackRedactsUndashedStatsKeys() {
        JsonObject index = new JsonObject();
        index.addProperty(HEX32, "a");
        index.addProperty("aaaaaaaabbbb4cccaddeeeeeeeeeeee0", "b");
        JsonObject doc = new JsonObject();
        doc.add("player_stats_index", index);
        doc.addProperty("hash", SHA256);
        String text = SupportComposer.statePackText(doc);
        assertFalse(text.contains(HEX32), text);
        assertFalse(text.contains("aaaaaaaabbbb4cccaddeeeeeeeeeeee0"), text);
        assertTrue(text.contains("[UUID_REDACTED]"), text);
        assertTrue(text.contains(SHA256), text);
    }

    @Test
    void statePackKeepsPlayerKeysDistinct() {
        String dashed = "11111111-2222-4333-8444-555555555555";
        String plain = "aaaaaaaabbbb4cccaddeeeeeeeeeeee0";
        JsonObject index = new JsonObject();
        index.addProperty(dashed, "first");
        index.addProperty(plain, "second");
        JsonObject doc = new JsonObject();
        doc.add("player_stats_index", index);
        String text = SupportComposer.statePackText(doc);
        JsonObject out = com.google.gson.JsonParser.parseString(text).getAsJsonObject()
                .getAsJsonObject("player_stats_index");
        assertEquals(2, out.size(), text);
        assertEquals("first", out.get("[UUID_REDACTED]#1").getAsString());
        assertEquals("second", out.get("[UUID_REDACTED]#2").getAsString());
        assertFalse(text.contains(dashed), text);
        assertFalse(text.contains(plain), text);
        assertTrue(doc.getAsJsonObject("player_stats_index").has(dashed));
        assertTrue(doc.getAsJsonObject("player_stats_index").has(plain));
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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

        String briefText = result.briefText();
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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

        // With no tail points there is nothing to read: the entry is left out, the corrupt text is not shipped.
        LivePack noTail = composeLivePack("server-corrupt-none", garbage, null);
        assertEquals(null, noTail.entry());
        assertEquals("live history could not be read", noTail.row().get("skipped").getAsString());
        LivePack emptyTail = composeLivePack("server-corrupt-empty", garbage, "\n");
        assertEquals(null, emptyTail.entry());
    }

    @Test
    void writeFailureLeavesTheLiveEntryOutAndKeepsThePack() throws Exception {
        long newest = java.time.Instant.now().getEpochSecond();
        SupportComposer.beforeWholeHistoryWrite = () -> {
            throw new IllegalStateException("write failed");
        };
        try {
            LivePack pack = composeLivePack("server-write-fails",
                    MAIN_TEXT.getBytes(StandardCharsets.UTF_8), tailLine(newest, 42.5));
            assertEquals(null, pack.entry());
            assertEquals("live history could not be read", pack.row().get("skipped").getAsString());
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
                SupportSourcesTestAccess.forServer(serverDir, "files"),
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
