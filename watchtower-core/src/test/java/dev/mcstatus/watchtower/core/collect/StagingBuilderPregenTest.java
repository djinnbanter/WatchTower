package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The report reads each log once and still builds both pregen blocks (R64 12b). */
class StagingBuilderPregenTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS", Locale.ENGLISH);

    @TempDir
    Path server;

    @AfterEach
    void stopProbe() {
        GzipLineReader.probeOpens(null);
    }

    private static void writeGz(Path file, String text) throws IOException {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void readsEachLogOnce() throws Exception {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        Path logs = Files.createDirectories(server.resolve("logs"));
        String chunky = "[" + now.minusMinutes(3).format(LOG_TS) + "] [Server thread/INFO] [minecraft/]: [Chunky] Task running "
                + "for minecraft:overworld. Processed: 1000 chunks (10.0%), ETA: 1:00:00, Rate: 5.0 cps\n";
        String dh = "[" + now.minusMinutes(2).format(LOG_TS) + "] [Server thread/INFO]: Generated radius: 680.7 / 3126 "
                + "chunks (31 cps, 21.774%), ETA: 1d 6h\n";
        Files.writeString(logs.resolve("latest.log"), chunky + dh, StandardCharsets.UTF_8);
        writeGz(logs.resolve("2026-11-19-1.log.gz"), chunky);
        writeGz(logs.resolve("2026-11-19-2.log.gz"), dh);

        Map<String, AtomicInteger> opens = new ConcurrentHashMap<>();
        GzipLineReader.probeOpens(p -> opens.computeIfAbsent(p.toString(), k -> new AtomicInteger())
                .incrementAndGet());

        ReportConfig config = ReportConfig.builder().serverDir(server.toString()).build();
        JsonObject staging = StagingBuilder.buildStaging(config, LiveLimitsReachEveryPathTest.shipped());

        for (String name : new String[] {"latest.log", "2026-11-19-1.log.gz", "2026-11-19-2.log.gz"}) {
            String key = logs.resolve(name).toString();
            assertNotNull(opens.get(key), name + " was never read");
            assertEquals(1, opens.get(key).get(), name + " was read more than once");
        }
        JsonObject optional = staging.getAsJsonObject("optional");
        assertNotNull(optional.getAsJsonObject("chunky_pregen"), "chunky block still built");
        assertNotNull(optional.getAsJsonObject("dh_pregen"), "dh block still built");
    }
}
