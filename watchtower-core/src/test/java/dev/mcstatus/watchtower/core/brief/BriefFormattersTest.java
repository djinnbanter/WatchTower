package dev.mcstatus.watchtower.core.brief;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pins the brief formatting sentences byte for byte. Written against the Java literals first, then kept
 * unchanged when the words moved to rulebook/text/brief.yaml.
 */
class BriefFormattersTest {

    private static JsonObject j(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static JsonArray ja(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    // ------------------------------------------------------------------ DH pieces

    @Test
    void dhEta() {
        assertEquals("~25h (estimated)", BriefFormatters.fmtDhEta(j("{\"pct\":50,\"cps\":2,\"total\":3600}"), null));
        assertEquals("~0h (estimated)", BriefFormatters.fmtDhEta(j("{\"pct\":99.9,\"cps\":0.5}"), null));
        assertEquals("1h 2m", BriefFormatters.fmtDhEta(j("{\"eta\":\"  1h 2m \"}"), null));
        assertEquals("", BriefFormatters.fmtDhEta(j("{\"pct\":50}"), null));
        assertEquals("", BriefFormatters.fmtDhEta(null, null));
    }

    @Test
    void dhProgressPieces() {
        assertEquals("12.346%", BriefFormatters.fmtDhPct(j("{\"pct\":12.3456}")));
        assertEquals("0.000%", BriefFormatters.fmtDhPct(j("{\"pct\":0}")));
        assertEquals("", BriefFormatters.fmtDhPct(j("{}")));
        assertEquals("", BriefFormatters.fmtDhPct(null));
        assertEquals("5/10 chunks", BriefFormatters.fmtDhRadius(j("{\"chunks\":5,\"total\":10}")));
        assertEquals("?/? chunks", BriefFormatters.fmtDhRadius(j("{}")));
        assertEquals("?/? chunks", BriefFormatters.fmtDhRadius(null));
        assertEquals(" (12.346% complete)", BriefFormatters.fmtDhProgressSuffix(j("{\"pct\":12.3456}")));
        assertEquals("", BriefFormatters.fmtDhProgressSuffix(j("{}")));
    }

    // ------------------------------------------------------------------ backups

    @Test
    void externalBackupLines() {
        assertEquals("Backup (external): SUCCESS (1.5 GB) | t1 | crafty",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"success\",\"size_gb\":1.5,"
                        + "\"last_at\":\"t1\",\"source\":\"crafty\"}")));
        assertEquals("Backup (external): SUCCESS | unknown",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"success\"}")));
        assertEquals("Backup (external): RUNNING | x | zipping",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"running\","
                        + "\"source\":\"x\",\"detail\":\"zipping\"}")));
        assertEquals("Backup (external): RUNNING",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"running\"}")));
        assertEquals("Backup (external): STALE (3d ago) | s",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"stale\","
                        + "\"age_days\":3.4,\"source\":\"s\"}")));
        assertEquals("Backup (external): STALE",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"success\",\"stale\":true}")));
        assertEquals("Backup (external): NOT FOUND — no heartbeat file or webhook yet",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"missing\"}")));
        assertEquals("Backup (external): FAILED | boom",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"failed\",\"detail\":\"boom\"}")));
        assertEquals("Backup (external): FAILED | ?",
                BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"failed\"}")));
        assertNull(BriefFormatters.fmtBackupLine(null, j("{\"configured\":false,\"status\":\"failed\"}")));
        assertNull(BriefFormatters.fmtBackupLine(null, j("{\"configured\":true,\"status\":\"other\"}")));
    }

    @Test
    void localBackupLines() {
        assertEquals("Backup: SUCCESS (2.0 GB) | t2",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"success\",\"size_gb\":2.0,\"time\":\"t2\"}")));
        assertEquals("Backup: SUCCESS | unknown", BriefFormatters.fmtBackupLine(j("{\"status\":\"success\"}")));
        assertEquals("Backup: NOT FOUND in 24h window (newest on disk: t3 (0.5 GB))",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"newest_on_disk\":\"t3\","
                        + "\"newest_size_gb\":0.5}")));
        assertEquals("Backup: NOT FOUND in 24h window (newest on disk: t3)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"newest_on_disk\":\"t3\"}")));
        assertEquals("Backup: NOT FOUND in 24h window — searched: /b (empty) (4 file(s) scanned)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"dir\":\"/b\",\"reason\":\"empty\","
                        + "\"files_seen\":4}")));
        assertEquals("Backup: NOT FOUND in 24h window — searched: /b (no matching archive suffix)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"dir\":\"/b\","
                        + "\"reason\":\"no_suffix_match\"}")));
        assertEquals("Backup: NOT FOUND in 24h window — searched: ? (no backup matching this server)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"reason\":\"no_server_match\"}")));
        assertEquals("Backup: NOT FOUND in 24h window — searched: /b (no backup in window) (0 file(s) scanned)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\",\"dir\":\"/b\",\"reason\":\"other\","
                        + "\"files_seen\":0}")));
        assertEquals("Backup: NOT FOUND in 24h window — searched: ? (no backup in window)",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"not_found\"}")));
        assertEquals("Backup: unconfigured — choose a folder in the dashboard Backups tab or set BACKUP_DIR in "
                + "watchtower/watchtower.conf", BriefFormatters.fmtBackupLine(j("{\"status\":\"unconfigured\"}")));
        assertEquals("Backup: STALE (3d ago) (1.2 GB) | /p/x",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"stale\",\"age_days\":2.6,\"size_gb\":1.2,"
                        + "\"path\":\"/p/x\"}")));
        assertEquals("Backup: STALE (1d ago) (0.7 GB) | ?",
                BriefFormatters.fmtBackupLine(j("{\"stale\":true,\"age_days\":1.2,\"size_gb\":0.1,"
                        + "\"newest_size_gb\":0.7}")));
        assertEquals("Backup: STALE | /q", BriefFormatters.fmtBackupLine(j("{\"status\":\"stale\",\"path\":\"/q\"}")));
        assertNull(BriefFormatters.fmtBackupLine(j("{\"status\":\"other\"}")));
        assertNull(BriefFormatters.fmtBackupLine(null));
    }

    @Test
    void bothBackupLinesJoinWithNewline() {
        assertEquals("Backup: SUCCESS | t2\nBackup (external): RUNNING",
                BriefFormatters.fmtBackupLine(j("{\"status\":\"success\",\"time\":\"t2\"}"),
                        j("{\"configured\":true,\"status\":\"running\"}")));
    }

    // ------------------------------------------------------------------ cpu, performance

    @Test
    void cpuLinesHostSources() {
        assertEquals(List.of("  Host utilization: 12% now | 21% avg over lookback (sysstat)"),
                BriefFormatters.fmtCpuLines(j("{\"host_cpu_pct_now\":12.4,\"host_cpu_pct_avg\":20.6,"
                        + "\"host_cpu_avg_source\":\"sar\"}")));
        assertEquals(List.of("  Host utilization: 21% avg over 5 report samples"),
                BriefFormatters.fmtCpuLines(j("{\"host_cpu_pct_avg\":20.6,\"host_cpu_avg_source\":\"state_samples\","
                        + "\"host_cpu_sample_count\":5}")));
        assertEquals(List.of("  Host utilization: 21% avg"),
                BriefFormatters.fmtCpuLines(j("{\"host_cpu_pct_avg\":20.6,\"host_cpu_avg_source\":\"state_samples\"}")));
        assertEquals(List.of("  Host utilization: unavailable (install sysstat or run reports on a schedule)"),
                BriefFormatters.fmtCpuLines(j("{}")));
        assertEquals(List.of(), BriefFormatters.fmtCpuLines(j("{\"host_cpu_avg_source\":\"sar\"}")));
    }

    @Test
    void cpuLinesJavaAndLoad() {
        assertEquals(List.of(
                        "  Host utilization: unavailable (install sysstat or run reports on a schedule)",
                        "  Java: ~1.3 cores avg since session start (126% of one CPU; 32% of 4 cores)"),
                BriefFormatters.fmtCpuLines(j("{\"java_cpu_cores_equiv\":1.26,\"java_cpu_pct_avg\":126.4,"
                        + "\"java_cpu_pct_of_machine\":31.6,\"cpu_count\":4}")));
        assertEquals(List.of(
                        "  Host utilization: unavailable (install sysstat or run reports on a schedule)",
                        "  Java: ~1.3 cores avg since session start (126% of one CPU)"),
                BriefFormatters.fmtCpuLines(j("{\"java_cpu_cores_equiv\":1.26,\"java_cpu_pct_avg\":126.4}")));
        assertEquals(List.of(
                        "  Host utilization: unavailable (install sysstat or run reports on a schedule)",
                        "  Load (queue depth, not %): 1.23, 2.50, 3.46 on 4 cores — ~0.3 runnable jobs/core",
                        "  (Load counts waiting processes; utilization is % of CPU time spent working.)"),
                BriefFormatters.fmtCpuLines(j("{\"load_avg\":[1.234,2.5,3.456],\"cpu_count\":4,"
                        + "\"load_1m_per_core\":0.31}")));
        assertEquals(List.of(
                        "  Host utilization: unavailable (install sysstat or run reports on a schedule)",
                        "  Load (queue depth, not %): 1.00, 2.00, 3.00",
                        "  (Load counts waiting processes; utilization is % of CPU time spent working.)"),
                BriefFormatters.fmtCpuLines(j("{\"load_avg\":[1,2,3]}")));
    }

    @Test
    void tickHealth() {
        assertEquals("unknown", BriefFormatters.fmtTickHealth(null));
        assertEquals("OK (<50 ms)", BriefFormatters.fmtTickHealth(50.0));
        assertEquals("DEGRADED (>50 ms)", BriefFormatters.fmtTickHealth(50.1));
        assertEquals("DEGRADED (>50 ms)", BriefFormatters.fmtTickHealth(100.0));
        assertEquals("CRITICAL (>100 ms)", BriefFormatters.fmtTickHealth(100.1));
    }

    @Test
    void ingamePerformance() {
        JsonObject mc = j("{\"tps\":{\"overworld\":{\"tps\":19.876,\"mspt\":42.4},\"peak_mspt_24h\":88.5,"
                + "\"peak_mspt_24h_source\":\"spark\",\"source\":\"native\"}}");
        JsonObject optional = j("{\"watchtower_native\":{"
                + "\"session_mspt\":{\"min\":3.2,\"max\":90.4,\"p95\":70},"
                + "\"heap_mb\":{\"used\":1024,\"max\":4096},"
                + "\"dimensions\":[{\"id\":\"minecraft:overworld\"},"
                + "{\"id\":\"minecraft:the_nether\",\"mspt\":5.5,\"entities\":10,\"chunks\":20},"
                + "{\"id\":\"custom\"},{\"id\":\"\"}],"
                + "\"players\":[{\"name\":\"a\",\"ping\":10},{\"name\":\"b\"},{\"name\":\"c\",\"ping\":3},"
                + "{\"name\":\"d\",\"ping\":4},{\"name\":\"e\",\"ping\":5},{\"name\":\"f\",\"ping\":6}]}}");
        assertEquals(List.of(
                        "  TPS (overworld): 19.88  |  MSPT: 42 ms now  |  24h peak MSPT: 89 ms (spark)",
                        "  Tick health: OK (<50 ms)",
                        "  Source: native",
                        "  Session MSPT: min 3 ms | max 90 ms | p95 70 ms",
                        "  Java heap: 1024 MB used / 4096 MB max",
                        "  the_nether: MSPT 6 ms | entities 10 | chunks 20",
                        "  custom: MSPT 0 ms | entities ? | chunks ?",
                        "  Online: a (10 ms), b (? ms), c (3 ms), d (4 ms), e (5 ms) +1 more"),
                BriefFormatters.fmtIngamePerformance(mc, optional));
        assertEquals(List.of(
                        "  TPS (overworld): 20.00",
                        "  Source: unknown"),
                BriefFormatters.fmtIngamePerformance(j("{\"tps\":{\"overworld\":{\"tps\":20}}}"), null));
        assertEquals(List.of(
                        "  24h peak MSPT: 60 ms",
                        "  Source: unknown"),
                BriefFormatters.fmtIngamePerformance(j("{\"tps\":{\"peak_mspt_24h\":60}}"), null));
        assertEquals(List.of("  Tick health: DEGRADED (>50 ms)", "  Source: x"),
                BriefFormatters.fmtIngamePerformance(j("{\"tps\":{\"overworld\":{\"mspt\":70},\"source\":\"x\"}}"), null)
                        .subList(1, 3));
        assertEquals(List.of(), BriefFormatters.fmtIngamePerformance(j("{}"), null));
        assertEquals(List.of("  Online: solo (1 ms)"),
                BriefFormatters.fmtIngamePerformance(j("{\"tps\":{}}"),
                        j("{\"watchtower_native\":{\"players\":[{\"name\":\"solo\",\"ping\":1}]}}")).subList(1, 2));
    }

    @Test
    void trendMaturity() {
        assertEquals("  Trends: warming up (2 TPS / 1 CPU samples — run again or /watchtower schedule set 60)",
                BriefFormatters.fmtTrendMaturityLine(j("{\"cpu_sample_count\":1,\"tps_sample_count\":2}")));
        assertEquals("  Trends: warming up (0 TPS / 0 CPU samples — run again or /watchtower schedule set 60)",
                BriefFormatters.fmtTrendMaturityLine(j("{}")));
        assertNull(BriefFormatters.fmtTrendMaturityLine(j("{\"cpu_sample_count\":3,\"tps_sample_count\":10}")));
        assertNull(BriefFormatters.fmtTrendMaturityLine(null));
    }

    // ------------------------------------------------------------------ log errors

    @Test
    void logErrorsGlance() {
        String long60 = "m".repeat(60);
        assertEquals("  Log errors: " + "m".repeat(50) + " (3x) | short (1x) | ? (0x)",
                BriefFormatters.fmtLogErrorsGlance(j("{\"log_errors\":{\"top\":[{\"message\":\"" + long60
                        + "\",\"count\":3},{\"message\":\"short\",\"count\":1},{},{\"message\":\"x\"}]}}")));
        assertNull(BriefFormatters.fmtLogErrorsGlance(j("{\"log_errors\":{\"top\":[]}}")));
        assertNull(BriefFormatters.fmtLogErrorsGlance(j("{}")));
    }

    @Test
    void logErrorsLine() {
        String long70 = "n".repeat(70);
        assertEquals("  Log errors: 2 ERROR, 1 FATAL in window (top: " + "n".repeat(60) + " x4)",
                BriefFormatters.fmtLogErrorsLine(j("{\"log_errors\":{\"error\":2,\"fatal\":1,\"top\":[{\"message\":\""
                        + long70 + "\",\"count\":4}]}}")));
        assertEquals("  Log errors: 0 ERROR, 3 FATAL in window",
                BriefFormatters.fmtLogErrorsLine(j("{\"log_errors\":{\"fatal\":3}}")));
        assertEquals("  Log errors: 1 ERROR, 0 FATAL in window (top:  x0)",
                BriefFormatters.fmtLogErrorsLine(j("{\"log_errors\":{\"error\":1,\"top\":[{}]}}")));
        assertNull(BriefFormatters.fmtLogErrorsLine(j("{\"log_errors\":{}}")));
        assertNull(BriefFormatters.fmtLogErrorsLine(j("{}")));
    }

    @Test
    void loadAttribution() {
        assertEquals("  Load attribution: likely pregen (DH active, 0 players at worst lag)",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"likely_pregen\","
                        + "\"dh_pregen_active\":true}}")));
        assertEquals("  Load attribution: likely background load (no players at worst lag)",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"likely_pregen\","
                        + "\"dh_pregen_active\":false}}")));
        assertEquals("  Load attribution: likely gameplay (players online at worst lag)",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"likely_gameplay\"}}")));
        assertEquals("  Load attribution: mixed (DH pregen and players during lag)",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"mixed\"}}")));
        assertEquals("  Load attribution: unknown",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"concurrent_at_worst_lag\":2}}")));
        assertEquals("  Load attribution: foo (3 players at worst lag)",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"foo\","
                        + "\"concurrent_at_worst_lag\":3}}")));
        assertEquals("  Load attribution: foo",
                BriefFormatters.fmtLoadAttributionLine(j("{\"load_attribution\":{\"verdict\":\"foo\"}}")));
        assertNull(BriefFormatters.fmtLoadAttributionLine(j("{}")));
        assertNull(BriefFormatters.fmtLoadAttributionLine(null));
    }

    // ------------------------------------------------------------------ storage, disk, security, bandwidth

    @Test
    void storageLine() {
        assertEquals("  World size: 12 GB / +6 MB since last report / -3 MB 24h est. / logs 7 MB",
                BriefFormatters.fmtStorageLine(j("{\"storage\":{\"world_gb\":12.4,\"delta_mb_since_last\":5.5,"
                        + "\"delta_mb_24h\":-3.2,\"logs_mb\":7.2}}")));
        assertEquals("  World size: 1 GB", BriefFormatters.fmtStorageLine(j("{\"storage\":{\"world_gb\":0.6}}")));
        assertEquals("  World size: 1 GB / +0 MB since last report / +-0 MB 24h est.",
                BriefFormatters.fmtStorageLine(j("{\"storage\":{\"world_gb\":1,\"delta_mb_since_last\":0,"
                        + "\"delta_mb_24h\":-0.0}}")));
        assertNull(BriefFormatters.fmtStorageLine(j("{\"storage\":{}}")));
        assertNull(BriefFormatters.fmtStorageLine(j("{}")));
    }

    @Test
    void diskIoLine() {
        assertEquals("  Disk I/O: 55% util, 3 ms await (sda)",
                BriefFormatters.fmtDiskIoLine(j("{\"disk_io\":{\"device\":\"sda\",\"util_pct\":55.2,\"await_ms\":2.5}}")));
        assertEquals("  Disk I/O: 120 tps (sda, sar)",
                BriefFormatters.fmtDiskIoLine(j("{\"disk_io\":{\"device\":\"sda\",\"tps\":120.4}}")));
        assertEquals("  Disk I/O: 1 tps (?, sar)", BriefFormatters.fmtDiskIoLine(j("{\"disk_io\":{\"tps\":1}}")));
        assertNull(BriefFormatters.fmtDiskIoLine(j("{\"disk_io\":{\"util_pct\":5}}")));
        assertNull(BriefFormatters.fmtDiskIoLine(j("{}")));
    }

    @Test
    void securityLine() {
        assertEquals("  Failed logins: SSH 1  |  Crafty 2  |  MC 3 (window)  |  Unique IPs: 4 (1 private, 3 public)",
                BriefFormatters.fmtSecurityLine(j("{\"security\":{\"failed_ssh\":1,\"failed_crafty\":2,\"failed_mc\":3,"
                        + "\"unique_ip_count\":4,\"private_ip_count\":1,\"public_ip_count\":3}}")));
        assertEquals("  Failed logins: SSH 0  |  Crafty 0  |  MC 0 (window)  |  Unique IPs: 0 (0 private, 0 public)",
                BriefFormatters.fmtSecurityLine(j("{\"security\":{}}")));
        assertNull(BriefFormatters.fmtSecurityLine(j("{}")));
    }

    @Test
    void bandwidthLine() {
        assertEquals("  Interface: eth0  |  Rx 5 MB / Tx 8 MB since last run",
                BriefFormatters.fmtBandwidthLine(j("{\"bandwidth\":{\"interface\":\"eth0\",\"rx_mb_since_last\":4.6,"
                        + "\"tx_mb_since_last\":7.5}}")));
        assertEquals("  Interface: ?", BriefFormatters.fmtBandwidthLine(j("{\"bandwidth\":{}}")));
        assertNull(BriefFormatters.fmtBandwidthLine(j("{}")));
    }

    // ------------------------------------------------------------------ evidence, window, status

    @Test
    void evidenceLine() {
        assertEquals(List.of("    source: f.log:5", "    > hi"),
                BriefFormatters.fmtEvidenceLine(j("{\"file\":\"f.log\",\"line\":5,\"quote\":\"  hi  \"}")));
        assertEquals(List.of("    source: ?"), BriefFormatters.fmtEvidenceLine(j("{\"quote\":\"   \"}")));
        assertEquals(List.of("    source: g", "    > " + "q".repeat(240)),
                BriefFormatters.fmtEvidenceLine(j("{\"file\":\"g\",\"quote\":\"" + "q".repeat(300) + "\"}")));
    }

    @Test
    void windowLine() {
        assertEquals("Window: incremental since t9 (cap 12h)",
                BriefFormatters.fmtWindowLine(j("{\"incremental\":true,\"window_start\":\"t9\",\"lookback_hours\":12}")));
        assertEquals("Window: full 24h since t9", BriefFormatters.fmtWindowLine(j("{\"window_start\":\"t9\"}")));
        assertEquals("Window: last 24h", BriefFormatters.fmtWindowLine(j("{}")));
        assertEquals("Window: last 48h", BriefFormatters.fmtWindowLine(j("{\"lookback_hours\":48}")));
    }

    @Test
    void statusNote() {
        JsonArray hist = ja("[{\"id\":\"b\",\"historical\":true},{\"id\":\"a\",\"historical\":true},"
                + "{\"id\":\"a\",\"historical\":true}]");
        assertEquals("Server running normally; WARNING from historical items (a, b).",
                BriefFormatters.buildStatusNote("warning", "ok", hist));
        assertEquals("Overall warning; current session status is critical.",
                BriefFormatters.buildStatusNote("warning", "critical", hist));
        assertEquals("Overall warning; current session status is ok.",
                BriefFormatters.buildStatusNote("warning", "ok", ja("[]")));
        assertEquals("", BriefFormatters.buildStatusNote("ok", "ok", hist));
    }

    @Test
    void playersLine() {
        assertEquals("Players: 0 online", BriefFormatters.fmtPlayersLine(null));
        assertEquals("Players: 0 online", BriefFormatters.fmtPlayersLine(j("{}")));
        assertEquals("Players: 0 online",
                BriefFormatters.fmtPlayersLine(j("{\"players_online_now\":2,\"players_online_names\":[]}")));
        assertEquals("Players: 2 online (Ann, Bob)",
                BriefFormatters.fmtPlayersLine(j("{\"players_online_now\":2,\"players_online_names\":[\"Ann\",\"Bob\"]}")));
    }

    // ------------------------------------------------------------------ startup

    @Test
    void startupNoiseLine() {
        String tail = " (informational; client-class lines = client code blocked on dedicated server — usually harmless)";
        assertEquals("Startup noise: 3 recipe errors, 2 registry warnings, 1 loot parse errors" + tail,
                BriefFormatters.fmtStartupNoiseLine(j("{\"startup_warnings\":[{\"id\":\"recipe_parse\",\"count\":3},"
                        + "{\"id\":\"registry_missing\",\"count\":2},{\"id\":\"loot_parse\",\"count\":1},"
                        + "{\"id\":\"client_on_server\",\"count\":9}]}")));
        assertEquals("Startup noise: 4 postprocessing warnings, 5 client-class warnings, 6 some other" + tail,
                BriefFormatters.fmtStartupNoiseLine(j("{\"startup_warnings\":[{\"id\":\"postprocessing_spam\","
                        + "\"count\":4},{\"id\":\"zero\",\"count\":0},{\"id\":\"client_on_server\",\"count\":5},"
                        + "{\"id\":\"some_other\",\"count\":6}]}")));
        assertNull(BriefFormatters.fmtStartupNoiseLine(j("{\"startup_warnings\":[]}")));
        assertNull(BriefFormatters.fmtStartupNoiseLine(j("{\"startup_warnings\":[{\"id\":\"x\",\"count\":0}]}")));
        assertNull(BriefFormatters.fmtStartupNoiseLine(j("{}")));
    }

    @Test
    void startupProfileLine() {
        String profile = "{\"startup_profile\":{\"total_sec\":95.4,\"slowest\":[{\"phase\":\"mods\",\"sec\":40.2}],"
                + "\"phases\":[{\"id\":\"mods\",\"label\":\"Mod Loading\"}],\"warnings\":[1,2]}}";
        assertEquals("Boot 95s — slowest phase: mod loading (40s). 2 non-blocking warnings.",
                BriefFormatters.fmtStartupProfileLine(j(profile)));
        assertEquals("Boot 95s — slowest phase: mods (40s). 1 non-blocking warning.",
                BriefFormatters.fmtStartupProfileLine(j("{\"startup_profile\":{\"total_sec\":95.4,"
                        + "\"slowest\":[{\"phase\":\"mods\",\"sec\":40.2}],"
                        + "\"errors\":[{\"blocking\":false},{\"blocking\":true}]}}")));
        assertEquals("Boot 95s.", BriefFormatters.fmtStartupProfileLine(j("{\"startup_profile\":{\"total_sec\":95.4}}")));
        assertEquals("Boot 3s. 3 non-blocking warnings.",
                BriefFormatters.fmtStartupProfileLine(j("{\"startup_profile\":{\"total_sec\":3,\"warnings\":[1,2,3]}}")));
        assertNull(BriefFormatters.fmtStartupProfileLine(j("{\"startup_profile\":{}}")));
        assertNull(BriefFormatters.fmtStartupProfileLine(j("{}")));
    }

    @Test
    void caCrashOneLiners() {
        assertEquals("Mixin failed while loading mymod.", ca("mod_load_mixin", "mymod"));
        assertEquals("Mixin config failed to initialise.", ca("mod_load_mixin", null));
        assertEquals("Mixin conflict involving mymod.", ca("mod_load_mixin_conflict", "mymod"));
        assertEquals("Mixin conflict between mods.", ca("mod_load_mixin_conflict", null));
        assertEquals("Duplicate mods found — remove the extra jar.", ca("mod_load_duplicate", "mymod"));
        assertEquals("Corrupt SERVER config for mymod.", ca("mod_load_config", "mymod"));
        assertEquals("Corrupt SERVER config detected.", ca("mod_load_config", null));
        assertEquals("Invalid resource location blocked load.", ca("mod_load_asset", null));
        assertEquals("Missing dependency or language provider for mymod.", ca("mod_load_dependency", "mymod"));
        assertEquals("Missing dependency or language provider.", ca("mod_load_dependency", null));
        assertEquals("Worldgen feature order cycle — check datapacks.", ca("mod_load_worldgen", null));
        assertEquals("Compatibility issue with mymod.", ca("mod_load_compat", "mymod"));
        assertEquals("Mod compatibility issue.", ca("mod_load_compat", null));
        assertEquals("Mod ecosystem version mismatch (Create/Railways or similar).", ca("mod_load_ecosystem", null));
        assertEquals("KubeJS / script datapack failed to parse.", ca("mod_load_script", null));
        assertEquals("A jar needs a newer Java than the server runs.", ca("platform_mismatch", null));
        assertEquals("A file is locked by another process (close extra server instances).", ca("env_lock", null));
        assertEquals("Mixin failed while loading sus.",
                BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[{\"failure_kind\":\"mod_load_mixin\","
                        + "\"suspect_mod_id\":\"sus\"}]}")));
        assertNull(ca("unknown_kind", null));
        assertEquals("Security: denylisted mod present — remove immediately.",
                BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[],\"security_flags\":[1]}")));
        assertEquals("Corrupt mod jar detected — re-download the jar (do not auto-delete).",
                BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[],\"mod_forensics\":{\"corrupt_jars\":[1]}}")));
        assertEquals("Broken SERVER config file detected — fix or delete it manually.",
                BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[],\"config_health\":[1]}")));
        assertEquals("Note: one or more MCreator-generated mods are installed (informational).",
                BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[],\"mods\":[{\"is_mcreator\":true}]}")));
        assertNull(BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[],\"mods\":[{\"is_mcreator\":false}]}")));
        assertNull(BriefFormatters.fmtCaCrashOneLiner(null));
    }

    private static String ca(String kind, String primary) {
        String pm = primary == null ? "" : ",\"primary_mod_id\":\"" + primary + "\"";
        return BriefFormatters.fmtCaCrashOneLiner(j("{\"crash_summaries\":[{\"failure_kind\":\"" + kind + "\"" + pm + "}]}"));
    }

    // ------------------------------------------------------------------ mods

    @Test
    void modChangesLine() {
        assertEquals("Mods: 12 jar(s) (mod ID baseline expanded: +4 tracked; see MODS section)",
                BriefFormatters.fmtModChangesLine(j("{\"mod_changes\":{\"baseline_refresh\":true,\"added_count\":4}}"), 12));
        assertEquals("Mods: 5 jar(s) (+a, +b, -c)",
                BriefFormatters.fmtModChangesLine(j("{\"mod_changes\":{\"added\":[\"a\",\"b\"],\"removed\":[\"c\"]}}"), 5));
        assertEquals("Mods: 5 jar(s) (+a1, +a2, +a3, +a4, +a5, +a6, +a7, +a8, +2 more)",
                BriefFormatters.fmtModChangesLine(j("{\"mod_changes\":{\"added\":[\"a1\",\"a2\",\"a3\",\"a4\",\"a5\","
                        + "\"a6\",\"a7\",\"a8\",\"a9\",\"a10\"]}}"), 5));
        assertEquals("Mods: 5 jar(s) (+a1, +a2, +a3, +a4, +a5, +a6, -r1, -r2, -2 more)",
                BriefFormatters.fmtModChangesLine(j("{\"mod_changes\":{\"added\":[\"a1\",\"a2\",\"a3\",\"a4\",\"a5\","
                        + "\"a6\"],\"removed\":[\"r1\",\"r2\",\"r3\",\"r4\"]}}"), 5));
        assertNull(BriefFormatters.fmtModChangesLine(j("{\"mod_changes\":{\"added\":[],\"removed\":[]}}"), 5));
        assertNull(BriefFormatters.fmtModChangesLine(j("{}"), 5));
    }

    @Test
    void collectionWarningsNote() {
        assertEquals("(2 collection warning(s))\n  a\n  b",
                BriefFormatters.fmtCollectionWarningsNote(j("{\"collection_warnings\":[\"a\",\"b\"]}")));
        assertNull(BriefFormatters.fmtCollectionWarningsNote(j("{\"collection_warnings\":[]}")));
        assertNull(BriefFormatters.fmtCollectionWarningsNote(null));
    }

    @Test
    void collectionWarningsNoteListsOneWarning() {
        String note = BriefFormatters.fmtCollectionWarningsNote(
                j("{\"collection_warnings\":[\"latest.log could not be read\"]}"));
        assertEquals("(1 collection warning(s))\n  latest.log could not be read", note);
    }

    @Test
    void collectionWarningsNoteSkipsEntriesThatAreNotUsableStrings() {
        String note = BriefFormatters.fmtCollectionWarningsNote(j("{\"collection_warnings\":[null,{\"a\":1},42,"
                + "\"   \",\"\",\"good one\",[\"x\"],\"good two\"]}"));
        assertEquals("(2 collection warning(s))\n  good one\n  good two", note);
        assertNull(BriefFormatters.fmtCollectionWarningsNote(
                j("{\"collection_warnings\":[null,{\"a\":1},42,\"  \"]}")));
        String capped = BriefFormatters.fmtCollectionWarningsNote(j("{\"collection_warnings\":[null,\"w1\",\"w2\","
                + "\"w3\",7,\"w4\",\"w5\",\"w6\"]}"));
        assertEquals("(6 collection warning(s))\n  w1\n  w2\n  w3\n  w4\n  w5\n...and 1 more in the facts file", capped);
    }

    @Test
    void collectionWarningsNoteKeepsEachWarningOnOneLine() {
        String note = BriefFormatters.fmtCollectionWarningsNote(
                j("{\"collection_warnings\":[\"  first\\nsecond\\r\\n\\t third  \"]}"));
        assertEquals("(1 collection warning(s))\n  first second third", note);
    }

    @Test
    void collectionWarningsNoteCapsAtFiveAndCountsTheRest() {
        String note = BriefFormatters.fmtCollectionWarningsNote(j("{\"collection_warnings\":[\"w1\",\"w2\",\"w3\","
                + "\"w4\",\"w5\",\"w6\",\"w7\"]}"));
        assertEquals("(7 collection warning(s))\n  w1\n  w2\n  w3\n  w4\n  w5\n...and 2 more in the facts file", note);
        String exactlyFive = BriefFormatters.fmtCollectionWarningsNote(
                j("{\"collection_warnings\":[\"w1\",\"w2\",\"w3\",\"w4\",\"w5\"]}"));
        assertEquals("(5 collection warning(s))\n  w1\n  w2\n  w3\n  w4\n  w5", exactlyFive);
    }

    @Test
    void modLogErrorsGlance() {
        assertEquals("  Mod errors: Client-only warnings 7x (usually safe) | Nice Name 3x | other 2x",
                BriefFormatters.fmtModLogErrorsGlance(j("{\"mod_log_errors\":[{\"mod_id\":\"client_noise\",\"total\":7},"
                        + "{\"mod_id\":\"x\",\"display_name\":\"Nice Name\",\"total\":3},"
                        + "{\"mod_id\":\"other\",\"total\":2},{}, {\"mod_id\":\"fourth\",\"total\":1}]}")));
        assertNull(BriefFormatters.fmtModLogErrorsGlance(j("{\"mod_log_errors\":[]}")));
        assertNull(BriefFormatters.fmtModLogErrorsGlance(j("{}")));
    }

    @Test
    void modsSection() {
        assertEquals(List.of("MODS", "-".repeat(40), "  2 mod ID(s) (5 jar(s) in mods/):", "  a  1.0", "  b  ?", ""),
                BriefFormatters.fmtModsSection(j("{\"mods\":[{\"id\":\"a\",\"version\":\"1.0\"},{\"id\":\"b\"}]}"), 5));
        assertEquals(List.of("MODS", "-".repeat(40), "  1 mod ID(s) installed:", "  ?  ?", ""),
                BriefFormatters.fmtModsSection(j("{\"mods\":[{}]}"), null));
        assertEquals(List.of(), BriefFormatters.fmtModsSection(j("{\"mods\":[]}"), 1));
        assertEquals(List.of(), BriefFormatters.fmtModsSection(null, 1));
    }

    @Test
    void modLogHealthSection() {
        String label = ModErrorCategory.RECIPE_MISSING_ITEM.briefLabel();
        assertEquals(List.of(
                        "MOD LOG HEALTH",
                        "-".repeat(40),
                        "  Nice: 5 (2 " + label + ", 3 weird key)",
                        "    > boom",
                        "  other: 1",
                        "  See RECOMMENDED ACTIONS for fix guidance.",
                        ""),
                BriefFormatters.fmtModLogHealthSection(j("{\"mod_log_errors\":[{\"mod_id\":\"m\","
                        + "\"display_name\":\"Nice\",\"total\":5,\"by_category\":{\"recipe_missing_item\":2,"
                        + "\"weird_key\":3},\"sample_line\":\"boom\"},{\"mod_id\":\"other\",\"total\":1}]}")));
        assertEquals(List.of(
                        "MOD LOG HEALTH",
                        "-".repeat(40),
                        "  client_noise: 4",
                        "    What: " + ModErrorCategory.CLIENT_ON_SERVER_WHAT,
                        "    Worry: " + ModErrorCategory.CLIENT_ON_SERVER_WORRY,
                        "    > cls",
                        "    See CLIENT-ONLY MODS ON SERVER for the mods this may come from.",
                        "  See RECOMMENDED ACTIONS for fix guidance.",
                        ""),
                BriefFormatters.fmtModLogHealthSection(j("{\"mod_log_errors\":[{\"mod_id\":\"client_noise\","
                        + "\"total\":4,\"sample_line\":\"cls\"}]}")));
        assertEquals(List.of(), BriefFormatters.fmtModLogHealthSection(j("{\"mod_log_errors\":[]}")));
    }

    @Test
    void modRecommendationActions() {
        JsonObject optional = j("{\"mod_recommendations\":["
                + "{\"mod_id\":\"low\",\"severity\":\"info\",\"fix\":\"skip\"},"
                + "{\"mod_id\":\"m\",\"display_name\":\"Nice\",\"severity\":\"warning\",\"fix\":\"do x\",\"count\":2,"
                + "\"by_category\":{\"weird_key\":2},\"sample_line\":\"s\",\"install_hint\":\"h\"},"
                + "{\"mod_id\":\"c\",\"severity\":\"critical\",\"why\":\"because\",\"install_hint\":\"because\"},"
                + "{\"mod_id\":\"nofix\",\"severity\":\"critical\"}]}");
        assertEquals(List.of(
                        "  - [c] ",
                        "    Fix: because",
                        "  - [m] 2 error(s) (2 weird key)",
                        "    Fix: do x",
                        "    > s",
                        "    Hint: h"),
                BriefFormatters.fmtModRecommendationActions(optional, 5));
        assertEquals(List.of("  - [c] ", "    Fix: because"), BriefFormatters.fmtModRecommendationActions(optional, 1));
        assertEquals(List.of(), BriefFormatters.fmtModRecommendationActions(j("{}"), 3));
    }

    @Test
    void clientClassInfoAction() {
        assertEquals("  - Client-only class warnings (6x): usually safe on a healthy server. "
                        + "See CLIENT-ONLY MODS ON SERVER to reduce noise.",
                BriefFormatters.fmtClientClassInfoAction(j("{\"mod_log_errors\":[{\"mod_id\":\"a\",\"total\":1},"
                        + "{\"mod_id\":\"client_noise\",\"total\":6}]}")));
        assertNull(BriefFormatters.fmtClientClassInfoAction(j("{\"mod_log_errors\":[{\"mod_id\":\"client_noise\","
                + "\"total\":0}]}")));
        assertNull(BriefFormatters.fmtClientClassInfoAction(j("{}")));
    }

    @Test
    void clientOnlyModsSection() {
        JsonObject optional = j("{\"client_only_mods\":["
                + "{\"mod_id\":\"r1\",\"version\":\"1.0\",\"bucket\":\"likely_removable\",\"reason\":\"visual\"},"
                + "{\"mod_id\":\"k1\",\"bucket\":\"keep\",\"reason\":\"library\"},"
                + "{\"mod_id\":\"r2\",\"bucket\":\"likely_removable\"}],"
                + "\"client_only_mods_summary\":{\"client_warning_count\":9},"
                + "\"mods\":[{\"is_mcreator\":true},{\"is_mcreator\":true},{\"is_mcreator\":false}]}");
        assertEquals(List.of(
                        "CLIENT-ONLY MODS ON SERVER",
                        "-".repeat(40),
                        "  Client-class log warnings: 9 (usually harmless — see MOD LOG HEALTH)",
                        "  These mods look like mods for the game client. One that loads fine is not a problem:",
                        "",
                        "  For the game client (can stay; removing is optional):",
                        "    r1  1.0  — visual",
                        "    r2  ?  — ",
                        "",
                        "  Keep (libraries / uncertain):",
                        "    k1  — library",
                        "",
                        "  This list is a best guess. If you remove any, back up the server first and remove one at a time.",
                        "  Players can keep client mods in their own game.",
                        "  2 mod(s) appear MCreator-generated — higher support risk.",
                        ""),
                BriefFormatters.fmtClientOnlyModsSection(optional));
        assertEquals(List.of(
                        "CLIENT-ONLY MODS ON SERVER",
                        "-".repeat(40),
                        "  These mods look like mods for the game client. One that loads fine is not a problem:",
                        "",
                        "  For the game client (can stay; removing is optional):",
                        "    r  ?  — x",
                        "",
                        "  This list is a best guess. If you remove any, back up the server first and remove one at a time.",
                        "  Players can keep client mods in their own game.",
                        ""),
                BriefFormatters.fmtClientOnlyModsSection(j("{\"client_only_mods\":[{\"mod_id\":\"r\","
                        + "\"bucket\":\"likely_removable\",\"reason\":\"x\"}]}")));
        assertEquals(List.of(), BriefFormatters.fmtClientOnlyModsSection(j("{}")));
        assertEquals(List.of(), BriefFormatters.fmtClientOnlyModsSection(null));
    }

    // ------------------------------------------------------------------ footer, spark

    @Test
    void sourcePathsFooter() {
        assertEquals("Log and system sources on disk: /l | /c | /s",
                BriefFormatters.formatSourcePathsFooter(j("{\"source_paths\":{\"logs\":\"/l\",\"crash_reports\":\"/c\","
                        + "\"snapshot\":\"/s\",\"state\":\" \"}}")));
        assertEquals("Log and system sources on disk: /srv/logs/latest.log | /srv/crash-reports/",
                BriefFormatters.formatSourcePathsFooter(j("{\"server_dir\":\"/srv\"}")));
        assertEquals("Log and system sources on disk: logs/latest.log | crash-reports/",
                BriefFormatters.formatSourcePathsFooter(j("{\"server_dir\":\"[not detected]\"}")));
        assertEquals("Log and system sources on disk: logs/latest.log | crash-reports/",
                BriefFormatters.formatSourcePathsFooter(null));
        assertEquals("Log and system sources on disk: /srv/logs/latest.log | /srv/crash-reports/",
                BriefFormatters.formatSourcePathsFooter(j("{\"source_paths\":{},\"server_dir\":\"/srv\"}")));
    }

    /** AMP pack, 25 Nov 2026: the line named "Crafty audit.log" and journalctl on a server with neither. */
    @Test
    void sourcePathsFooterListsOnlySourcesThatExist() {
        String amp = BriefFormatters.formatSourcePathsFooter(j("{\"server_dir\":\"/srv\",\"panel\":\"amp\"}"));
        assertEquals("Log and system sources on disk: /srv/logs/latest.log | /srv/crash-reports/", amp);
        String crafty = BriefFormatters.formatSourcePathsFooter(j("{\"server_dir\":\"/srv\",\"panel\":\"crafty\"}"));
        assertEquals("Log and system sources on disk: /srv/logs/latest.log | /srv/crash-reports/ | Crafty audit.log",
                crafty);
        assertEquals("Log and system sources on disk: logs/latest.log | crash-reports/",
                BriefFormatters.formatSourcePathsFooter(j("{\"panel\":\"none\"}")));
    }

    @Test
    void sparkSection() {
        JsonObject facts = j("{\"optional\":{\"spark_profile\":{\"fresh\":true,"
                + "\"verdict\":{\"headline\":\"head\",\"summary\":\"sum\"},"
                + "\"mod_hints\":[{\"mod_id\":\"create\",\"pct\":18.4}],"
                + "\"context\":{\"tps_1m\":18.55,\"mspt_p95_1m\":70.4},"
                + "\"recommendations\":[{\"category\":\"workflow\",\"title\":\"skip\"},"
                + "{\"category\":\"mods\",\"title\":\"Title\",\"detail\":\"Detail\"}]}}}");
        assertEquals(List.of(
                        "",
                        "SPARK PROFILER",
                        "-".repeat(40),
                        "  head",
                        "  sum",
                        "  Server thread: create ~18% (TPS 18.6, MSPT p95 70ms)",
                        "  → Title: Detail",
                        "  Full report: open Spark tab in WatchTower dashboard",
                        "  Tip: /spark profiler stop --save-to-file — or drop .sparkprofile in watchtower/spark-upload/"),
                BriefFormatters.formatSparkSection(facts, 24));
    }

    @Test
    void sparkOneLiners() {
        assertEquals("Server thread: create ~18% (TPS 18.6, MSPT p95 70ms)",
                BriefFormatters.formatSparkOneLiner(j("{\"mod_hints\":[{\"mod_id\":\"create\",\"pct\":18.4}],"
                        + "\"context\":{\"tps_1m\":18.55,\"mspt_p95_1m\":70.4}}")));
        assertEquals("Server thread: create ~18% (TPS 20.0, MSPT p95 0ms)",
                BriefFormatters.formatSparkOneLiner(j("{\"mod_hints\":[{\"mod_id\":\"create\",\"pct\":18.4}]}")));
        assertEquals("Allocations: create ~18% of sample (TPS 19.0, MSPT p95 45ms at capture)",
                BriefFormatters.formatSparkOneLiner(j("{\"mode\":\"allocation\","
                        + "\"mod_hints\":[{\"mod_id\":\"create\",\"pct\":18.4}],"
                        + "\"context\":{\"tps_1m\":19,\"mspt_p95_1m\":45}}")));
        assertNull(BriefFormatters.formatSparkOneLiner(j("{\"mod_hints\":[]}")));
        assertNull(BriefFormatters.formatSparkOneLiner(null));
    }
}
