package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Start and stop counts across rotated logs. The layout mirrors an AMP server: several launches in a day,
 * some that never reach the Done line, and a debug log that repeats the same lines as the numbered logs.
 */
class LogScannerLifecycleTest {

    @TempDir
    Path serverDir;

    private static String launch(String time) {
        return "[25Nov2026 " + time + "] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: "
                + "ModLauncher running: args [--launchTarget, forgeserver]\n";
    }

    private static String done(String time) {
        return "[25Nov2026 " + time + "] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: "
                + "Done (3.3s)! For help, type \"help\"\n";
    }

    private static String stop(String time) {
        return "[25Nov2026 " + time + "] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Stopping server\n";
    }

    private static void gz(Path file, String text) throws Exception {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static int count(JsonArray events, String type) {
        int n = 0;
        for (var el : events) {
            if (type.equals(el.getAsJsonObject().get("type").getAsString())) {
                n++;
            }
        }
        return n;
    }

    @Test
    void everyCompletedBootAndEveryStopIsCountedOnce() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String boot1 = launch("13:22:30.142") + done("13:23:13.266") + stop("13:27:26.087");
        String crashedBoot = launch("13:27:28.165") + stop("13:28:06.170");
        String boot2 = launch("13:32:09.915") + done("13:32:45.494") + stop("13:36:12.108");
        String boot3 = launch("13:36:52.836") + done("13:37:28.789") + stop("13:42:01.019");
        String current = launch("13:43:20.853") + done("13:43:56.814");

        gz(logs.resolve("2026-11-25-1.log.gz"), boot1);
        gz(logs.resolve("2026-11-25-2.log.gz"), crashedBoot);
        gz(logs.resolve("2026-11-25-3.log.gz"), boot2);
        gz(logs.resolve("2026-11-25-4.log.gz"), boot3);
        // The debug log repeats the same lines under its own names.
        gz(logs.resolve("debug-1.log.gz"), boot3);
        gz(logs.resolve("debug-2.log.gz"), boot2);
        gz(logs.resolve("debug-3.log.gz"), crashedBoot);
        gz(logs.resolve("debug-4.log.gz"), boot1);
        Files.writeString(logs.resolve("latest.log"), current, StandardCharsets.UTF_8);
        Files.writeString(logs.resolve("debug.log"), current, StandardCharsets.UTF_8);

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 25, 14, 0, 0, 0, ZoneId.systemDefault());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(),
                ReportProgress.NOOP, now.toInstant());

        JsonArray events = staging.getAsJsonArray("events");
        assertEquals(4, count(events, "server_start"), "one start event per Done line");
        assertEquals(4, count(events, "clean_stop"), "one stop event per Stopping server line");
        assertEquals(5, staging.getAsJsonObject("minecraft").get("launch_count").getAsInt(),
                "one launch per ModLauncher line, even when the boot never finished");
    }

    private static final String PLUGIN_NOTICE =
            "[25Nov2026 13:43:20.853] [main/ERROR] [KubeJS/]: Failed to load plugin com.example.addon.FooPlugin"
                    + " from source examplemod: java.lang.NoClassDefFoundError\n";

    private JsonObject fullScan() {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 25, 14, 0, 0, 0, ZoneId.systemDefault());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(),
                ReportProgress.NOOP, now.toInstant());
        return staging;
    }

    private Path statePath() throws Exception {
        Path state = serverDir.resolve("watchtower").resolve(".watchtower-state.json");
        Files.createDirectories(state.getParent());
        return state;
    }

    private ReportConfig reportConfig(Path state) {
        return ReportConfig.builder().serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(state.toAbsolutePath().toString()).build();
    }

    private JsonArray mergedSilentFails(Path state) throws Exception {
        var block = OpsStores.forServer(serverDir, state).readSection(OpsCacheSchema.SILENT_FAILS);
        if (block == null || !block.isJsonObject()
                || !block.getAsJsonObject().has(OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            return new JsonArray();
        }
        return block.getAsJsonObject().getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES);
    }

    private static long noticeRows(JsonArray rows) {
        long n = 0;
        for (var el : rows) {
            if ("known.kubejs-plugin-notice".equals(el.getAsJsonObject().get("kind").getAsString())) {
                n++;
            }
        }
        return n;
    }

    // LL3 task 9 fix round 1 (I1): a known line in latest.log reaches the silent-fail rows the owner sees.
    @Test
    void fullScanKnownRowReachesTheMergedSilentFails() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), PLUGIN_NOTICE + done("13:43:56.814"), StandardCharsets.UTF_8);
        Path state = statePath();
        ReportEngine.mergeKnownIssues(fullScan(), reportConfig(state), state);
        assertEquals(1, noticeRows(mergedSilentFails(state)), mergedSilentFails(state).toString());
    }

    // LL3 task 9 fix round 1 (I1): only the live log feeds Issues. A rotated or archived log never does.
    @Test
    void archivedLogLineNeverReachesTheMergedSilentFails() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        gz(logs.resolve("2026-11-25-1.log.gz"), PLUGIN_NOTICE + done("13:43:56.814"));
        Files.writeString(logs.resolve("latest.log"), done("13:50:00.000"), StandardCharsets.UTF_8);
        Path state = statePath();
        JsonObject staging = fullScan();
        ReportEngine.mergeKnownIssues(staging, reportConfig(state), state);
        assertEquals(0, noticeRows(mergedSilentFails(state)), mergedSilentFails(state).toString());
        assertEquals(false, staging.getAsJsonObject("optional").has("silent_fails"));
    }

    // LL3 task 9 fix round 1 (I1): a row seen by the tail and by the full scan is one row.
    @Test
    void tailAndFullScanRowMergeIntoOne() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), PLUGIN_NOTICE + done("13:43:56.814"), StandardCharsets.UTF_8);
        Path state = statePath();
        var tail = OpsLogTailScanner.scanTail(serverDir.toString(), 200, 100);
        OpsCacheWriter.applyOpsLogScanResult(OpsStores.forServer(serverDir, state), serverDir.resolve("no-rollups.json"),
                tail, null, null, null, LimitResolver.bookOnly(RulebookService.builtinBook()));
        assertEquals(1, noticeRows(mergedSilentFails(state)), "the tail raised it");
        ReportEngine.mergeKnownIssues(fullScan(), reportConfig(state), state);
        assertEquals(1, noticeRows(mergedSilentFails(state)), mergedSilentFails(state).toString());
    }

    // LL3 task 9 (M4): the full scan feeds list.log.known_issues, and a known line is not also a script error.
    @Test
    void fullScanTakesKnownLines() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"),
                "[25Nov2026 13:43:20.853] [main/ERROR] [KubeJS/]: Failed to load plugin com.example.addon.FooPlugin"
                        + " from source examplemod: java.lang.NoClassDefFoundError\n"
                        + done("13:43:56.814"), StandardCharsets.UTF_8);
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 25, 14, 0, 0, 0, ZoneId.systemDefault());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(),
                ReportProgress.NOOP, now.toInstant());
        JsonArray rows = staging.getAsJsonObject("optional").has("silent_fails")
                ? staging.getAsJsonObject("optional").getAsJsonArray("silent_fails") : new JsonArray();
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("known.kubejs-plugin-notice", rows.get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals("info", rows.get(0).getAsJsonObject().get("severity").getAsString());
        for (var el : rows) {
            assertEquals(false, "kubejs".equals(el.getAsJsonObject().has("mod_id")
                    ? el.getAsJsonObject().get("mod_id").getAsString() : ""));
        }
    }
}
