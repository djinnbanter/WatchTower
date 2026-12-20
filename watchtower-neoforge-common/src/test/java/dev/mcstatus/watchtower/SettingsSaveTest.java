package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.http.routes.BackupRoutes;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SettingsSaveTest {

    private static final String CONF_ONE = "TPS_WARN=15" + System.lineSeparator();

    @TempDir
    Path dir;

    /** The settings POST's own read-modify-write, run on a real conf file. */
    private static void save(Path conf, JsonObject json) throws Exception {
        SettingsRoutes.applySettingsToConf(conf, json);
    }

    private static Map<String, String> parse(Path conf) throws Exception {
        return new java.util.HashMap<>(dev.mcstatus.watchtower.core.config.WatchtowerConf.read(conf).present());
    }

    @Test
    void scheduleAndOtherKeyBothKept() throws Exception {
        JsonObject json = new JsonObject();
        json.addProperty("reportScheduleMode", "interval");
        json.addProperty("reportIntervalMinutes", 90);
        json.addProperty("lookbackHours", 48);
        Path file = dir.resolve("watchtower.conf");
        Files.writeString(file, "TPS_WARN=15" + System.lineSeparator());
        save(file, json);
        Map<String, String> conf = parse(file);
        assertEquals("interval", conf.get(ReportSchedule.KEY_MODE));
        assertEquals("90", conf.get(ReportSchedule.KEY_INTERVAL_MINUTES));
        assertEquals("48", conf.get("LOOKBACK_HOURS"));
        assertEquals("15", conf.get("TPS_WARN"));
    }

    @Test
    void twoSavesKeepSecond() throws Exception {
        JsonObject first = new JsonObject();
        first.addProperty("reportIntervalMinutes", 30);
        JsonObject second = new JsonObject();
        second.addProperty("reportIntervalMinutes", 0);
        second.addProperty("lookbackHours", 12);
        Path file = dir.resolve("watchtower.conf");
        save(file, first);
        save(file, second);
        Map<String, String> conf = parse(file);
        assertEquals("off", conf.get(ReportSchedule.KEY_MODE));
        assertEquals("0", conf.get(ReportSchedule.KEY_INTERVAL_MINUTES));
        assertEquals("12", conf.get("LOOKBACK_HOURS"));
    }

    @Test
    void theIntervalIsClampedOnceWhateverTheMode() throws Exception {
        Path file = dir.resolve("watchtower.conf");
        JsonObject big = new JsonObject();
        big.addProperty("reportScheduleMode", "interval");
        big.addProperty("reportIntervalMinutes", 99999);
        save(file, big);
        assertEquals("10080", parse(file).get(ReportSchedule.KEY_INTERVAL_MINUTES));
        JsonObject zero = new JsonObject();
        zero.addProperty("reportScheduleMode", "interval");
        zero.addProperty("reportIntervalMinutes", 0);
        save(file, zero);
        assertEquals("off", parse(file).get(ReportSchedule.KEY_MODE), "zero minutes turns reports off, as the key says");
    }

    @Test
    void saveWaitsForConfLock() throws Exception {
        Path file = dir.resolve("watchtower.conf");
        JsonObject json = new JsonObject();
        json.addProperty("lookbackHours", 6);
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        Thread saver = new Thread(() -> {
            try {
                save(file, json);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                done.countDown();
            }
        });
        synchronized (WatchtowerConfWriter.CONF_LOCK) {
            saver.start();
            assertFalse(done.await(300, java.util.concurrent.TimeUnit.MILLISECONDS),
                    "the save must wait while another writer holds the conf lock");
        }
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("6", parse(file).get("LOOKBACK_HOURS"));
    }

    @Test
    void handlerWritesConfOnce() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common").resolve(src);
        }
        String text = Files.readString(src).replace("\r\n", "\n");
        String handler = methodAfter(text, "void handleSettings(");
        assertTrue(handler.contains("applySettingsToConf("), "the handler saves through the one locked method");
        assertFalse(handler.contains("persistReportSchedule"),
                "the settings save must not write the conf before its own write");
        assertFalse(handler.contains("writeAtomic("), "the handler itself does not write the conf");
        String save = methodAfter(text, "static ReportSchedule applySettingsToConf(");
        assertFalse(save.contains("persistReportSchedule"));
        assertFalse(save.contains("writeAtomic("), "the settings save writes through the store, not the writer");
        assertEquals(1, save.split("\\.update\\(", -1).length - 1, "the settings save writes the conf once");
    }

    @Test
    void lineBreakInAValueIsRefusedAndNothingIsWritten() throws Exception {
        Path conf = dir.resolve("lb").resolve("watchtower.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_DIR=keep\n");
        WatchtowerConfStore store = WatchtowerConfStore.forConfFile(conf);
        assertThrows(WatchtowerConfWriter.ConfValueRefused.class,
                () -> store.write(Map.of(dev.mcstatus.watchtower.core.config.ConfKeys.BACKUP_DIR, "a\nb")));
        assertEquals("BACKUP_DIR=keep\n", Files.readString(conf));
    }

    @Test
    void doubleQuoteInAFolderNameGetsItsOwnSentence() throws Exception {
        assertEquals("A folder name cannot contain a double quote.",
                BackupRoutes.backupDirsRefusal(java.util.List.of("ok", "bad\"name")));
        assertNull(BackupRoutes.backupDirsRefusal(java.util.List.of("ok", "also ok")));
        assertThrows(RuntimeException.class,
                () -> dev.mcstatus.watchtower.core.config.ConfList.join(java.util.List.of("bad\"name")));
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/BackupRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common").resolve(src);
        }
        String text = Files.readString(src).replace("\r\n", "\n");
        String handler = methodAfter(text, "void handleBackupDirs(");
        assertTrue(handler.indexOf("backupDirsRefusal(") >= 0
                && handler.indexOf("backupDirsRefusal(") < handler.indexOf("ConfList.join("),
                "the quote check runs before the join");
    }

    @Test
    void issueKeepDaysWritesTheAllowedChoices() throws Exception {
        Path file = dir.resolve("keep.conf");
        Files.writeString(file, "TPS_WARN=15\n");
        for (int days : new int[] {7, 15, 30, 90, 365, 0}) {
            JsonObject json = new JsonObject();
            json.addProperty("issueKeepResolvedDays", days);
            save(file, json);
            assertEquals(String.valueOf(days), parse(file).get("ISSUE_KEEP_RESOLVED_DAYS"));
        }
        assertEquals("15", parse(file).get("TPS_WARN"));
    }

    @Test
    void issueKeepDaysRefusesOtherValuesAndWritesNothing() throws Exception {
        Path file = dir.resolve("keep-bad.conf");
        Files.writeString(file, "ISSUE_KEEP_RESOLVED_DAYS=90\n");
        for (String bad : new String[] {"-1", "3651", "7.5", "abc", ""}) {
            JsonObject json = new JsonObject();
            json.addProperty("lookbackHours", 48);
            json.addProperty("issueKeepResolvedDays", bad);
            SettingsRoutes.SettingRefused refused = assertThrows(SettingsRoutes.SettingRefused.class,
                    () -> save(file, json), "value " + bad);
            assertEquals("Closed issues can be kept for 0 to 3650 days (0 keeps them until the list is full).",
                    refused.getMessage());
        }
        JsonObject number = new JsonObject();
        number.addProperty("issueKeepResolvedDays", 4000);
        assertThrows(SettingsRoutes.SettingRefused.class, () -> save(file, number));
        assertEquals("ISSUE_KEEP_RESOLVED_DAYS=90\n", Files.readString(file));
    }

    @Test
    void issueKeepDaysIsReadAndRefusalAnswers400() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common").resolve(src);
        }
        String text = Files.readString(src).replace("\r\n", "\n");
        String read = methodAfter(text, "static JsonObject buildSettingsJson(");
        assertTrue(read.contains("\"issue_keep_resolved_days\"")
                && read.contains("issueKeepDaysFromConf(conf)"), "the settings read sends the field");
        String handler = methodAfter(text, "void handleSettings(");
        assertTrue(handler.contains("catch (SettingRefused"), "a refused value answers 400, not 500");
        assertTrue(handler.contains("settings_changed"), "the change stays audited");
    }

    private static String methodAfter(String text, String signature) {
        int start = text.indexOf(signature);
        int end = text.indexOf("\n    }\n", start);
        return text.substring(start, end);
    }

    private static JsonObject num(String field, Object value) {
        JsonObject json = new JsonObject();
        if (value instanceof Number n) {
            json.addProperty(field, n);
        } else if (value instanceof Boolean b) {
            json.addProperty(field, b);
        } else {
            json.addProperty(field, String.valueOf(value));
        }
        return json;
    }

    @Test
    void badNumberIsRefusedNamingTheKey() throws Exception {
        Path file = dir.resolve("bad.conf");
        Files.writeString(file, "TPS_WARN=15\n");
        byte[] before = Files.readAllBytes(file);
        SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class,
                () -> save(file, num("diskWarnPct", "abc")));
        assertTrue(e.getMessage().contains("DISK_WARN_PCT"), e.getMessage());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    /** A JSON array or object where text belongs is a 400 naming the key, not a 500 (R65 close, group 1-5 M3). */
    @Test
    void aListOrObjectWhereTextBelongsIsRefusedNamingTheKey() throws Exception {
        Path file = dir.resolve("text.conf");
        Files.writeString(file, "TPS_WARN=15\n");
        byte[] before = Files.readAllBytes(file);
        String[][] cases = {
            {"reportScheduleMode", "REPORT_SCHEDULE_MODE"},
            {"cpuDisplay", "CPU_DISPLAY"},
        };
        for (String[] c : cases) {
            for (com.google.gson.JsonElement bad : new com.google.gson.JsonElement[] {
                    new com.google.gson.JsonArray(), new JsonObject()}) {
                JsonObject json = new JsonObject();
                json.add(c[0], bad);
                SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class,
                        () -> save(file, json), c[0] + " " + bad);
                assertTrue(e.getMessage().contains(c[1]), e.getMessage());
            }
        }
        JsonObject hours = new JsonObject();
        hours.addProperty("reportScheduleMode", "wall_clock");
        hours.add("reportWallClockHours", new com.google.gson.JsonArray());
        SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class, () -> save(file, hours));
        assertTrue(e.getMessage().contains("REPORT_WALL_CLOCK_HOURS"), e.getMessage());
        assertArrayEquals(before, Files.readAllBytes(file), "a refused save leaves the file alone");
    }

    @Test
    void notABooleanIsRefused() throws Exception {
        Path file = dir.resolve("bool.conf");
        Files.writeString(file, "TPS_WARN=15\n");
        for (Object bad : new Object[] {"yes", 1, "true"}) {
            SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class,
                    () -> save(file, num("incremental", bad)), "value " + bad);
            assertTrue(e.getMessage().contains("INCREMENTAL"), e.getMessage());
        }
        save(file, num("incremental", true));
        assertEquals("true", parse(file).get("INCREMENTAL"));
    }

    @Test
    void fractionTruncatesLikeTheOldRead() throws Exception {
        Path file = dir.resolve("trunc.conf");
        save(file, num("lookbackHours", 7.9));
        assertEquals("7", parse(file).get("LOOKBACK_HOURS"));
    }

    @Test
    void nonNumberReportIntervalIsRefused() throws Exception {
        Path file = dir.resolve("interval.conf");
        Files.writeString(file, CONF_ONE);
        JsonObject json = num("reportIntervalMinutes", "abc");
        json.addProperty("reportScheduleMode", "interval");
        SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class, () -> save(file, json));
        assertTrue(e.getMessage().contains("REPORT_INTERVAL_MINUTES"), e.getMessage());
        assertEquals(CONF_ONE, Files.readString(file));
    }

    @Test
    void nonBooleanCheckIsRefusedAndNothingWritten() throws Exception {
        Path file = dir.resolve("checks.conf");
        Files.writeString(file, CONF_ONE);
        JsonObject checks = new JsonObject();
        checks.addProperty("WORLD_PRESSURE_ENABLED", "no");
        JsonObject json = num("lookbackHours", 5);
        json.add("checks", checks);
        SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class, () -> save(file, json));
        assertTrue(e.getMessage().contains("WORLD_PRESSURE_ENABLED"), e.getMessage());
        assertEquals(CONF_ONE, Files.readString(file));
    }

    @Test
    void nonBooleanRulebookUpdatesIsRefusedAndNothingWritten() throws Exception {
        Path file = dir.resolve("rbu.conf");
        Files.writeString(file, CONF_ONE);
        for (Object bad : new Object[] {"on", 1}) {
            SettingsRoutes.SettingRefused e = assertThrows(SettingsRoutes.SettingRefused.class,
                    () -> save(file, num("rulebookUpdates", bad)), "value " + bad);
            assertTrue(e.getMessage().contains("RULEBOOK_UPDATES"), e.getMessage());
        }
        assertEquals(CONF_ONE, Files.readString(file));
        save(file, num("rulebookUpdates", true));
        assertEquals("on", parse(file).get("RULEBOOK_UPDATES"));
    }

    @Test
    void outOfRangeStillClamps() throws Exception {
        var tps = dev.mcstatus.watchtower.core.config.ConfKeys.TPS_WARN;
        var disk = dev.mcstatus.watchtower.core.config.ConfKeys.DISK_WARN_PCT;
        var poll = dev.mcstatus.watchtower.core.config.ConfKeys.OPS_POLL_SEC;
        Path file = dir.resolve("clamp.conf");
        save(file, num("tpsWarn", 0));
        assertEquals(String.valueOf(tps.min()), parse(file).get("TPS_WARN"));
        save(file, num("tpsWarn", 21));
        assertEquals(String.valueOf(tps.max()), parse(file).get("TPS_WARN"));
        save(file, num("diskWarnPct", 49));
        assertEquals(String.valueOf(disk.min().intValue()), parse(file).get("DISK_WARN_PCT"));
        save(file, num("diskWarnPct", 100));
        assertEquals(String.valueOf(disk.max().intValue()), parse(file).get("DISK_WARN_PCT"));
        save(file, num("opsPollSec", 14));
        assertEquals(String.valueOf(poll.min().intValue()), parse(file).get("OPS_POLL_SEC"));
        save(file, num("opsPollSec", 3601));
        assertEquals(String.valueOf(poll.max().intValue()), parse(file).get("OPS_POLL_SEC"));
    }

    @Test
    void badKeyWritesNothing() throws Exception {
        Path file = dir.resolve("atomic.conf");
        Files.writeString(file, "TPS_WARN=15\n");
        byte[] before = Files.readAllBytes(file);
        JsonObject json = new JsonObject();
        json.addProperty("lookbackHours", 5);
        json.addProperty("diskWarnPct", "abc");
        assertThrows(SettingsRoutes.SettingRefused.class, () -> save(file, json));
        assertArrayEquals(before, Files.readAllBytes(file));
    }
}
