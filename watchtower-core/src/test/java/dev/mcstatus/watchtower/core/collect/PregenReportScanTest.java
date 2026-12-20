package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The report's pregen blocks, through the real scan entry point and real files (R64 12b fix). */
class PregenReportScanTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS", Locale.ENGLISH);
    private static final ZonedDateTime DAY = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, ZoneId.systemDefault());

    @TempDir
    Path serverDir;

    private static String chunky(ZonedDateTime when, long chunks, double rate) {
        return "[" + when.format(LOG_TS) + "] [Server thread/INFO] [minecraft/]: [Chunky] Task running for "
                + "minecraft:overworld. Processed: " + chunks + " chunks (10.0%), ETA: 1:00:00, Rate: " + rate + " cps\n";
    }

    private static String dh(ZonedDateTime when, double chunks, int cps, String etaTail) {
        return "[" + when.format(LOG_TS) + "] [Server thread/INFO]: Generated radius: " + chunks
                + " / 3126 chunks (" + cps + " cps, 21.774%), ETA: 1d 6h" + etaTail + "\n";
    }

    private static String failure(ZonedDateTime when) {
        return "[" + when.format(LOG_TS) + "] [Server thread/WARN]: Failed to load chunk 4,5\n";
    }

    private static String pause(ZonedDateTime when) {
        return "[" + when.format(LOG_TS) + "] [Server thread/INFO] [minecraft/]: [Chunky] Task paused for minecraft:overworld.\n";
    }

    private static void writeGz(Path file, String text) throws IOException {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private Path logs() throws IOException {
        return Files.createDirectories(serverDir.resolve("logs"));
    }

    private JsonObject scan(double cutoff) {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        LogScanner.scanLogs(serverDir.toString(), staging, cutoff, ReportConfig.builder().build(), ReportProgress.NOOP,
                DAY.plusMinutes(5).toInstant());
        return staging.getAsJsonObject("optional");
    }

    @Test
    void debugLogIsNotCountedForPregen() throws Exception {
        String lines = chunky(DAY, 3000, 10.0) + chunky(DAY.plusMinutes(1), 3100, 14.0)
                + dh(DAY, 100.0, 40, "") + dh(DAY.plusMinutes(1), 110.0, 60, "") + failure(DAY.plusMinutes(2));
        Files.writeString(logs().resolve("latest.log"), lines, StandardCharsets.UTF_8);
        Files.writeString(logs().resolve("debug.log"), lines, StandardCharsets.UTF_8);
        writeGz(logs().resolve("2026-11-19-1.log.gz"), chunky(DAY.minusDays(1), 1000, 12.0));

        JsonObject optional = scan(0);
        JsonObject chunky = optional.getAsJsonObject("chunky_pregen");
        assertNotNull(chunky);
        assertEquals(1, chunky.get("chunk_gen_failures").getAsInt(), "one failure line, not one per copy of the line");
        assertEquals(12.0, chunky.get("cps_avg").getAsDouble(), 0.0001, "10, 14 and 12 once each");
        assertEquals(50.0, optional.getAsJsonObject("dh_pregen").get("cps_avg").getAsDouble(), 0.0001);
    }

    @Test
    void cpsSamplesKeptAcrossLatestAndRotatedLogs() throws Exception {
        Files.writeString(logs().resolve("latest.log"),
                chunky(DAY, 3000, 10.0) + chunky(DAY.plusMinutes(1), 3100, 12.0) + chunky(DAY.plusMinutes(2), 3200, 14.0)
                        + dh(DAY, 100.0, 40, "") + dh(DAY.plusMinutes(1), 110.0, 50, "") + dh(DAY.plusMinutes(2), 120.0, 60, ""),
                StandardCharsets.UTF_8);
        ZonedDateTime before = DAY.minusDays(1);
        writeGz(logs().resolve("2026-11-19-1.log.gz"),
                chunky(before, 1000, 4.0) + chunky(before.plusMinutes(1), 1100, 6.0) + chunky(before.plusMinutes(2), 1200, 8.0)
                        + dh(before, 10.0, 10, "") + dh(before.plusMinutes(1), 20.0, 20, "") + dh(before.plusMinutes(2), 30.0, 30, ""));

        JsonObject optional = scan(0);
        JsonObject chunky = optional.getAsJsonObject("chunky_pregen");
        assertEquals(9.0, chunky.get("cps_avg").getAsDouble(), 0.0001);
        assertEquals(3200L, chunky.getAsJsonObject("last").get("chunks").getAsLong());
        assertEquals(1000L, chunky.getAsJsonObject("first").get("chunks").getAsLong());
        assertEquals(35.0, optional.getAsJsonObject("dh_pregen").get("cps_avg").getAsDouble(), 0.0001);
    }

    @Test
    void linesBeforeTheCutoffAreLeftOut() throws Exception {
        Files.writeString(logs().resolve("latest.log"), chunky(DAY, 3000, 10.0) + chunky(DAY.plusMinutes(1), 3100, 14.0),
                StandardCharsets.UTF_8);
        writeGz(logs().resolve("2026-11-19-1.log.gz"), chunky(DAY.minusDays(1), 1000, 4.0));

        JsonObject chunky = scan(DAY.minusHours(1).toEpochSecond()).getAsJsonObject("chunky_pregen");
        assertEquals(12.0, chunky.get("cps_avg").getAsDouble(), 0.0001);
        assertEquals(3000L, chunky.getAsJsonObject("first").get("chunks").getAsLong());
    }

    @Test
    void anOlderPauseInARotatedLogDoesNotPauseTheJob() throws Exception {
        Files.writeString(logs().resolve("latest.log"), chunky(DAY, 3000, 10.0), StandardCharsets.UTF_8);
        writeGz(logs().resolve("2026-11-20-1.log.gz"), pause(DAY.minusHours(9)));

        JsonObject chunky = scan(0).getAsJsonObject("chunky_pregen");
        assertFalse(chunky.get("pregen_paused").getAsBoolean());
        assertTrue(chunky.get("pregen_active").getAsBoolean());
    }

    @Test
    void onlyTheTwelveNewestRotatedLogsFeedPregen() throws Exception {
        Files.writeString(logs().resolve("latest.log"), "plain line\n", StandardCharsets.UTF_8);
        Instant base = DAY.toInstant();
        for (int i = 0; i < 14; i++) {
            Path gz = logs().resolve(String.format("2026-11-%02d-1.log.gz", i + 1));
            writeGz(gz, chunky(DAY.plusMinutes(i), 1000 + i, i + 1.0));
            Files.setLastModifiedTime(gz, FileTime.from(base.minusSeconds(3600L * i)));
        }
        JsonObject chunky = scan(0).getAsJsonObject("chunky_pregen");
        assertEquals(6.5, chunky.get("cps_avg").getAsDouble(), 0.0001, "rates 1..12, the two oldest logs left out");
    }

    @Test
    void rotatedLogsKeepTheOldEtaBracketAndFileNames() throws Exception {
        writeGz(logs().resolve("2026-11-20-1.log.gz"), dh(DAY.plusMinutes(1), 100.0, 40, ")"));
        Files.writeString(logs().resolve("latest.log"),
                chunky(DAY, 3000, 10.0) + dh(DAY.minusMinutes(5), 90.0, 30, ")"), StandardCharsets.UTF_8);

        JsonObject optional = scan(0);
        JsonObject dhBlock = optional.getAsJsonObject("dh_pregen");
        assertEquals("1d 6h)", dhBlock.getAsJsonObject("last").get("eta").getAsString(),
                "a rotated-log line keeps its bracket, as before");
        assertEquals("logs/2026-11-20-1.log.gz", dhBlock.getAsJsonObject("last").get("file").getAsString());
        assertEquals("1d 6h", dhBlock.getAsJsonObject("first").get("eta").getAsString(),
                "a latest.log line has the bracket stripped, as before");
        assertEquals("latest.log",
                optional.getAsJsonObject("chunky_pregen").getAsJsonObject("last").get("file").getAsString());
    }
}
