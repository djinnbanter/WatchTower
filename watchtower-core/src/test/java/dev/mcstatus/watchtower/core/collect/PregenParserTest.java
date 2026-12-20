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

class PregenParserTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS", Locale.ENGLISH);

    @TempDir
    Path serverDir;

    private static String chunky(ZonedDateTime when, long chunks, double rate) {
        return "[" + when.format(LOG_TS) + "] [Server thread/INFO] [minecraft/]: [Chunky] Task running for "
                + "minecraft:overworld. Processed: " + chunks + " chunks (10.0%), ETA: 1:00:00, Rate: "
                + rate + " cps\n";
    }

    private static String dh(ZonedDateTime when, double chunks, int cps) {
        return "[" + when.format(LOG_TS) + "] [Server thread/INFO]: Generated radius: " + chunks
                + " / 3126 chunks (" + cps + " cps, 21.774%), ETA: 1d 6h\n";
    }

    private static void writeGz(Path file, String text) throws IOException {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void cpsSamplesKeptAcrossFiles() throws Exception {
        ZonedDateTime day = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, ZoneId.systemDefault());
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Path older = logs.resolve("2026-11-19-1.log.gz");
        Files.writeString(latest,
                chunky(day, 3000, 10.0) + chunky(day.plusMinutes(1), 3100, 12.0) + chunky(day.plusMinutes(2), 3200, 14.0)
                        + dh(day, 100.0, 40) + dh(day.plusMinutes(1), 110.0, 50) + dh(day.plusMinutes(2), 120.0, 60),
                StandardCharsets.UTF_8);
        ZonedDateTime before = day.minusDays(1);
        writeGz(older,
                chunky(before, 1000, 4.0) + chunky(before.plusMinutes(1), 1100, 6.0) + chunky(before.plusMinutes(2), 1200, 8.0)
                        + dh(before, 10.0, 10) + dh(before.plusMinutes(1), 20.0, 20) + dh(before.plusMinutes(2), 30.0, 30));

        ChunkyLogSupport.ChunkyState chunky = new ChunkyLogSupport.ChunkyState();
        PregenLogSupport.DhState dh = new PregenLogSupport.DhState();
        PregenParser.parse(latest, null, chunky, dh);
        PregenParser.parse(older, null, chunky, dh);

        ZonedDateTime now = day.plusMinutes(5);
        JsonObject chunkyBlock = PregenParser.chunkyBlock(chunky, now, null);
        JsonObject dhBlock = PregenParser.dhBlock(dh, now, null);
        assertNotNull(chunkyBlock);
        assertNotNull(dhBlock);
        assertEquals(9.0, chunkyBlock.get("cps_avg").getAsDouble(), 0.0001, "mean of all six rate samples");
        assertEquals(35.0, dhBlock.get("cps_avg").getAsDouble(), 0.0001, "mean of all six cps samples");
        assertEquals(3200L, chunkyBlock.getAsJsonObject("last").get("chunks").getAsLong());
        assertEquals(1000L, chunkyBlock.getAsJsonObject("first").get("chunks").getAsLong());
    }

    @Test
    void linesBeforeTheCutoffAreIgnored() throws Exception {
        ZonedDateTime day = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, ZoneId.systemDefault());
        Path latest = Files.createDirectories(serverDir.resolve("logs")).resolve("latest.log");
        Files.writeString(latest, chunky(day.minusHours(5), 1000, 4.0) + chunky(day, 2000, 8.0), StandardCharsets.UTF_8);
        ChunkyLogSupport.ChunkyState chunky = new ChunkyLogSupport.ChunkyState();
        PregenLogSupport.DhState dh = new PregenLogSupport.DhState();
        PregenParser.parse(latest, day.minusHours(1), chunky, dh);
        JsonObject block = PregenParser.chunkyBlock(chunky, day.plusMinutes(1), null);
        assertNotNull(block);
        assertEquals(8.0, block.get("cps_avg").getAsDouble(), 0.0001);
        assertEquals(2000L, block.getAsJsonObject("first").get("chunks").getAsLong());
    }

    @Test
    void anOlderPauseInAnOlderFileDoesNotPauseTheLiveJob() throws Exception {
        ZonedDateTime day = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, ZoneId.systemDefault());
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Path older = logs.resolve("2026-11-20-1.log.gz");
        Files.writeString(latest, chunky(day, 3000, 10.0), StandardCharsets.UTF_8);
        writeGz(older, "[" + day.minusHours(9).format(LOG_TS) + "] [Server thread/INFO] [minecraft/]: [Chunky] Task paused for minecraft:overworld.\n");
        ChunkyLogSupport.ChunkyState chunky = new ChunkyLogSupport.ChunkyState();
        PregenLogSupport.DhState dh = new PregenLogSupport.DhState();
        PregenParser.parse(latest, null, chunky, dh);
        PregenParser.parse(older, null, chunky, dh);
        JsonObject block = PregenParser.chunkyBlock(chunky, day.plusSeconds(30), null);
        assertNotNull(block);
        assertFalse(block.get("pregen_paused").getAsBoolean());
        assertTrue(block.get("pregen_active").getAsBoolean());
    }

    @Test
    void reportAndLiveAgree() throws Exception {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"),
                chunky(now.minusSeconds(40), 6000, 11.0) + chunky(now.minusSeconds(30), 6100, 13.0)
                        + dh(now.minusSeconds(20), 600.0, 30) + dh(now.minusSeconds(10), 610.0, 34)
                        + "[" + now.minusSeconds(5).format(LOG_TS) + "] [Server thread/WARN]: Failed to load chunk 4,5\n",
                StandardCharsets.UTF_8);

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        Instant nowInstant = now.toInstant();
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(), ReportProgress.NOOP, nowInstant);
        JsonObject optional = staging.getAsJsonObject("optional");

        LivePregenTailer tailer = new LivePregenTailer();
        tailer.reset(serverDir, null);
        tailer.tail();

        assertNotNull(tailer.getChunkyPregen());
        assertEquals(optional.getAsJsonObject("chunky_pregen").toString(), tailer.getChunkyPregen().toString());
        assertEquals(optional.getAsJsonObject("dh_pregen").toString(), tailer.getDhPregen().toString());
    }
}
