package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** LL2 #8: very long log lines (NBT dumps) are cut before any regex scan, so one log cannot stall a report. */
class LogLineCapTest {

    @TempDir
    Path tmp;

    @Test
    void capKeepsShortLines() {
        String line = "x".repeat(100);
        assertSame(line, LogLineCap.cap(line));
    }

    @Test
    void capCutsLongLines() {
        assertEquals(LogLineCap.MAX, LogLineCap.cap("y".repeat(80_000)).length());
        assertEquals(4096, LogLineCap.MAX);
    }

    @Test
    void fullScanOfLongLinesIsFast() throws Exception {
        Path logs = Files.createDirectories(tmp.resolve("logs"));
        StringBuilder log = new StringBuilder();
        String nbt = "{Items:[" + "{id:\"minecraft:stone\",Count:1b,tag:{display:{Name:'a'}}},".repeat(1_500) + "]}";
        for (int i = 0; i < 25; i++) {
            log.append("[12:00:0").append(i % 10).append("] [Server thread/INFO] [jade/]: dump ").append(nbt).append('\n');
        }
        log.append("[12:01:00] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded?"
                + " Running 4012ms or 80 ticks behind\n");
        Files.writeString(logs.resolve("latest.log"), log, StandardCharsets.UTF_8);
        assertTrue(log.length() > 2_000_000);

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        long start = System.nanoTime();
        LogScanner.scanLogs(tmp.toString(), staging, 0, ReportConfig.builder().build());
        long ms = (System.nanoTime() - start) / 1_000_000;

        assertTrue(ms < 5_000, "scan took " + ms + " ms");
        JsonObject mc = staging.getAsJsonObject("minecraft");
        assertEquals(1, mc.get("cant_keep_up_count").getAsInt());
        assertEquals(25, mc.get("cut_lines").getAsInt());
    }
}
