package dev.mcstatus.watchtower.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportConfigTest {

    @Test
    void defaultsFromConfKeys() {
        ReportConfig c = ReportConfig.fromConf(WatchtowerConf.empty(), Map.of());
        assertEquals(Integer.parseInt(ConfKeys.LOOKBACK_HOURS.defaultValue()), c.lookbackHours());
        assertEquals(Boolean.parseBoolean(ConfKeys.INCREMENTAL.defaultValue()), c.incremental());
        assertEquals(Integer.parseInt(ConfKeys.BACKUP_WARN_DAYS.defaultValue()), c.backupWarnDays());
        assertEquals(Integer.parseInt(ConfKeys.BACKUP_STALE_HOURS.defaultValue()), c.backupStaleHours());
        assertEquals(Integer.parseInt(ConfKeys.DISK_FILL_LOOKBACK_HOURS.defaultValue()), c.diskFillLookbackHours());
        assertEquals(Integer.parseInt(ConfKeys.INCIDENT_STORY_LOOKBACK_HOURS.defaultValue()),
                c.incidentStoryLookbackHours());
        assertEquals(ReportConfig.fromMap(Map.of()).lookbackHours(), c.lookbackHours());
    }

    @Test
    void fromConfReadsTheConfAndInjectedNamesWin() {
        WatchtowerConf conf = WatchtowerConf.parse("LOOKBACK_HOURS=48\nBACKUP_WARN_DAYS=3\n");
        ReportConfig c = ReportConfig.fromConf(conf, Map.of("LOOKBACK_HOURS", "12", "SERVER_DIR", "/srv/mc"));
        assertEquals(12, c.lookbackHours());
        assertEquals(3, c.backupWarnDays());
        assertEquals("/srv/mc", c.serverDir());
    }

    @Test
    void lookbackClampedOnEveryPath() {
        // mod path: the value comes from the conf
        assertEquals(720, ReportConfig.fromConf(WatchtowerConf.parse("LOOKBACK_HOURS=5000\n"), Map.of()).lookbackHours());
        assertEquals(1, ReportConfig.fromConf(WatchtowerConf.parse("LOOKBACK_HOURS=0\n"), Map.of()).lookbackHours());
        // CLI path: the builders inject the option over the conf
        assertEquals(720, ReportConfig.fromConf(WatchtowerConf.empty(), Map.of("LOOKBACK_HOURS", "100000")).lookbackHours());
        assertEquals(1, ReportConfig.fromConf(WatchtowerConf.empty(), Map.of("LOOKBACK_HOURS", "-4")).lookbackHours());
        // the map entry point used by tests and fromEnvironment
        assertEquals(720, ReportConfig.fromMap(Map.of("LOOKBACK_HOURS", "9999")).lookbackHours());
        assertTrue(ReportConfig.fromMap(Map.of("LOOKBACK_HOURS", "168")).lookbackHours() == 168);
    }

    @Test
    void aCommaInAQuotedBackupPathSurvivesTheConf() {
        ReportConfig two = ReportConfig.fromConf(
                WatchtowerConf.parse("BACKUP_DIRS=\"D:\\a, b\",E:\\c\n"), Map.of());
        assertEquals(java.util.List.of("D:\\a, b", "E:\\c"), two.backupDirs());
        ReportConfig one = ReportConfig.fromConf(WatchtowerConf.parse("BACKUP_DIRS=\"D:\\a, b\"\n"), Map.of());
        assertEquals(java.util.List.of("D:\\a, b"), one.backupDirs());
        assertEquals(java.util.List.of("D:\\x", "E:\\y"),
                ReportConfig.fromConf(WatchtowerConf.parse("BACKUP_DIRS=D:\\x, E:\\y\n"), Map.of()).backupDirs());
        assertEquals(java.util.List.of("D:\\a, b", "E:\\c"),
                ReportConfig.fromMap(Map.of("BACKUP_DIRS", "\"D:\\a, b\",E:\\c")).backupDirs());
    }

    /** R52 T7a (D-87): a server that never set the key gets the new default, off. */
    @Test
    void modMutateOffByDefault() {
        assertFalse(ReportConfig.fromConf(WatchtowerConf.empty(), Map.of()).modMutateEnabled());
        assertFalse(ReportConfig.fromMap(Map.of()).modMutateEnabled());
        assertTrue(ReportConfig.fromConf(WatchtowerConf.parse("MOD_MUTATE_ENABLED=true\n"), Map.of())
                .modMutateEnabled(), "a key set to true keeps its value");
    }

    @Test
    void allOffByDefault() {
        ReportConfig c = ReportConfig.fromConf(WatchtowerConf.empty(), Map.of());
        assertFalse(c.updateCheck());
        assertFalse(c.modMutateEnabled());
        assertFalse(c.modrinthLookupOnReport());
        ReportConfig built = ReportConfig.builder().build();
        assertFalse(built.updateCheck(), "builder default");
        assertFalse(built.modMutateEnabled(), "builder default");
        assertFalse(built.modrinthLookupOnReport(), "builder default");
        ReportConfig on = ReportConfig.fromConf(WatchtowerConf.parse(
                "UPDATE_CHECK=true\nMOD_MUTATE_ENABLED=true\nMODRINTH_LOOKUP_ON_REPORT=true\n"), Map.of());
        assertTrue(on.updateCheck());
        assertTrue(on.modMutateEnabled());
        assertTrue(on.modrinthLookupOnReport());
    }
}
