package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/** A log that fails mid-read gets neutral wording; "may not let it open" is only for a refused open. */
class LogScannerUnreadableTest {

    @TempDir
    Path tmp;

    @Test
    void corruptGzipGetsNeutralWordsNotTheOpenRefusedText() throws Exception {
        Path logs = Files.createDirectories(tmp.resolve("logs"));
        Files.write(logs.resolve("2026-01-01-1.log.gz"), "this is not gzip".getBytes(StandardCharsets.UTF_8));
        JsonObject s = new JsonObject();
        s.add("minecraft", new JsonObject());
        s.add("optional", new JsonObject());
        s.add("events", new JsonArray());

        LogScanner.scanLogs(tmp.toString(), s, 0, ReportConfig.builder().build());

        JsonArray w = s.getAsJsonArray("collection_warnings");
        assertEquals(1, w.size(), String.valueOf(w));
        String msg = w.get(0).getAsString();
        assertTrue(msg.contains("2026-01-01-1.log.gz"), msg);
        assertTrue(msg.contains("could not finish reading"), msg);
        assertFalse(msg.contains("may not let it open"), msg);
        assertFalse(msg.contains(tmp.toString()), msg);
    }

    @Test
    void logRotatedAwayMidScanAddsNoWarning() throws Exception {
        Path logs = Files.createDirectories(tmp.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "[01Jan2026 12:00:00] [Server thread/INFO]: hello\n");
        JsonObject s = new JsonObject();
        s.add("minecraft", new JsonObject());
        s.add("optional", new JsonObject());
        s.add("events", new JsonArray());
        dev.mcstatus.watchtower.core.collect.log.GzipLineReader.probeOpens(p -> {
            try {
                Files.deleteIfExists(p);
            } catch (java.io.IOException ignored) {
                // the open will fail either way
            }
        });
        try {
            LogScanner.scanLogs(tmp.toString(), s, 0, ReportConfig.builder().build());
        } finally {
            dev.mcstatus.watchtower.core.collect.log.GzipLineReader.probeOpens(null);
        }
        assertFalse(s.has("collection_warnings") && s.getAsJsonArray("collection_warnings").size() > 0,
                String.valueOf(s.get("collection_warnings")));
    }
}
