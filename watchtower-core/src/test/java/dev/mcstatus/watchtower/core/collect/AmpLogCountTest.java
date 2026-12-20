package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AMP server, 25 Nov 2026 (logs-2.zip): latest.log, seven dated logs, debug.log and five debug-N.log.gz. The debug
 * files repeat the same boots, so every log line was counted about twice and the brief said "minecraft 3601x".
 * The fixture is a small excerpt of one real boot; the layout is the real one.
 */
class AmpLogCountTest {

    @TempDir
    Path serverDir;

    private static String boot() throws Exception {
        try (InputStream in = AmpLogCountTest.class.getResourceAsStream("/amp-evidence/amp-boot-excerpt.log")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void gz(Path file, String text) throws Exception {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private Path ampLogs() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String boot = boot();
        Files.writeString(logs.resolve("latest.log"), boot, StandardCharsets.UTF_8);
        Files.writeString(logs.resolve("debug.log"), boot, StandardCharsets.UTF_8);
        for (int i = 1; i <= 3; i++) {
            gz(logs.resolve("2026-11-25-" + i + ".log.gz"), boot);
            gz(logs.resolve("debug-" + i + ".log.gz"), boot);
        }
        return logs;
    }

    private JsonObject scan() {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build(), ReportProgress.NOOP,
                Instant.now());
        return staging;
    }

    private static JsonObject row(JsonObject staging, String modId) {
        for (var el : staging.getAsJsonObject("optional").getAsJsonArray("mod_log_errors")) {
            JsonObject r = el.getAsJsonObject();
            if (modId.equals(r.get("mod_id").getAsString())) {
                return r;
            }
        }
        return null;
    }

    @Test
    void debugLogsThatRepeatTheNumberedLogsAreNotReadAgain() throws Exception {
        ampLogs();
        List<String> names = GzipLineReader.iterLogFiles(serverDir.toString(), 5, 0).stream()
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(4, names.size(), names.toString());
        assertTrue(names.contains("latest.log"));
        assertFalse(names.stream().anyMatch(n -> n.startsWith("debug")), names.toString());
    }

    @Test
    void everyLogLineIsCountedOnce() throws Exception {
        ampLogs();
        JsonObject staging = scan();
        JsonObject railways = row(staging, "railways");
        assertNotNull(railways, "the loot errors name railways, so railways is the owner");
        // 4 railways loot lines per boot, 4 boots (latest + three dated logs). Not 8 boots, and not the debug copies.
        assertEquals(16, railways.get("total").getAsInt());
    }

    @Test
    void debugLogIsStillReadWhenThereIsNoLatestLog() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("debug.log"), boot(), StandardCharsets.UTF_8);
        List<String> names = GzipLineReader.iterLogFiles(serverDir.toString(), 5, 0).stream()
                .map(p -> p.getFileName().toString()).toList();
        assertEquals(List.of("debug.log"), names);
    }

    @Test
    void lootErrorsAreCreditedToTheModInTheLine() throws Exception {
        ampLogs();
        JsonObject staging = scan();
        assertEquals(null, row(staging, "minecraft"), "vanilla is not the owner of a mod's missing registry key");
        assertNotNull(row(staging, "create_connected"));
        assertNotNull(row(staging, "createcasing"));
        assertEquals("loot_parse", row(staging, "railways").get("top_category").getAsString());
    }
}
