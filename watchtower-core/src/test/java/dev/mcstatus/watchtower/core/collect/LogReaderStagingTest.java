package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.collect.log.StderrBootMerger;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * R53 T6: the scanners that read a log with a staging object in scope report unreadable bytes as a collection
 * warning, once per file, instead of dropping the count. Fixture: samples/collect/bad-bytes.
 */
class LogReaderStagingTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "bad-bytes");
    private static final Path SERVER = FIX.resolve("server");
    private static final Path LATEST = SERVER.resolve("logs").resolve("latest.log");

    private static JsonObject staging() {
        JsonObject s = new JsonObject();
        s.add("events", new JsonArray());
        s.add("optional", new JsonObject());
        return s;
    }

    private static List<String> warnings(JsonObject s) {
        List<String> out = new java.util.ArrayList<>();
        if (s.has("collection_warnings")) {
            for (var el : s.getAsJsonArray("collection_warnings")) {
                out.add(el.getAsString());
            }
        }
        return out;
    }

    @Test
    void startupProfileWarnsAboutBadBytes() throws Exception {
        JsonObject s = staging();
        JsonObject profile = StartupProfileScanner.scanLastBootFromLog(LATEST, null, s);
        assertEquals(30.2, profile.get("vanilla_done_sec").getAsDouble(), 0.05);
        assertEquals(1, warnings(s).size());
        assertTrue(warnings(s).get(0).contains("latest.log") && warnings(s).get(0).contains("3 unreadable"));
    }

    @Test
    void stderrMergerWarnsAboutBadBytes() {
        JsonObject s = staging();
        StderrBootMerger.Result r = StderrBootMerger.merge(SERVER.toAbsolutePath().normalize(), "logs/stderr.log", s);
        assertEquals(2, r.lines().size());
        assertEquals(1, warnings(s).size());
        assertTrue(warnings(s).get(0).contains("stderr.log"));
    }

    @Test
    void securityWarnsAboutBadBytesInCraftyAuditAndLogs() {
        JsonObject s = staging();
        // R60 counts only audit lines inside the window. The fixture line is stamped 2026-07-26, so the window
        // starts before it; a null window would mean the last 24 hours and the fixed stamp would fall outside.
        java.time.ZonedDateTime windowStart = java.time.ZonedDateTime.of(2026, 7, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC);
        JsonObject r = ExtrasCollector.collectSecurity(windowStart, FIX.resolve("crafty/logs/audit.log").toString(),
                List.of(LATEST.toString()), s);
        assertEquals(1, r.get("failed_crafty").getAsInt());
        assertEquals(1, warnings(s).stream().filter(w -> w.contains("audit.log")).count());
    }

    @Test
    void preCrashLogLinesWarnAboutBadBytes() {
        JsonObject s = staging();
        List<String> lines = PreCrashContextBuilder.readLogLines(LATEST, s);
        assertEquals(6, lines.size());
        assertEquals(1, warnings(s).size());
    }

    @Test
    void twoScannersOnOneFileWarnOnce() throws Exception {
        JsonObject s = staging();
        StartupProfileScanner.scanLastBootFromLog(LATEST, null, s);
        PreCrashContextBuilder.readLogLines(LATEST, s);
        assertEquals(1, warnings(s).size());
    }
}
