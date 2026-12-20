package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

/** Disconnect storm: leaves arrive newest file first, so the window must not assume time order. */
class LogScannerDisconnectStormTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS", Locale.ENGLISH);
    private static final ZonedDateTime BASE = ZonedDateTime.of(2026, 7, 21, 12, 0, 0, 0, ZoneId.systemDefault());

    @TempDir
    Path serverDir;

    private static String leave(int offsetSeconds, String name) {
        return "[" + BASE.plusSeconds(offsetSeconds).format(LOG_TS) + "] [Server thread/INFO]: " + name
                + " left the game\n";
    }

    private static JsonObject staging() {
        JsonObject s = new JsonObject();
        s.add("minecraft", new JsonObject());
        s.add("optional", new JsonObject());
        s.add("events", new JsonArray());
        return s;
    }

    /** One file per leave, the newest in latest.log, older ones as gz files with falling mtimes. */
    private int stormEvents(int... offsets) throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        int[] sorted = java.util.Arrays.stream(offsets).sorted().toArray();
        int n = sorted.length;
        Files.writeString(logs.resolve("latest.log"), leave(sorted[n - 1], "P" + (n - 1)), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(logs.resolve("latest.log"), FileTime.from(BASE.plusSeconds(sorted[n - 1]).toInstant()));
        for (int i = n - 2; i >= 0; i--) {
            Path gz = logs.resolve("2026-07-21-" + i + ".log.gz");
            try (var out = new GZIPOutputStream(Files.newOutputStream(gz))) {
                out.write(leave(sorted[i], "P" + i).getBytes(StandardCharsets.UTF_8));
            }
            Files.setLastModifiedTime(gz, FileTime.from(BASE.plusSeconds(sorted[i]).toInstant()));
        }
        JsonObject st = staging();
        LogScanner.scanLogs(serverDir.toString(), st, 0, ReportConfig.builder().build(), ReportProgress.NOOP,
                BASE.plusSeconds(1000).toInstant());
        int count = 0;
        for (var el : st.getAsJsonArray("events")) {
            if ("disconnect_storm".equals(el.getAsJsonObject().get("type").getAsString())) {
                count++;
            }
        }
        return count;
    }

    @Test
    void reverseOrderLeavesCountInWindow() throws Exception {
        assertEquals(1, stormEvents(0, 10, 20, 30, 40));
    }

    @Test
    void leavesNinetySecondsApartNoStorm() throws Exception {
        assertEquals(0, stormEvents(0, 90, 180, 270, 360));
    }

    @Test
    void stormEmittedOnce() throws Exception {
        assertEquals(1, stormEvents(0, 5, 10, 15, 20, 25, 30, 35, 40));
    }

    @Test
    void twoFilesNewestFirst() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), leave(30, "A") + leave(40, "B"), StandardCharsets.UTF_8);
        Path gz = logs.resolve("2026-07-21-1.log.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write((leave(0, "C") + leave(10, "D") + leave(20, "E")).getBytes(StandardCharsets.UTF_8));
        }
        Files.setLastModifiedTime(gz, FileTime.from(Instant.now().minusSeconds(600)));
        JsonObject st = staging();
        LogScanner.scanLogs(serverDir.toString(), st, 0, ReportConfig.builder().build(), ReportProgress.NOOP,
                BASE.plusSeconds(1000).toInstant());
        int count = 0;
        for (var el : st.getAsJsonArray("events")) {
            if ("disconnect_storm".equals(el.getAsJsonObject().get("type").getAsString())) {
                count++;
            }
        }
        assertEquals(1, count);
    }

    @Test
    void manyLeavesNinetySecondsApartStayFastAndQuiet() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            sb.append(leave(i * 90, "P" + i));
        }
        Files.writeString(logs.resolve("latest.log"), sb.toString(), StandardCharsets.UTF_8);
        JsonObject st = staging();
        // CPU time of this thread, not wall time: the scan runs on this thread only, and the gate runs
        // core tests in 4 processes, so wall time also counts waiting for a CPU. Same 2 s budget.
        java.lang.management.ThreadMXBean cpu = java.lang.management.ManagementFactory.getThreadMXBean();
        long t0 = cpu.getCurrentThreadCpuTime();
        LogScanner.scanLogs(serverDir.toString(), st, 0, ReportConfig.builder().build(), ReportProgress.NOOP,
                BASE.plusSeconds(20_000L * 90 + 1000).toInstant());
        long ms = (cpu.getCurrentThreadCpuTime() - t0) / 1_000_000;
        for (var el : st.getAsJsonArray("events")) {
            assertEquals(false, "disconnect_storm".equals(el.getAsJsonObject().get("type").getAsString()));
        }
        org.junit.jupiter.api.Assertions.assertTrue(ms < 2000, "took " + ms + " ms");
    }

    @Test
    void stormEvidenceInTimeOrderAcrossFiles() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(logs.resolve("latest.log"), leave(30, "A") + leave(40, "B"), StandardCharsets.UTF_8);
        Path gz = logs.resolve("2026-07-21-1.log.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write((leave(0, "C") + leave(10, "D") + leave(20, "E")).getBytes(StandardCharsets.UTF_8));
        }
        Files.setLastModifiedTime(gz, FileTime.from(Instant.now().minusSeconds(600)));
        JsonObject st = staging();
        LogScanner.scanLogs(serverDir.toString(), st, 0, ReportConfig.builder().build(), ReportProgress.NOOP,
                BASE.plusSeconds(1000).toInstant());
        JsonObject storm = null;
        for (var el : st.getAsJsonArray("events")) {
            if ("disconnect_storm".equals(el.getAsJsonObject().get("type").getAsString())) {
                storm = el.getAsJsonObject();
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(storm);
        JsonArray ev = storm.getAsJsonArray("evidence");
        assertEquals(5, ev.size());
        String prev = "";
        for (var e : ev) {
            String t = e.getAsJsonObject().get("time").getAsString();
            org.junit.jupiter.api.Assertions.assertTrue(prev.compareTo(t) <= 0, prev + " after " + t);
            prev = t;
        }
        assertEquals(storm.get("time").getAsString(), prev);
    }
}
