package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerConfWriterTest {

    @TempDir
    Path temp;

    @Test
    void upsertAndReadReportInterval() throws Exception {
        Path conf = temp.resolve(WatchtowerFiles.CONF_FILENAME);
        Files.writeString(conf, "LOOKBACK_HOURS=24\n");
        WatchtowerConfWriter.upsertKey(conf, "REPORT_INTERVAL_MINUTES", "60");
        assertEquals(60, WatchtowerConfWriter.loadReportIntervalMinutes(conf));
        Map<String, String> map = WatchtowerConf.read(conf).present();
        assertEquals("60", map.get("REPORT_INTERVAL_MINUTES"));
    }

    @Test
    void loadWallClockSchedule() throws Exception {
        Path conf = temp.resolve(WatchtowerFiles.CONF_FILENAME);
        Files.writeString(conf, """
                REPORT_SCHEDULE_MODE=wall_clock
                REPORT_WALL_CLOCK_HOURS=0,12
                """);
        ReportSchedule schedule = WatchtowerConfWriter.loadReportSchedule(conf);
        assertEquals(ReportSchedule.ScheduleMode.WALL_CLOCK, schedule.mode());
        assertEquals(List.of(0, 12), schedule.wallClockHours());
    }

    @Test
    void upsertLineReplacesExistingKey() {
        String text = "LOOKBACK_HOURS=24\nINCREMENTAL=true\n";
        String updated = WatchtowerConfWriter.upsertLine(text, "LOOKBACK_HOURS", "168");
        assertTrue(updated.contains("LOOKBACK_HOURS=168"));
        assertFalse(updated.contains("LOOKBACK_HOURS=24"));
    }

    @Test
    void keepsBackslashAndDollar() {
        assertEquals("BACKUP_DIRS=C:\\backups\\$daily\n",
                WatchtowerConfWriter.upsertLine("BACKUP_DIRS=x\n", "BACKUP_DIRS", "C:\\backups\\$daily"));
    }

    @Test
    void refusesLineBreak() {
        assertThrows(IllegalArgumentException.class,
                () -> WatchtowerConfWriter.upsertLine("A=1\n", "K", "a\nPORT=1"));
        assertThrows(IllegalArgumentException.class,
                () -> WatchtowerConfWriter.upsertLine("A=1\n", "K", "a\rb"));
    }

    @Test
    void refusesBadKey() {
        assertThrows(IllegalArgumentException.class, () -> WatchtowerConfWriter.upsertLine("A=1\n", "A=B", "x"));
        assertThrows(IllegalArgumentException.class, () -> WatchtowerConfWriter.upsertLine("A=1\n", "", "x"));
        assertThrows(IllegalArgumentException.class, () -> WatchtowerConfWriter.upsertLine("A=1\n", "a.b", "x"));
    }

    @Test
    void replacesIndentedKey() {
        assertEquals("BACKUP_DIRS=y\n",
                WatchtowerConfWriter.upsertLine("  BACKUP_DIRS = x\n", "BACKUP_DIRS", "y"));
    }

    @Test
    void keyIsMatchedLiterally() {
        assertEquals("K_LONG=1\nK=y\n", WatchtowerConfWriter.upsertLine("K_LONG=1\n", "K", "y"));
    }

    @Test
    void laterDuplicatesCommented() {
        java.time.Clock clock = java.time.Clock.fixed(
                java.time.Instant.parse("2026-11-02T10:00:00Z"), java.time.ZoneOffset.UTC);
        assertEquals("K=y\n# replaced by WatchTower 2026-11-02: K=b\n",
                WatchtowerConfWriter.upsertLine("K=a\nK=b\n", "K", "y", clock));
    }

    @Test
    void keepsCrlf() {
        assertEquals("A=1\r\nK=y\r\n", WatchtowerConfWriter.upsertLine("A=1\r\nK=x\r\n", "K", "y"));
    }

    @Test
    void keepsCrlfWhenAppending() {
        assertEquals("A=1\r\nK=y\r\n", WatchtowerConfWriter.upsertLine("A=1\r\n", "K", "y"));
    }

    @Test
    void keepsLfWhenAppending() {
        assertEquals("A=1\nK=y\n", WatchtowerConfWriter.upsertLine("A=1\n", "K", "y"));
    }

    @Test
    void appendsWhenMissing() {
        assertEquals("K=y", WatchtowerConfWriter.upsertLine("", "K", "y").strip());
    }

    @Test
    void otherLinesStayByteIdentical() {
        String text = "# keep me\r\n\r\nB=2\r\nK=old # not a comment\r\n  # indented\r\nA=1";
        assertEquals("# keep me\r\n\r\nB=2\r\nK=y\r\n  # indented\r\nA=1",
                WatchtowerConfWriter.upsertLine(text, "K", "y"));
    }

    @Test
    void lineBreakRefusalHasItsOwnType() {
        assertThrows(WatchtowerConfWriter.ConfValueRefused.class,
                () -> WatchtowerConfWriter.upsertLine("A=1\n", "K", "a\nb"));
        IllegalArgumentException badKey = assertThrows(IllegalArgumentException.class,
                () -> WatchtowerConfWriter.upsertLine("A=1\n", "k", "x"));
        assertFalse(badKey instanceof WatchtowerConfWriter.ConfValueRefused);
        assertFalse(WatchtowerConfWriter.isLineBreakRefusal(badKey));
        IllegalArgumentException nullValue = assertThrows(IllegalArgumentException.class,
                () -> WatchtowerConfWriter.upsertLine("A=1\n", "K", null));
        assertFalse(WatchtowerConfWriter.isLineBreakRefusal(nullValue));
        assertEquals("That value cannot contain a line break.", WatchtowerConfWriter.LINE_BREAK_REFUSAL);
    }

    @Test
    void targetOnLastLineWithoutNewline() {
        assertEquals("A=1\nK=y", WatchtowerConfWriter.upsertLine("A=1\nK=x", "K", "y"));
    }

    @Test
    void lowerCaseTwinIsADifferentKey() {
        assertEquals("k=1\nK=y\n", WatchtowerConfWriter.upsertLine("k=1\n", "K", "y"));
    }

    @Test
    void unicodeLineSeparatorAfterKeyStillMatches() {
        assertEquals("K=y\n", WatchtowerConfWriter.upsertLine("K=x tail\n", "K", "y"));
    }

    @Test
    void liveReadsPreferTheConfThenTheDefault() {
        WatchtowerConf conf = WatchtowerConf.parse("DISK_WARN_PCT=90\nTPS_WARN=18.5\nSPARK_ENABLED=false\n");
        assertEquals(18.5, conf.decimal(dev.mcstatus.watchtower.core.config.ConfKeys.TPS_WARN), 0.001);
        assertFalse(conf.bool(dev.mcstatus.watchtower.core.config.ConfKeys.SPARK_ENABLED));
        WatchtowerConf none = WatchtowerConf.empty();
        assertEquals(18.0, none.decimal(dev.mcstatus.watchtower.core.config.ConfKeys.TPS_WARN), 0.001);
        assertTrue(none.bool(dev.mcstatus.watchtower.core.config.ConfKeys.SPARK_ENABLED));
    }

    @Test
    void saveKeepsTheConfPermissionsAndNewFilesAreOwnerOnly() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "this file system has no POSIX permissions (Windows); the permission check runs on Linux and macOS");
        Path conf = temp.resolve(WatchtowerFiles.CONF_FILENAME);
        Files.writeString(conf, "LOOKBACK_HOURS=24\n");
        var strict = java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
        Files.setPosixFilePermissions(conf, strict);
        WatchtowerConfWriter.upsertKey(conf, "LOOKBACK_HOURS", "48");
        assertEquals(strict, Files.getPosixFilePermissions(conf));
        var shared = java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----");
        Files.setPosixFilePermissions(conf, shared);
        WatchtowerConfWriter.upsertKey(conf, "LOOKBACK_HOURS", "72");
        assertEquals(shared, Files.getPosixFilePermissions(conf));
        Path fresh = temp.resolve("fresh.conf");
        WatchtowerConfWriter.upsertKey(fresh, "LOOKBACK_HOURS", "24");
        assertEquals(strict, Files.getPosixFilePermissions(fresh));
    }
}
