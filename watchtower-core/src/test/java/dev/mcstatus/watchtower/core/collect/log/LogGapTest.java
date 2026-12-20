package dev.mcstatus.watchtower.core.collect.log;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LogGapTest {

    private static final Instant NOW = Instant.parse("2026-07-21T12:00:00Z");

    @TempDir
    Path temp;

    private Path latestWithMtime(Instant mtime) throws Exception {
        Path p = temp.resolve("latest.log");
        Files.writeString(p, "line\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, FileTime.from(mtime));
        return p;
    }

    private static ZonedDateTime at(Instant i) {
        return i.atZone(ZoneId.systemDefault());
    }

    @Test
    void latestLogWinsOverNewerOtherFile() throws Exception {
        Path p = latestWithMtime(NOW.minusSeconds(20 * 60));
        Double gap = LogGap.minutes(p, at(NOW.minusSeconds(2 * 60)), NOW);
        assertEquals(20.0, gap, 0.0001);
    }

    @Test
    void noLatestLogUsesNewestLine() {
        Double gap = LogGap.minutes(temp.resolve("missing.log"), at(NOW.minusSeconds(450)), NOW);
        assertEquals(7.5, gap, 0.0001);
    }

    @Test
    void nothingKnownIsNull() {
        assertNull(LogGap.minutes(temp.resolve("missing.log"), null, NOW));
        assertNull(LogGap.minutes(null, null, NOW));
    }

    @Test
    void futureMtimeIsZero() throws Exception {
        Path p = latestWithMtime(NOW.plusSeconds(3 * 60));
        assertEquals(0.0, LogGap.minutes(p, null, NOW), 0.0001);
    }

    @Test
    void rawMinutesKeepsTheUnroundedGap() throws Exception {
        Path p = latestWithMtime(NOW.minusSeconds(901).minusMillis(200));
        assertEquals(15.02, LogGap.rawMinutes(p, null, NOW), 0.001);
        assertEquals(15.0, LogGap.minutes(p, null, NOW), 0.0001);
    }
}
