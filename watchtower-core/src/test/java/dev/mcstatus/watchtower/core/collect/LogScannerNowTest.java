package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.ChunkyPregenScanner;
import dev.mcstatus.watchtower.core.collect.log.DhPregenScanner;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.zip.GZIPOutputStream;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The fixed-now overloads of the log and pregen scanners (no earlier test file covered them). */
class LogScannerNowTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS", Locale.ENGLISH);

    @TempDir
    Path serverDir;

    private static JsonObject staging() {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        return staging;
    }

    private static ZonedDateTime local(int h, int m) {
        return ZonedDateTime.of(2026, 7, 21, h, m, 0, 0, ZoneId.systemDefault());
    }

    @Test
    void logScannerGapUsesGivenNow() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "plain line without a stamp\n", StandardCharsets.UTF_8);
        Instant mtime = local(12, 0).toInstant();
        Files.setLastModifiedTime(latest, FileTime.from(mtime));
        ReportConfig config = ReportConfig.builder().build();

        JsonObject a = staging();
        LogScanner.scanLogs(serverDir.toString(), a, 0, config, ReportProgress.NOOP, mtime.plusSeconds(30L * 60L));
        assertEquals(30.0, a.get("health_log_gap_minutes").getAsDouble(), 0.0001);

        JsonObject b = staging();
        LogScanner.scanLogs(serverDir.toString(), b, 0, config, ReportProgress.NOOP, mtime.plusSeconds(30L * 60L));
        assertEquals(a, b);

        JsonObject c = staging();
        LogScanner.scanLogs(serverDir.toString(), c, 0, config, ReportProgress.NOOP, mtime.plusSeconds(90L * 60L));
        assertEquals(90.0, c.get("health_log_gap_minutes").getAsDouble(), 0.0001);
    }

    @Test
    void reportGapFollowsLatestLogMtime() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Instant now = local(12, 0).toInstant();
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "plain line without a stamp\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(latest, FileTime.from(now.minusSeconds(20L * 60L)));
        String ts = local(11, 58).format(LOG_TS);
        Files.writeString(logs.resolve("debug.log"),
                "[" + ts + "] [Server thread/INFO] [minecraft/]: something happened\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(logs.resolve("debug.log"), FileTime.from(now.minusSeconds(2L * 60L)));

        JsonObject staging = staging();
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(), ReportProgress.NOOP, now);
        assertEquals(20.0, staging.get("health_log_gap_minutes").getAsDouble(), 0.0001);
    }

    @Test
    void chunkyScannerHoursSinceLastUsesGivenNow() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String ts = local(12, 0).format(LOG_TS);
        Files.writeString(logs.resolve("latest.log"),
                "[" + ts + "] [Server thread/INFO] [minecraft/]: [Chunky] Task running for minecraft:overworld. "
                        + "Processed: 1000 chunks (10.0%), ETA: 1:00:00, Rate: 5.0 cps\n",
                StandardCharsets.UTF_8);
        ReportConfig config = ReportConfig.builder().build();
        Instant base = local(12, 0).toInstant();

        JsonObject near = staging();
        ChunkyPregenScanner.scanChunkyPregenLogs(serverDir.toString(), near, 0, config, base.plusSeconds(30L * 60L));
        JsonObject nearChunky = near.getAsJsonObject("optional").getAsJsonObject("chunky_pregen");
        assertEquals(0.5, nearChunky.get("hours_since_last").getAsDouble(), 0.0001);
        assertTrue(nearChunky.get("pregen_active").getAsBoolean());

        JsonObject far = staging();
        ChunkyPregenScanner.scanChunkyPregenLogs(serverDir.toString(), far, 0, config, base.plusSeconds(3L * 3600L));
        JsonObject farChunky = far.getAsJsonObject("optional").getAsJsonObject("chunky_pregen");
        assertEquals(3.0, farChunky.get("hours_since_last").getAsDouble(), 0.0001);
        assertFalse(farChunky.get("pregen_active").getAsBoolean());
    }

    @Test
    void dhScannerHoursSinceLastUsesGivenNow() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String ts = local(12, 0).format(LOG_TS);
        Path gz = logs.resolve("2026-07-21-1.log.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write(("[" + ts + "] [Server thread/INFO]: Generated radius: 680.7 / 3126 chunks (31 cps, 21.774%), ETA: 1d 6h\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        ReportConfig config = ReportConfig.builder().build();
        Instant base = local(12, 0).toInstant();

        JsonObject near = staging();
        DhPregenScanner.scanDhPregenLogs(serverDir.toString(), near, 0, config, base.plusSeconds(30L * 60L));
        JsonObject dhNear = near.getAsJsonObject("optional").getAsJsonObject("dh_pregen");
        JsonObject far = staging();
        DhPregenScanner.scanDhPregenLogs(serverDir.toString(), far, 0, config, base.plusSeconds(5L * 3600L));
        JsonObject dhFar = far.getAsJsonObject("optional").getAsJsonObject("dh_pregen");

        assertEquals(0.5, dhNear.get("hours_since_last").getAsDouble(), 0.0001);
        assertEquals(5.0, dhFar.get("hours_since_last").getAsDouble(), 0.0001);
    }
}
