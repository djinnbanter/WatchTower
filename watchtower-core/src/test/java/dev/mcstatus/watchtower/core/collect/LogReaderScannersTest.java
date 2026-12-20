package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbeTestAccess;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.collect.log.HostEventScannerTestAccess;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.collect.log.StderrBootMerger;
import dev.mcstatus.watchtower.core.collect.log.UptimeSummaryBuilder;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One scanner-level test per scanner moved onto {@code LogReader} (R53 T3). Fixture: samples/collect/bad-bytes. */
class LogReaderScannersTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "bad-bytes");
    private static final Path SERVER = FIX.resolve("server");
    private static final Path LATEST = SERVER.resolve("logs").resolve("latest.log");

    @Test
    void gzipLineReaderReadsPlainFileWithBadBytes() throws Exception {
        List<String> seen = new ArrayList<>();
        GzipLineReader.forEachLine(LATEST, (n, line) -> seen.add(line));
        assertEquals(6, seen.size());
    }

    @Test
    void hostEventFallbackFileReadsPastBadBytes() throws Exception {
        JsonObject staging = new JsonObject();
        List<String> lines = HostEventScannerTestAccess.readFallbackFile(LATEST, staging);
        assertEquals(6, lines.size());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }

    @Test
    void startupProfileScansFixtureWithBadBytes() throws Exception {
        JsonObject profile = StartupProfileScanner.scanLastBootFromLog(LATEST, null);
        assertEquals(30.2, profile.get("vanilla_done_sec").getAsDouble(), 0.05);
        assertNotNull(StartupProfileScanner.scan(LATEST));
    }

    @Test
    void stderrMergerKeepsLinesWithBadBytes() {
        StderrBootMerger.Result r = StderrBootMerger.merge(SERVER.toAbsolutePath().normalize(), "logs/stderr.log");
        assertEquals(1, r.sources().size());
        assertEquals(2, r.lines().size());
        assertTrue(r.lines().get(0).startsWith("[stderr] early fml"));
    }

    @Test
    void uptimeSummaryFindsCleanStopThroughBadBytes() {
        JsonObject s = UptimeSummaryBuilder.build(SERVER, null);
        assertEquals("clean", s.get("last_stop_kind").getAsString());
    }

    @Test
    void extrasSecurityCountsCraftyFailureThroughBadBytes() {
        JsonObject r = ExtrasCollector.collectSecurity(
                java.time.ZonedDateTime.parse("2026-07-26T00:00:00Z"),
                FIX.resolve("crafty/logs/audit.log").toString(), List.of(LATEST.toString()));
        assertEquals(1, r.get("failed_crafty").getAsInt());
    }

    @Test
    void kernelOomTailReadsPastBadBytes() throws Exception {
        List<String> lines = KernelOomProbeTestAccess.readTail(LATEST, 500);
        assertEquals(6, lines.size());
    }

    @Test
    void craftyAuditCountsStartThroughBadBytes() {
        JsonObject staging = new JsonObject();
        staging.add("events", new JsonArray());
        staging.add("optional", new JsonObject());
        CraftyCollector.scanCraftyAudit(staging, 0,
                ReportConfig.builder().craftyApp(FIX.resolve("crafty").toString()).build());
        assertEquals(1, staging.getAsJsonObject("optional").getAsJsonObject("panel_command_counts")
                .get("start").getAsInt());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("1 unreadable byte"));
    }

    @Test
    void opsTailScanCompletesWithBadBytes() throws Exception {
        OpsLogTailScanner.ScanResult r = OpsLogTailScanner.scanTail(
                SERVER.toString(), 100, 0, Instant.parse("2026-07-26T17:00:00Z"));
        assertNotNull(r);
        assertEquals(1, r.activityEvents().size());
        com.google.gson.JsonObject join = r.activityEvents().get(0);
        assertEquals("player_join", join.get("type").getAsString());
        assertEquals("Steve", join.get("detail").getAsString());
        assertEquals("2026-07-26T16:42:00Z", join.get("time").getAsString());
    }

    @Test
    void preCrashLogLinesSurviveBadBytes() {
        List<String> lines = PreCrashContextBuilder.readLogLines(LATEST);
        assertNotNull(lines);
        assertEquals(6, lines.size());
    }
}
