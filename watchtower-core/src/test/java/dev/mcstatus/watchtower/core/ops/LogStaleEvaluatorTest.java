package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogStaleEvaluatorTest {

    @TempDir
    Path temp;

    @Test
    void inactiveWhenJavaNotRunning() throws Exception {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "line\n", StandardCharsets.UTF_8);
        JsonObject out = LogStaleEvaluator.evaluate(log, false, 15);
        assertFalse(out.get("active").getAsBoolean());
    }

    @Test
    void activeWhenMtimeGapExceedsThreshold() throws Exception {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "line\n", StandardCharsets.UTF_8);
        Instant old = Instant.now().minusSeconds(20L * 60L);
        Files.setLastModifiedTime(log, java.nio.file.attribute.FileTime.from(old));

        JsonObject out = LogStaleEvaluator.evaluate(log, true, 15);
        assertTrue(out.get("active").getAsBoolean());
        assertTrue(out.get("gap_minutes").getAsDouble() >= 15.0);
    }

    @Test
    void fixedNowOverloadMeasuresGapFromGivenInstant() throws Exception {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "line\n", StandardCharsets.UTF_8);
        Instant mtime = Instant.parse("2026-07-21T12:00:00Z");
        Files.setLastModifiedTime(log, java.nio.file.attribute.FileTime.from(mtime));

        JsonObject stale = LogStaleEvaluator.evaluate(log, true, 15, mtime.plusSeconds(20L * 60L));
        assertTrue(stale.get("active").getAsBoolean());
        assertEquals(20.0, stale.get("gap_minutes").getAsDouble(), 0.0001);
        assertEquals(java.time.ZonedDateTime.ofInstant(mtime.plusSeconds(20L * 60L), java.time.ZoneId.systemDefault())
                        .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                stale.get("checked_at").getAsString());

        JsonObject fresh = LogStaleEvaluator.evaluate(log, true, 15, mtime.plusSeconds(5L * 60L));
        assertFalse(fresh.get("active").getAsBoolean());
        assertEquals(5.0, fresh.get("gap_minutes").getAsDouble(), 0.0001);
    }

    @Test
    void sameGapAsReport() throws Exception {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "line\n", StandardCharsets.UTF_8);
        Instant now = Instant.parse("2026-07-21T12:00:00Z");
        Files.setLastModifiedTime(log, java.nio.file.attribute.FileTime.from(now.minusSeconds(20L * 60L)));
        JsonObject out = LogStaleEvaluator.evaluate(log, true, 15, now);
        assertEquals(20.0, out.get("gap_minutes").getAsDouble(), 0.0001);
    }

    @Test
    void noLatestLogLiveGivesNoGap() {
        JsonObject out = LogStaleEvaluator.evaluate(temp.resolve("latest.log"), true, 15);
        assertFalse(out.has("gap_minutes"));
        assertFalse(out.get("active").getAsBoolean());
    }

    @Test
    void inactiveWhenLogRecentlyWritten() throws Exception {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "fresh\n", StandardCharsets.UTF_8);
        JsonObject out = LogStaleEvaluator.evaluate(log, true, 15);
        assertFalse(out.get("active").getAsBoolean());
    }
}
