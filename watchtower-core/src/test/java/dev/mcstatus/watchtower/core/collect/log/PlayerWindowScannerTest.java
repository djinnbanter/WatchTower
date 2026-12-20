package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerWindowScannerTest {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final ZonedDateTime NOW_Z = ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, ZONE);
    private static final Instant NOW = NOW_Z.toInstant();

    @TempDir
    Path server;

    private static Path fixture() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p : new Path[] {
                cwd.resolve("samples/fixtures/player-window"),
                cwd.resolve("../samples/fixtures/player-window"),
                cwd.resolve("../../samples/fixtures/player-window")
        }) {
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        throw new IllegalStateException("missing fixture player-window");
    }

    private void copyFixture(boolean withGz) throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Files.copy(fixture().resolve("logs/latest.log"), latest);
        Files.setLastModifiedTime(latest, FileTime.from(NOW.minusSeconds(3600)));
        if (withGz) {
            Path gz = logs.resolve("2026-11-20-1.log.gz");
            Files.copy(fixture().resolve("logs/2026-11-20-1.log.gz"), gz);
            Files.setLastModifiedTime(gz,
                    FileTime.from(ZonedDateTime.of(2026, 11, 20, 20, 0, 0, 0, ZONE).toInstant()));
        }
    }

    private static double cutoff(int day) {
        return CollectSupport.epochSeconds(ZonedDateTime.of(2026, 11, day, 0, 0, 0, 0, ZONE));
    }

    @Test
    void matchesReportStats() throws Exception {
        copyFixture(true);
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        LogScanner.scanLogs(server.toString(), staging, cutoff(20), ReportConfig.builder().build(),
                ReportProgress.NOOP, NOW);
        JsonObject report = staging.getAsJsonObject("minecraft").getAsJsonObject("player_stats").deepCopy();
        report.remove("concurrent_at_worst_lag");

        JsonObject live = PlayerWindowScanner.scan(server.toString(), cutoff(20),
                ReportConfig.builder().build().logGzipCount(), NOW);
        assertEquals(report, live);
        assertEquals(5, live.get("unique_players").getAsInt());
        assertEquals(4, live.get("peak_concurrent").getAsInt());
        assertTrue(live.get("unique_players").getAsInt() > 0);
        assertFalse(live.getAsJsonArray("sessions").isEmpty());
    }

    @Test
    void oldLinesInsideKeptFileAreIgnored() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        String i = "[Server thread/INFO] [minecraft/MinecraftServer]: ";
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest,
                "[20Nov2026 18:05:00.000] " + i + "Carol joined the game\n"
                        + "[20Nov2026 19:00:00.000] " + i + "Carol left the game\n"
                        + "[21Nov2026 08:10:00.000] " + i + "Alice joined the game\n"
                        + "[21Nov2026 09:10:00.000] " + i + "Alice left the game\n",
                StandardCharsets.UTF_8);
        Files.setLastModifiedTime(latest, FileTime.from(NOW.minusSeconds(3600)));

        JsonObject live = PlayerWindowScanner.scan(server.toString(), cutoff(21),
                ReportConfig.builder().build().logGzipCount(), NOW);
        assertEquals(1, live.get("unique_players").getAsInt());
        assertEquals(1, live.getAsJsonArray("sessions").size());

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        LogScanner.scanLogs(server.toString(), staging, cutoff(21), ReportConfig.builder().build(),
                ReportProgress.NOOP, NOW);
        JsonObject report = staging.getAsJsonObject("minecraft").getAsJsonObject("player_stats").deepCopy();
        report.remove("concurrent_at_worst_lag");
        assertEquals(report, live);
    }

    @Test
    void linesBeforeCutoffIgnored() throws Exception {
        copyFixture(true);
        JsonObject live = PlayerWindowScanner.scan(server.toString(), cutoff(21),
                ReportConfig.builder().build().logGzipCount(), NOW);
        assertEquals(4, live.get("unique_players").getAsInt());
    }

    @Test
    void badBytesDoNotStopScan() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String head = "[21Nov2026 08:10:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Alice joined the game\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write("[21Nov2026 08:20:00.000] [Server thread/INFO]: bad ".getBytes(StandardCharsets.UTF_8));
        out.write(0xFF);
        out.write(" byte\n".getBytes(StandardCharsets.UTF_8));
        String tail = "[21Nov2026 09:00:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Eve joined the game\n";
        out.write(tail.getBytes(StandardCharsets.UTF_8));
        Files.write(logs.resolve("latest.log"), out.toByteArray());

        JsonObject live = PlayerWindowScanner.scan(server.toString(), cutoff(21),
                ReportConfig.builder().build().logGzipCount(), NOW);
        assertEquals(2, live.get("unique_players").getAsInt());
    }

    @Test
    void noLogsGivesZeroStats() {
        JsonObject live = PlayerWindowScanner.scan(server.toString(), cutoff(20), 3, NOW);
        assertEquals(0, live.get("unique_players").getAsInt());
        assertEquals(0.0, live.get("player_hours").getAsDouble(), 0.0001);
        assertTrue(live.getAsJsonArray("sessions").isEmpty());
    }
}
