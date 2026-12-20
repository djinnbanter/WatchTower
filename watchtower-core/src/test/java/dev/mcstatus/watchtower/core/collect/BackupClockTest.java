package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R17: the two backup clocks. The heartbeat marker (external panel) and the folder scan (Crafty) both read them. */
class BackupClockTest {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final String CLOCK_TEXT = "Backup time is ahead of the server clock, so its age is unknown.";

    private static String at(Duration offsetFromNow) {
        return ZonedDateTime.now(ZoneId.systemDefault()).plus(offsetFromNow).format(ISO);
    }

    private static Path marker(Path dir, String status, String lastAt) throws Exception {
        Path m = dir.resolve("heartbeat.json");
        String last = lastAt == null ? "" : ",\"last_at\":\"" + lastAt + "\"";
        Files.writeString(m, "{\"status\":\"" + status + "\"" + last + ",\"source\":\"panel\",\"detail\":\"panel says hi\"}",
                StandardCharsets.UTF_8);
        return m;
    }

    private static JsonObject external(Path m) {
        return ExternalBackupDetector.readMarker(m, 7, "file");
    }

    private static JsonObject scan(Path tmp) {
        Path server = tmp.resolve("server");
        try {
            Files.createDirectories(server);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        JsonObject staging = new JsonObject();
        staging.add("optional", new JsonObject());
        ReportConfig config = ReportConfig.builder().serverDir(server.toString())
                .backupDir(tmp.resolve("backups").toString()).lookbackHours(24).backupWarnDays(7).build();
        CraftyCollector.scanBackups(staging, server.toString(), 0, config);
        return staging.getAsJsonObject("optional");
    }

    private static JsonObject crafty(Path tmp) {
        return scan(tmp).getAsJsonObject("last_backup");
    }

    /** Writes a backup whose mtime is {@code age} in the past (a negative age puts it in the future). */
    private static Path zip(Path tmp, String name, Duration age) throws Exception {
        Path dir = tmp.resolve("backups");
        Files.createDirectories(dir);
        Path f = dir.resolve(name);
        Files.writeString(f, "backup");
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minus(age)));
        return f;
    }

    // ---- text keys (R17-T4b) ----

    @Test
    void clockTextsComeFromTheRulebook() {
        assertEquals(CLOCK_TEXT, RulebookText.say("text.common.backup_clock_ahead", RulebookText.values()));
        assertEquals("Running for 13 h, longer than the 12 h limit. It may be stuck.",
                RulebookText.say("text.common.backup_running_too_long", RulebookText.values("hours", "13", "limit", "12")));
    }

    // ---- running too long (external) ----

    @Test
    void runningStaysRunningUnderLimit(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "running", at(Duration.ofHours(-5))));
        assertEquals("running", b.get("status").getAsString());
        assertFalse(b.get("stale").getAsBoolean());
        assertEquals("panel says hi", b.get("detail").getAsString());
        assertFalse(b.has("age_unknown"));
    }

    @Test
    void runningOverLimitStale(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "running", at(Duration.ofHours(-13))));
        assertEquals("running", b.get("status").getAsString(), "stays running, never failed");
        assertTrue(b.get("stale").getAsBoolean());
        assertEquals("Running for 13 h, longer than the 12 h limit. It may be stuck.", b.get("detail").getAsString());
        assertFalse(b.has("age_unknown"));
    }

    @Test
    void heartbeatLastAtIsRunningSince(@TempDir Path tmp) throws Exception {
        // The file was written a moment ago; only last_at says the job started 7 h back.
        Path m = marker(tmp, "running", at(Duration.ofHours(-7)));
        LimitResolver six = new LimitResolver(RulebookService.builtin().current(), Map.of("BACKUP_RUNNING_MAX_HOURS", "6"));
        JsonObject b = ExternalBackupDetector.readMarker(m, 7, "file", six);
        assertTrue(b.get("stale").getAsBoolean());
        assertEquals("running", b.get("status").getAsString());
        assertEquals("Running for 7 h, longer than the 6 h limit. It may be stuck.", b.get("detail").getAsString());
        assertFalse(external(m).get("stale").getAsBoolean(), "the book's 12 h holds when no resolver is given");
    }

    @Test
    void runningJustUnderLimitIsNotStale(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "running", at(Duration.ofHours(-12).plusMinutes(1))));
        assertFalse(b.get("stale").getAsBoolean(), "the limit is strict: over, not at");
    }

    @Test
    void runningWithoutLastAtStaysRunning(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "running", null));
        assertEquals("running", b.get("status").getAsString());
        assertFalse(b.get("stale").getAsBoolean());
    }

    // ---- clock ahead ----

    @Test
    void futureOver5MinUnknownAge(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "success", at(Duration.ofMinutes(10))));
        assertTrue(b.get("age_unknown").getAsBoolean());
        assertFalse(b.has("age_days"), "no negative age");
        assertFalse(b.has("age_hours"));
        assertFalse(b.get("stale").getAsBoolean(), "unknown age is not stale");
        assertEquals("success", b.get("status").getAsString());
        assertEquals(CLOCK_TEXT, b.get("detail").getAsString());
    }

    @Test
    void futureUnder5MinCountsAsNow(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "success", at(Duration.ofMinutes(2))));
        assertFalse(b.has("age_unknown"));
        assertEquals(0.0, b.get("age_hours").getAsDouble());
        assertEquals(0.0, b.get("age_days").getAsDouble());
        assertFalse(b.get("stale").getAsBoolean());
    }

    @Test
    void runningWithFutureLastAtIsUnknownNotStale(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "running", at(Duration.ofMinutes(30))));
        assertEquals("running", b.get("status").getAsString());
        assertTrue(b.get("age_unknown").getAsBoolean());
        assertFalse(b.get("stale").getAsBoolean());
    }

    @Test
    void craftyFutureOver5MinUnknownAge(@TempDir Path tmp) throws Exception {
        zip(tmp, "world-a.zip", Duration.ofMinutes(-10));
        JsonObject last = crafty(tmp);
        assertTrue(last.get("age_unknown").getAsBoolean());
        assertFalse(last.has("age_days"));
        assertFalse(last.has("age_hours"));
        assertFalse(last.get("stale").getAsBoolean());
        assertEquals("success", last.get("status").getAsString());
        assertEquals(CLOCK_TEXT, last.get("detail").getAsString());
    }

    @Test
    void craftyFutureUnder5MinCountsAsNow(@TempDir Path tmp) throws Exception {
        zip(tmp, "world-a.zip", Duration.ofMinutes(-2));
        JsonObject last = crafty(tmp);
        assertFalse(last.has("age_unknown"));
        assertEquals(0.0, last.get("age_hours").getAsDouble());
        assertFalse(last.get("stale").getAsBoolean());
    }

    @Test
    void craftyInventoryRowWithFutureTimeHasNoNegativeAge(@TempDir Path tmp) throws Exception {
        zip(tmp, "world-a.zip", Duration.ofMinutes(-10));
        zip(tmp, "world-b.zip", Duration.ofHours(30));
        var inv = scan(tmp).getAsJsonArray("backup_inventory");
        assertEquals(2, inv.size());
        JsonObject ahead = inv.get(0).getAsJsonObject();
        assertEquals("world-a.zip", ahead.get("filename").getAsString());
        assertTrue(ahead.get("age_unknown").getAsBoolean());
        assertFalse(ahead.has("age_days"));
        assertTrue(inv.get(1).getAsJsonObject().get("age_days").getAsDouble() > 1.0);
    }

    // ---- pre-migrate guard (a pin for Crafty: the suffix filter already drops .db files) ----

    @Test
    void preMigrateFileIgnoredAsNewestBackup(@TempDir Path tmp) throws Exception {
        // Crafty: a newer pre-migrate file sits beside an older real backup.
        zip(tmp, "world-old.zip", Duration.ofHours(30));
        Path pre = zip(tmp, "pre-migrate-20261116.db", Duration.ofMinutes(1));
        assertTrue(dev.mcstatus.watchtower.core.storage.PreMigrateBackups.isPreMigrate(pre));
        JsonObject last = crafty(tmp);
        assertEquals("world-old.zip", last.get("path").getAsString());

        // External: a marker path that is a pre-migrate file reads as missing.
        Path preMarker = tmp.resolve("pre-migrate-20261117.db");
        Files.writeString(preMarker, "{\"status\":\"success\",\"last_at\":\"" + at(Duration.ofMinutes(-1)) + "\"}");
        JsonObject b = external(preMarker);
        assertEquals("missing", b.get("status").getAsString());
        assertFalse(b.has("last_at"));
    }

    // ---- the 7 day panel window, 60 s either side (a pin: strict greater-than) ----

    @Test
    void justUnderSevenDaysIsFresh(@TempDir Path tmp) throws Exception {
        Duration d = Duration.ofDays(7).minusSeconds(60);
        JsonObject b = external(marker(tmp, "success", at(d.negated())));
        assertFalse(b.get("stale").getAsBoolean());
        assertEquals("success", b.get("status").getAsString());
        Path t2 = Files.createDirectories(tmp.resolve("c"));
        zip(t2, "world-a.zip", d);
        JsonObject last = crafty(t2);
        assertFalse(last.get("stale").getAsBoolean());
        assertEquals("success", last.get("status").getAsString());
    }

    @Test
    void justOverSevenDaysIsStale(@TempDir Path tmp) throws Exception {
        Duration d = Duration.ofDays(7).plusSeconds(60);
        JsonObject b = external(marker(tmp, "success", at(d.negated())));
        assertTrue(b.get("stale").getAsBoolean());
        assertEquals("stale", b.get("status").getAsString());
        Path t2 = Files.createDirectories(tmp.resolve("c"));
        zip(t2, "world-a.zip", d);
        JsonObject last = crafty(t2);
        assertTrue(last.get("stale").getAsBoolean());
        assertEquals("stale", last.get("status").getAsString());
    }

    @Test
    void twoDayPanelFresh(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "success", at(Duration.ofDays(-2))));
        assertFalse(b.get("stale").getAsBoolean());
        assertEquals("success", b.get("status").getAsString());
    }

    @Test
    void eightDayPanelStale(@TempDir Path tmp) throws Exception {
        JsonObject b = external(marker(tmp, "success", at(Duration.ofDays(-8))));
        assertTrue(b.get("stale").getAsBoolean());
        assertEquals("stale", b.get("status").getAsString());
    }

    // ---- exact boundaries, with a fixed receive time ----

    private static final ZonedDateTime FIXED = ZonedDateTime.parse("2026-11-16T12:00:00+00:00");

    private static JsonObject at(String status, Duration fromFixed) {
        JsonObject p = new JsonObject();
        p.addProperty("status", status);
        p.addProperty("last_at", FIXED.plus(fromFixed).format(ISO));
        return ExternalBackupDetector.normalizePayload(p, null, 7, "file", FIXED);
    }

    @Test
    void runningLimitIsStrictAtTheSecond() {
        assertFalse(at("running", Duration.ofHours(-12)).get("stale").getAsBoolean(), "exactly 12 h is not over");
        assertFalse(at("running", Duration.ofHours(-12).plusSeconds(1)).get("stale").getAsBoolean());
        assertTrue(at("running", Duration.ofHours(-12).minusSeconds(1)).get("stale").getAsBoolean(), "12 h 1 s is over");
    }

    @Test
    void clockAheadIsStrictAtFiveMinutes() {
        assertFalse(at("success", Duration.ofMinutes(5).minusSeconds(1)).has("age_unknown"), "4 min 59 s counts as now");
        assertFalse(at("success", Duration.ofMinutes(5)).has("age_unknown"), "exactly 5 min counts as now");
        assertTrue(at("success", Duration.ofMinutes(5).plusSeconds(1)).get("age_unknown").getAsBoolean(), "5 min 1 s is unknown");
    }
}
