package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.ChunkyPregenScanner;
import dev.mcstatus.watchtower.core.collect.log.DhPregenScanner;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A corrupted log must show up as a collection warning, never as a clean report (R53 T3 fix 1). */
class LogScannerBadBytesTest {

    private static final Path SERVER = Path.of("..", "samples", "collect", "bad-bytes", "server");

    @TempDir
    Path tmp;

    private static JsonObject staging() {
        JsonObject s = new JsonObject();
        s.add("minecraft", new JsonObject());
        s.add("optional", new JsonObject());
        s.add("events", new JsonArray());
        return s;
    }

    private static int warningsMentioning(JsonObject staging, String needle) {
        if (!staging.has("collection_warnings")) {
            return 0;
        }
        JsonArray a = staging.getAsJsonArray("collection_warnings");
        int n = 0;
        for (var el : a) {
            if (el.getAsString().contains(needle)) {
                n++;
            }
        }
        return n;
    }

    @Test
    void mainScanWarnsAboutBadBytes() {
        JsonObject s = staging();
        LogScanner.scanLogs(SERVER.toString(), s, 0, ReportConfig.builder().build());
        assertEquals(1, warningsMentioning(s, "latest.log"));
        assertTrue(s.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }

    @Test
    void chunkyAndDhScansWarnOncePerFile() throws Exception {
        Path logs = Files.createDirectories(tmp.resolve("logs"));
        Files.copy(SERVER.resolve("logs").resolve("latest.log"), logs.resolve("latest.log"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(new byte[] {'o', 'k', (byte) 0x80, '\n'});
        }
        Files.write(logs.resolve("2026-07-25-1.log.gz"), bos.toByteArray());
        JsonObject s = staging();
        ChunkyPregenScanner.scanChunkyPregenLogs(tmp.toString(), s, 0, ReportConfig.builder().build());
        DhPregenScanner.scanDhPregenLogs(tmp.toString(), s, 0, ReportConfig.builder().build());
        assertEquals(1, warningsMentioning(s, "2026-07-25-1.log.gz"));
        assertEquals(1, warningsMentioning(s, "latest.log"));
    }
}
