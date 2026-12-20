package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportPreset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R41: the CLI builders end in ReportConfig, which clamps LOOKBACK_HOURS to 1..720 like the running mod does. */
/** The DR builder passes LOOKBACK_MINUTES, not hours, so the hours clamp is exercised on the headless path only. */
class ReportConfigClampTest {

    @TempDir Path temp;

    @Test
    void headlessOptionIsClampedAndBeatsTheConf() throws Exception {
        Files.createDirectories(temp.resolve("watchtower"));
        Files.writeString(temp.resolve("watchtower").resolve("watchtower.conf"), "LOOKBACK_HOURS=9000\n", StandardCharsets.UTF_8);

        ReportConfig fromConf = HeadlessReportConfig.forPreset(temp, ReportPreset.QUICK, null, null, null,
                ServerLiveness.Liveness.UNKNOWN);
        // the preset always sets the hours, so a conf LOOKBACK_HOURS never reaches fromMap on this path
        assertEquals(6, fromConf.lookbackHours());

        assertEquals(720, HeadlessReportConfig.forPreset(temp, ReportPreset.QUICK, 100000, null, null,
                ServerLiveness.Liveness.UNKNOWN).lookbackHours());
        assertEquals(1, HeadlessReportConfig.forPreset(temp, ReportPreset.QUICK, 0, null, null,
                ServerLiveness.Liveness.UNKNOWN).lookbackHours());
    }

    @Test
    void drBuilderReadsTheConfAndForcesNonIncremental() throws Exception {
        Files.createDirectories(temp.resolve("watchtower"));
        Files.writeString(temp.resolve("watchtower").resolve("watchtower.conf"), "BACKUP_WARN_DAYS=4\n", StandardCharsets.UTF_8);
        ReportConfig c = DrReportConfig.forServer(temp, 90, null, ServerLiveness.Liveness.UNKNOWN);
        assertEquals(4, c.backupWarnDays());
        assertEquals("false", String.valueOf(c.incremental()));
    }
}
