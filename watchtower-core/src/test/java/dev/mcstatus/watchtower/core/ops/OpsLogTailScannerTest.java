package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsLogTailScannerTest {

    private static final DateTimeFormatter LOG_TS = DateTimeFormatter.ofPattern("dMMMyyyy HH:mm:ss", Locale.ENGLISH);

    @TempDir
    Path temp;

    private static String logLine(String message) {
        String ts = LocalDateTime.now(ZoneId.systemDefault()).format(LOG_TS);
        return "[" + ts + "] [Server thread/INFO]: " + message;
    }

    @Test
    void scanIncrementalParsesModJoinAndKubejs() throws Exception {
        Path serverDir = temp.resolve("server");
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Path statePath = temp.resolve("watchtower").resolve(".watchtower-state.json");
        Files.createDirectories(statePath.getParent());
        Path log = logs.resolve("latest.log");

        String line1 = logLine("Steve joined the game") + "\n";
        String line2 = "[12Jun2024 10:00:01] [Render thread/ERROR] [KubeJS Server/]: startup_scripts:items.js#3: Error in script startup: missing item\n";
        String line3 = "[12Jun2024 10:00:02] [Render thread/ERROR] [minecraft/]: Parsing error loading recipe create:foo\n";
        Files.writeString(log, line1 + line2 + line3, StandardCharsets.UTF_8);

        OpsLogTailScanner.ScanResult first = OpsLogTailScanner.scanIncremental(serverDir.toString(), statePath, 100);
        assertEquals(1, first.newActivityCount());
        assertFalse(first.kubejsFailures().isEmpty());
        JsonArray mods = first.modLogErrors();
        assertTrue(mods.size() >= 1);

        Files.writeString(log, logLine("Steve joined the game") + "\n"
                + logLine("Alex joined the game") + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(serverDir.toString(), statePath, 100);
        assertEquals(2, second.newActivityCount());
        assertEquals("Steve", second.activityEvents().get(0).get("detail").getAsString());
        assertEquals("Alex", second.activityEvents().get(1).get("detail").getAsString());
        JsonObject offset = StateManager.getOpsLogOffset(statePath);
        assertTrue(offset.has("byte_offset"));
        assertEquals(Files.size(log), offset.get("byte_offset").getAsLong());
    }

    @Test
    void scanIncrementalDetectsBackupAndRestartJobs() throws Exception {
        Path serverDir = temp.resolve("server2");
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Path statePath = temp.resolve("watchtower2").resolve(".watchtower-state.json");
        Files.createDirectories(statePath.getParent());
        Path log = logs.resolve("latest.log");

        String backupLine = logLine("[Crafty] Starting backup for Example Server") + "\n";
        String restartLine = logLine("Server will restart in 5 minutes") + "\n";
        Files.writeString(log, backupLine + restartLine, StandardCharsets.UTF_8);

        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanIncremental(serverDir.toString(), statePath, 100);
        assertEquals(2, scan.newActivityCount());
        assertEquals(2, scan.backgroundJobs().size());
        assertTrue(scan.backgroundJobs().stream().anyMatch(j -> "backup_job".equals(j.get("type").getAsString())));
        assertTrue(scan.backgroundJobs().stream().anyMatch(j -> "restart_scheduled".equals(j.get("type").getAsString())));
        assertTrue(scan.activityEvents().stream().anyMatch(e -> "backup_job".equals(e.get("type").getAsString())));
        assertTrue(scan.activityEvents().stream().anyMatch(e -> "restart_scheduled".equals(e.get("type").getAsString())));
    }

    private boolean tailRaisesKubejs(String name, String line) throws Exception {
        Path serverDir = temp.resolve(name);
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), line + "\n", StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(serverDir.toString(), 200, 100);
        return !scan.kubejsFailures().isEmpty();
    }

    private OpsLogTailScanner.ScanResult tailOf(String name, String line) throws Exception {
        Path serverDir = temp.resolve(name);
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), line + "\n", StandardCharsets.UTF_8);
        return OpsLogTailScanner.scanTail(serverDir.toString(), 200, 100);
    }

    private static boolean hasKind(OpsLogTailScanner.ScanResult scan, String kind) {
        return scan.silentFails().stream().anyMatch(r -> kind.equals(r.get("kind").getAsString()));
    }

    @Test
    void pluginNoticeIsNotScriptError() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("plugin-notice", "[12Jun2024 10:00:01] [main/ERROR] [KubeJS/]: "
                + "Failed to load plugin com.example.addon.FooPlugin from source examplemod: java.lang.NoClassDefFoundError");
        assertEquals(1, scan.silentFails().size(), scan.silentFails().toString());
        JsonObject row = scan.silentFails().get(0);
        assertEquals("known.kubejs-plugin-notice", row.get("kind").getAsString());
        assertEquals("info", row.get("severity").getAsString());
        assertFalse(hasKind(scan, "kubejs"));
        assertTrue(scan.kubejsFailures().isEmpty());
    }

    @Test
    void recipeLoadErrorGetsOwnKind() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("recipe-load", "[12Jun2024 10:00:02] [Server thread/WARN] [KubeJS Server/]: "
                + "Skipping recipe examplemod:crushing/iron_dust, unknown type: examplemod:crusher");
        assertEquals(1, scan.silentFails().size(), scan.silentFails().toString());
        JsonObject row = scan.silentFails().get(0);
        assertEquals("known.kubejs-recipe-load", row.get("kind").getAsString());
        assertEquals("examplemod:crushing/iron_dust", row.get("mod_id").getAsString());
        assertFalse(hasKind(scan, "kubejs"));
    }

    @Test
    void tagLoadErrorGetsOwnKind() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("tag-load", "[12Jun2024 10:00:03] [Server thread/ERROR] [KubeJS/]: "
                + "Couldn't load tag examplemod:ores/iron as it is missing following references: examplemod:raw_iron");
        assertEquals(1, scan.silentFails().size(), scan.silentFails().toString());
        JsonObject row = scan.silentFails().get(0);
        assertEquals("known.kubejs-tag-load", row.get("kind").getAsString());
        assertEquals("examplemod:ores/iron", row.get("mod_id").getAsString());
        assertFalse(hasKind(scan, "kubejs"));
    }

    @Test
    void realScriptErrorStillKubejs() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("real-script", "[12Jun2024 10:00:04] [Server thread/ERROR] [KubeJS Server/]: "
                + "Error running event handler (kubejs/server_scripts/x.js:12): item is not defined");
        assertTrue(hasKind(scan, "kubejs"), scan.silentFails().toString());
        assertFalse(scan.silentFails().stream().anyMatch(r -> r.get("kind").getAsString().startsWith("known.")));
    }

    @Test
    void scriptSourcedRecipeErrorStaysKubejs() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("script-recipe", "[12Jun2024 10:00:05] [Render thread/ERROR] [KubeJS Server/]: "
                + "kubejs/server_scripts/x.js#12: Failed to create custom recipe from json {}");
        assertTrue(hasKind(scan, "kubejs"), scan.silentFails().toString());
        assertFalse(scan.silentFails().stream().anyMatch(r -> r.get("kind").getAsString().startsWith("known.")));
    }

    @Test
    void recipeFloodIsOneGroupedRow() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 200; i++) {
            sb.append("[12Jun2024 10:00:02] [Render thread/WARN] [KubeJS Server/]: Skipping recipe examplepack:r")
                    .append(i).append(", unknown type: examplepack:machine\n");
        }
        Path serverDir = temp.resolve("flood");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs").resolve("latest.log"), sb.toString(), StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(serverDir.toString(), 500, 100);
        assertEquals(1, scan.silentFails().size(), scan.silentFails().toString());
        JsonObject row = scan.silentFails().get(0);
        assertEquals("known.kubejs-recipe-load", row.get("kind").getAsString());
        assertEquals("known.kubejs-recipe-load", row.get("key").getAsString());
        assertEquals(200, row.get("count").getAsInt());
        assertEquals(3, row.getAsJsonArray("examples").size());
        assertEquals("examplepack:r1", row.getAsJsonArray("examples").get(0).getAsString());
    }

    @Test
    void recipeFloodCountsDistinctIds() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int round = 0; round < 4; round++) {
            for (int i = 1; i <= 50; i++) {
                sb.append("[12Jun2024 10:00:02] [Render thread/WARN] [KubeJS Server/]: Skipping recipe examplepack:r")
                        .append(i).append(", unknown type: examplepack:machine\n");
            }
        }
        Path serverDir = temp.resolve("flood-distinct");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs").resolve("latest.log"), sb.toString(), StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(serverDir.toString(), 500, 100);
        assertEquals(1, scan.silentFails().size());
        JsonObject row = scan.silentFails().get(0);
        assertEquals(50, row.get("count").getAsInt());
        var ex = row.getAsJsonArray("examples");
        assertEquals(3, ex.size());
        assertEquals(3, new java.util.HashSet<>(java.util.stream.StreamSupport.stream(ex.spliterator(), false)
                .map(e -> e.getAsString()).toList()).size());
    }

    @Test
    void ungroupedKindStillOneRowPerMod() throws Exception {
        String head = "[12Jun2024 10:00:01] [main/ERROR]: Attempted to load class net/minecraft/client/gui/Screen for invalid dist DEDICATED_SERVER\n";
        String a = head + "\tat TRANSFORMER/moda@1.0/com.example.moda.Foo.run(Foo.java:1)\n";
        String b = head + "\tat TRANSFORMER/modb@1.0/com.example.modb.Foo.run(Foo.java:1)\n";
        Path serverDir = temp.resolve("two-mods");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs").resolve("latest.log"), a + b, StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(serverDir.toString(), 200, 100);
        assertEquals(2, scan.silentFails().size(), scan.silentFails().toString());
        assertFalse(scan.silentFails().get(0).has("count"));
    }

    @Test
    void pluginLineThroughScannerKeepsGradeHealthy() throws Exception {
        OpsLogTailScanner.ScanResult scan = tailOf("plugin-grade", "[12Jun2024 10:00:01] [main/ERROR] [KubeJS/]: "
                + "Failed to load plugin com.example.addon.FooPlugin from source examplemod: java.lang.NoClassDefFoundError");
        JsonArray issues = new JsonArray();
        scan.silentFails().forEach(issues::add);
        assertEquals(1, issues.size());
        assertEquals("info", issues.get(0).getAsJsonObject().get("severity").getAsString());
        var status = dev.mcstatus.watchtower.core.status.StatusRows.of(issues, 0, false);
        assertEquals(dev.mcstatus.watchtower.core.status.StatusRows.of(new JsonArray(), 0, false).grade(), status.grade());
        assertEquals("healthy", status.grade());
    }

    @Test
    void kubejsTailSignalFollowsTheNarrowedRule() throws Exception {
        assertFalse(tailRaisesKubejs("k1", "[12Jun2024 10:00:01] [Worker-Main-1/INFO] [KubeJS Startup/]: "
                + "Loaded 1/1 KubeJS startup scripts in 0.37 s with 0 errors and 0 warnings"));
        assertFalse(tailRaisesKubejs("k2", "[12Jun2024 10:00:01] [Server thread/WARN] [KubeJS Server/]: "
                + "Failed to parse recipe x! Falling back to vanilla"));
        assertTrue(tailRaisesKubejs("k3", "[12Jun2024 10:00:01] [Server thread/ERROR] [KubeJS Server/]: "
                + "server_scripts:a.js#12: Error in 'ServerEvents.recipes'"));
        assertTrue(tailRaisesKubejs("k4", "[12Jun2024 10:00:01] [Server thread/INFO] [KubeJS Server/]: "
                + "Loaded 3/3 KubeJS server scripts in 0.5 s with 2 errors and 0 warnings"));
        assertTrue(tailRaisesKubejs("k5", "[12Jun2024 10:00:01] [Worker-Main-1/ERROR] [KubeJS Startup/]: "
                + "startup_scripts:b.js#3: Error loading script"));
        assertFalse(tailRaisesKubejs("k6", "[12Jun2024 10:00:01] [Server thread/ERROR] [minecraft/ServerLevel]: "
                + "Error in dev.latvian.mods.kubejs.recipe.RecipeJS tick"));
    }

    @Test
    void scanTailDetectsSilentFailsAndDedupes() throws Exception {
        Path serverDir = temp.resolve("server3");
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Path log = logs.resolve("latest.log");

        String kube = "[12Jun2024 10:00:01] [Server thread/ERROR] [KubeJS Server/]: Error running event handler "
                + "(kubejs/server_scripts/machines.js:42): thermal:machine_furnace is not a valid recipe\n";
        String datapack = "[12Jun2024 10:00:02] [Server thread/ERROR] [minecraft/SimpleJsonResourceReloadListener]: "
                + "Couldn't parse data file 'create:machine_furnace' from data pack 'file/create'\n";
        Files.writeString(log, kube + datapack + kube, StandardCharsets.UTF_8);

        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(serverDir.toString(), 200, 100);
        assertEquals(2, scan.silentFails().size());
        assertTrue(scan.silentFails().stream().anyMatch(r ->
                "kubejs".equals(r.get("kind").getAsString())
                        && "kubejs/server_scripts/machines.js".equals(r.get("path").getAsString())
                        && r.get("line").getAsInt() == 42));
        assertTrue(scan.silentFails().stream().anyMatch(r ->
                "datapack_json".equals(r.get("kind").getAsString())
                        && "create:machine_furnace".equals(r.get("path").getAsString())));
        assertTrue(scan.hadNewData());
    }

    @Test
    void scanTailCapturesJoinRejection() throws Exception {
        Path server = temp.resolve("server-join");
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs/latest.log"),
                "[29Jul2026 20:15:01] [Server thread/INFO]: FriendName lost connection: "
                        + "Failed to connect to server: Incompatible mod set: mismatched channels: [create:main]\n",
                StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult r = OpsLogTailScanner.scanTail(server.toString(), 50, 0);
        assertEquals(1, r.joinRejections().size());
        assertEquals("mismatched_channel", r.joinRejections().get(0).get("kind").getAsString());
    }

    @Test
    void scanTailIgnoresOrdinaryTimeout() throws Exception {
        Path server = temp.resolve("server-timeout");
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs/latest.log"),
                "[29Jul2026 20:18:04] [Server thread/INFO]: IdlePlayer lost connection: Timed out\n",
                StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult r = OpsLogTailScanner.scanTail(server.toString(), 50, 0);
        assertTrue(r.joinRejections().isEmpty());
    }

    @Test
    void scanTailWithFixedClockStampsThatInstantAndMatchesOldMethod() throws Exception {
        Path server = temp.resolve("server-clock");
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs/latest.log"),
                "[29Jul2026 20:15:01] [Server thread/INFO]: FriendName lost connection: "
                        + "Failed to connect to server: Incompatible mod set: mismatched channels: [create:main]\n",
                StandardCharsets.UTF_8);
        java.time.Instant fixed = java.time.Instant.parse("2026-07-29T20:20:00Z");
        OpsLogTailScanner.ScanResult withClock = OpsLogTailScanner.scanTail(server.toString(), 50, 0, fixed);
        OpsLogTailScanner.ScanResult old = OpsLogTailScanner.scanTail(server.toString(), 50, 0);
        assertEquals(fixed, withClock.scannedAt());
        assertEquals(old.joinRejections(), withClock.joinRejections());
        assertEquals(old.activityEvents().size(), withClock.activityEvents().size());
    }

    private Path newServer(String name) throws Exception {
        Path server = temp.resolve(name);
        Files.createDirectories(server.resolve("logs"));
        Files.createDirectories(temp.resolve(name + "-wt"));
        return server;
    }

    private Path stateFor(String name) {
        return temp.resolve(name + "-wt").resolve(".watchtower-state.json");
    }

    @Test
    void scanIncrementalKeepsFirstLineAfterOffset() throws Exception {
        Path server = newServer("keep-first");
        Path state = stateFor("keep-first");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, logLine("Steve joined the game") + "\n", StandardCharsets.UTF_8);
        OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        Files.writeString(log, logLine("Alex joined the game") + "\n" + logLine("Kim joined the game") + "\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(2, second.newActivityCount());
        assertEquals("Alex", second.activityEvents().get(0).get("detail").getAsString());
        assertEquals("Kim", second.activityEvents().get(1).get("detail").getAsString());
    }

    @Test
    void partialLastLineWaitsForNewline() throws Exception {
        Path server = newServer("partial");
        Path state = stateFor("partial");
        Path log = server.resolve("logs/latest.log");
        String third = logLine("Kim joined the game");
        String half = third.substring(0, third.length() - 6);
        Files.writeString(log, logLine("Steve joined the game") + "\n" + logLine("Alex joined the game") + "\n" + half,
                StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult first = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(2, first.newActivityCount());
        Files.writeString(log, third.substring(half.length()) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(1, second.newActivityCount());
        assertEquals("Kim", second.activityEvents().get(0).get("detail").getAsString());
    }

    @Test
    void backfillChunkKeepsFirstLine() throws Exception {
        Path server = newServer("backfill");
        Path state = stateFor("backfill");
        Path log = server.resolve("logs/latest.log");
        String l1 = logLine("Steve joined the game") + "\n";
        String l2 = logLine("Alex joined the game") + "\n";
        String partial = logLine("Kim joined the game");
        Files.writeString(log, l1 + l2 + partial, StandardCharsets.UTF_8);
        long start = l1.getBytes(StandardCharsets.UTF_8).length;
        OpsLogTailScanner.BackfillChunkResult r = OpsLogTailScanner.scanBackfillChunk(
                server.toString(), state, start, 1024 * 1024, 100);
        assertEquals(1, r.newActivityCount());
        assertEquals("Alex", r.activityEvents().get(0).get("detail").getAsString());
        assertTrue(r.complete());
        assertEquals(start + l2.getBytes(StandardCharsets.UTF_8).length,
                r.updatedOffset().get("byte_offset").getAsLong());
    }

    @Test
    void fullChunkWithoutNewlineAdvances() throws Exception {
        Path server = newServer("huge-line");
        Path state = stateFor("huge-line");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, "x".repeat(5000) + "\n" + logLine("Steve joined the game") + "\n", StandardCharsets.UTF_8);
        OpsLogTailScanner.BackfillChunkResult a = OpsLogTailScanner.scanBackfillChunk(
                server.toString(), state, 0, 1000, 100);
        assertFalse(a.complete());
        long cursor = a.updatedOffset().get("byte_offset").getAsLong();
        assertTrue(cursor > 0);
        OpsLogTailScanner.BackfillChunkResult b = OpsLogTailScanner.scanBackfillChunk(
                server.toString(), state, cursor, 1000, 100);
        assertTrue(b.updatedOffset().get("byte_offset").getAsLong() > cursor);
    }

    @Test
    void lastCompleteLineEndCases() {
        byte[] ab = "a\nb".getBytes(StandardCharsets.UTF_8);
        assertEquals(2, OpsLogTailScanner.lastCompleteLineEnd(ab, ab.length));
        byte[] a = "a\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(2, OpsLogTailScanner.lastCompleteLineEnd(a, a.length));
        byte[] abc = "abc".getBytes(StandardCharsets.UTF_8);
        assertEquals(0, OpsLogTailScanner.lastCompleteLineEnd(abc, abc.length));
        assertEquals(0, OpsLogTailScanner.lastCompleteLineEnd(new byte[0], 0));
    }

    // This wording starts only the generic client-on-server item. The "invalid dist" wording also starts the
    // mysticalag item above it, which holds the row back until its own window closes.
    private static final String DIST_MSG = "[12Jun2024 10:00:01] [main/ERROR]: "
            + "Class net/minecraft/client/gui/screens/Screen is not present on the dedicated server\n";
    private static final String HELD_MSG = "[12Jun2024 10:00:01] [main/ERROR]: "
            + "Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER\n";
    private static final String DIST_FRAME = "\tat TRANSFORMER/smithingtemplateviewer@1.0/"
            + "com.example.smithingtemplateviewer.client.Viewer.<clinit>(Viewer.java:12)\n";

    private static long knownRows(OpsLogTailScanner.ScanResult scan) {
        return scan.silentFails().stream()
                .filter(r -> "known.client-on-server".equals(r.get("kind").getAsString())).count();
    }

    // LL3 task 9 (M7): a poll that ends between a message and its frame must not lose the match.
    @Test
    void nearWindowSurvivesPollBoundary() throws Exception {
        Path server = newServer("near-boundary");
        Path state = stateFor("near-boundary");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, DIST_MSG, StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult first = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(0, knownRows(first), "the frame has not arrived yet");
        Files.writeString(log, DIST_FRAME, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(1, knownRows(first) + knownRows(second), second.silentFails().toString());
        JsonObject row = second.silentFails().stream()
                .filter(r -> "known.client-on-server".equals(r.get("kind").getAsString())).findFirst().orElseThrow();
        assertEquals("smithingtemplateviewer", row.get("mod_id").getAsString());
        assertTrue(row.has("time"), "the row keeps the time of the message line");
    }

    // LL3 task 9 (M7): an earlier item that is still waiting holds the row until its window closes, even across polls.
    @Test
    void heldWindowClosesAfterFortyLinesAcrossPolls() throws Exception {
        Path server = newServer("held-window");
        Path state = stateFor("held-window");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, HELD_MSG, StandardCharsets.UTF_8);
        OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        StringBuilder filler = new StringBuilder(DIST_FRAME);
        for (int i = 0; i < 45; i++) {
            filler.append("[12Jun2024 10:00:02] [Server thread/INFO]: filler ").append(i).append('\n');
        }
        Files.writeString(log, filler.toString(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(1, knownRows(second), second.silentFails().toString());
    }

    // LL3 task 9 fix round 1 (I2): a row held behind an earlier waiting item does not wait forever on a quiet
    // server. A message with no frame raises nothing at all, because these items need their frame line.
    @Test
    void stalePendingClosesOnAQuietPoll() throws Exception {
        Path server = newServer("stale-pending");
        Path state = stateFor("stale-pending");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, HELD_MSG + DIST_FRAME, StandardCharsets.UTF_8);
        Instant t0 = Instant.parse("2026-11-29T10:00:00Z");
        OpsLogTailScanner.ScanResult first = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0);
        assertEquals(0, knownRows(first));
        OpsLogTailScanner.ScanResult early = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0.plusSeconds(30));
        assertEquals(0, knownRows(early), "30 s is too soon to give up on the frame");
        OpsLogTailScanner.ScanResult late = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0.plusSeconds(130));
        assertEquals(1, knownRows(late), late.silentFails().toString());
        assertEquals("smithingtemplateviewer", late.silentFails().get(0).get("mod_id").getAsString());
        assertTrue(late.hadNewData());
        OpsLogTailScanner.ScanResult after = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0.plusSeconds(400));
        assertEquals(0, knownRows(after), "the window is gone after it closed");
    }

    // MN1 B1 item 3: latest.log gone while a window is open. The frame cannot arrive, so the window closes on age.
    @Test
    void stalePendingClosesWhenLatestLogIsMissing() throws Exception {
        Path server = newServer("stale-missing");
        Path state = stateFor("stale-missing");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, HELD_MSG + DIST_FRAME, StandardCharsets.UTF_8);
        Instant t0 = Instant.parse("2026-11-29T10:00:00Z");
        assertEquals(0, knownRows(OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, t0)));
        Files.delete(log);
        OpsLogTailScanner.ScanResult early = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0.plusSeconds(30));
        assertEquals(0, knownRows(early), "30 s is too soon");
        OpsLogTailScanner.ScanResult late = OpsLogTailScanner.scanIncremental(
                server.toString(), state, 100, 0, t0.plusSeconds(130));
        assertEquals(1, knownRows(late), late.silentFails().toString());
        assertFalse(dev.mcstatus.watchtower.core.report.state.StateManager.getOpsLogOffset(state).has("known_pending"));
    }

    // LL3 task 9 fix round 1: a backfill chunk keeps the window that is open when it rewrites the offset.
    @Test
    void backfillChunkKeepsPendingWindow() throws Exception {
        Path server = newServer("backfill-pending");
        Path state = stateFor("backfill-pending");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, DIST_MSG, StandardCharsets.UTF_8);
        OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertTrue(dev.mcstatus.watchtower.core.report.state.StateManager.getOpsLogOffset(state).has("known_pending"));
        long size = Files.size(log);
        OpsLogTailScanner.scanBackfillChunk(server.toString(), state, size, 1024 * 1024, 100);
        assertTrue(dev.mcstatus.watchtower.core.report.state.StateManager.getOpsLogOffset(state).has("known_pending"),
                "caught-up backfill keeps the window");
        Files.writeString(log, "[12Jun2024 10:00:02] [Server thread/INFO]: filler\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.scanBackfillChunk(server.toString(), state, size, 1024 * 1024, 100);
        assertTrue(dev.mcstatus.watchtower.core.report.state.StateManager.getOpsLogOffset(state).has("known_pending"),
                "a backfill chunk keeps the window");
    }

    // LL3 task 9 (M7): once a carried match completes, a repeat of the same message adds no second row.
    @Test
    void noDoubleRowAcrossPolls() throws Exception {
        Path server = newServer("no-double");
        Path state = stateFor("no-double");
        Path log = server.resolve("logs/latest.log");
        Files.writeString(log, DIST_MSG, StandardCharsets.UTF_8);
        OpsLogTailScanner.ScanResult first = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        Files.writeString(log, DIST_FRAME + DIST_MSG + DIST_FRAME, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(1, knownRows(first) + knownRows(second), second.silentFails().toString());
        Files.writeString(log, DIST_FRAME, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        OpsLogTailScanner.ScanResult third = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertEquals(0, knownRows(third), "a stray frame with no message starts nothing");
    }

    // LL4 task 11 round 1. The game prints "Couldn't parse data file" and the exception on the next line of the same record.
    private static final String PARSE = "[12Jun2024 10:00:00] [Worker-Main-1/ERROR] "
            + "[minecraft/SimpleJsonResourceReloadListener]: Couldn't parse data file 'alphamod:x' from 'alphamod:recipe/x.json'\n";
    private static final String NEXT_RECORD = "[12Jun2024 10:00:01] [Worker-Main-1/INFO] [minecraft/x]: next\n";

    private String parseRows(String name, String... polls) throws Exception {
        Path server = newServer(name);
        Path state = stateFor(name);
        Path log = server.resolve("logs/latest.log");
        List<String> rows = new ArrayList<>();
        for (String text : polls) {
            Files.writeString(log, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            OpsLogTailScanner.scanIncremental(server.toString(), state, 100).silentFails().stream()
                    .filter(r -> r.get("kind").getAsString().startsWith("datapack"))
                    .forEach(r -> rows.add(r.get("kind").getAsString() + ":" + r.get("severity").getAsString()));
        }
        return rows.toString();
    }

    @Test
    void aJsonErrorOnTheNextLineIsAWarning() throws Exception {
        for (String thrown : List.of("com.google.gson.JsonParseException: com.google.gson.stream.MalformedJsonException: Expected name at line 16",
                "com.google.gson.JsonSyntaxException: java.lang.IllegalStateException: Expected BEGIN_OBJECT",
                "com.google.gson.JsonParseException: java.io.EOFException: End of input at line 1 column 1 path $")) {
            assertEquals("[datapack_json:warning]", parseRows("json-" + Math.abs(thrown.hashCode()), PARSE + thrown + "\n" + NEXT_RECORD), thrown);
        }
        String frames = "com.google.gson.JsonParseException: x\n\tat a.B.c(A.java:1)\nCaused by: com.google.gson.stream.MalformedJsonException: y\n";
        assertEquals("[datapack_json:warning]", parseRows("json-cause", PARSE + frames + NEXT_RECORD));
        String wrapped = PARSE.replace(" from ", "\n from ");
        assertEquals("[datapack_json:warning]", parseRows("json-wrapped",
                wrapped + "com.google.gson.JsonParseException: com.google.gson.stream.MalformedJsonException: z\n" + NEXT_RECORD));
    }

    @Test
    void anotherReasonOnTheNextLineStaysInfo() throws Exception {
        assertEquals("[datapack_json:info]", parseRows("json-other",
                PARSE + "com.google.gson.JsonParseException: Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: betamod:y\n" + NEXT_RECORD));
        assertEquals("[datapack_json:info]", parseRows("json-alone", PARSE + NEXT_RECORD));
        assertEquals("[datapack_json:info]", parseRows("json-next-record", PARSE
                + NEXT_RECORD + "com.google.gson.stream.MalformedJsonException: of another record\n" + NEXT_RECORD));
    }

    @Test
    void aJsonErrorBehindAPollBoundaryIsAWarning() throws Exception {
        String rows = parseRows("json-poll", PARSE, "com.google.gson.stream.MalformedJsonException: Expected name\n" + NEXT_RECORD);
        assertTrue(rows.contains("datapack_json:warning"), rows);
        assertEquals("[datapack_json:info]", parseRows("json-poll-other", PARSE, NEXT_RECORD
                + "com.google.gson.stream.MalformedJsonException: of another record\n"));
    }

    // LL4 task 11 round 1 (m2): the second half of a DEBUG record that a poll cut raises no row.
    @Test
    void aQuietRecordCutByAPollRaisesNothing() throws Exception {
        for (String level : List.of("DEBUG", "INFO")) {
            Path server = newServer("cut-" + level);
            Path state = stateFor("cut-" + level);
            Path log = server.resolve("logs/latest.log");
            Files.writeString(log, "[12Jun2024 10:00:00] [main/" + level + "] [x/]: caught\n", StandardCharsets.UTF_8);
            OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
            Files.writeString(log, "java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/Gui for invalid dist "
                    + "DEDICATED_SERVER\n\tat TRANSFORMER/smithingtemplateviewer@1.0/com.ex.A.b(A.java:1)\n" + NEXT_RECORD,
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            assertEquals(0, knownRows(OpsLogTailScanner.scanIncremental(server.toString(), state, 100)), level);
        }
    }
}
