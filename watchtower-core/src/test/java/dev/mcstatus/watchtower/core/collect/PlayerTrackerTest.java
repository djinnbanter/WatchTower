package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.PlayerWindowScanner;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerTrackerTest {

    private static final ZoneId ZONE = ZoneId.systemDefault();

    private static ZonedDateTime at(int h, int m) {
        return ZonedDateTime.of(2026, 11, 21, h, m, 0, 0, ZONE);
    }

    @TempDir
    Path server;

    @Test
    void peakAtIsWhenTheHighestCountWasFirstReached() {
        PlayerTracker t = new PlayerTracker(at(12, 0));
        t.join("A", at(8, 0));
        t.join("B", at(8, 10));
        t.leave("A", at(8, 20));
        t.join("C", at(8, 30));
        JsonObject stats = t.finalizeStats();
        assertEquals(2, stats.get("peak_concurrent").getAsInt());
        assertEquals(CollectSupport.iso(at(8, 10)), stats.get("peak_at").getAsString());
    }

    @Test
    void noPlayersMeansNoPeakAt() {
        JsonObject stats = new PlayerTracker(at(12, 0)).finalizeStats();
        assertEquals(0, stats.get("peak_concurrent").getAsInt());
        assertFalse(stats.has("peak_at"));
    }

    @Test
    void everyClosedSessionCarriesAnEndReason() {
        PlayerTracker t = new PlayerTracker(at(12, 0));
        t.join("A", at(8, 0));
        t.join("B", at(8, 5));
        t.join("C", at(8, 6));
        t.lostConnection("A", PlayerEndReason.TIMED_OUT, false, at(9, 0));
        t.leave("A", at(9, 0));
        t.leave("B", at(9, 5));
        t.leave("C", at(9, 6), PlayerEndReason.KICKED);
        JsonArray sessions = t.finalizeStats().getAsJsonArray("sessions");
        assertEquals("timed_out", sessions.get(0).getAsJsonObject().get("end_reason").getAsString());
        assertEquals("left", sessions.get(1).getAsJsonObject().get("end_reason").getAsString());
        assertEquals("kicked", sessions.get(2).getAsJsonObject().get("end_reason").getAsString());
    }

    @Test
    void aSessionStillOpenHasNoEndReason() {
        PlayerTracker t = new PlayerTracker(at(12, 0));
        t.join("A", at(8, 0));
        JsonObject s = t.finalizeStats().getAsJsonArray("sessions").get(0).getAsJsonObject();
        assertFalse(s.has("end_reason"));
    }

    @Test
    void aRefusedPlayerWhoWasNeverInIsTurnedAwayWithZeroMinutes() {
        PlayerTracker t = new PlayerTracker(at(12, 0));
        t.lostConnection("Dave", PlayerEndReason.LEFT, true, at(9, 10));
        t.lostConnection("Eve", PlayerEndReason.TIMED_OUT, false, at(9, 11));
        JsonObject stats = t.finalizeStats();
        JsonArray sessions = stats.getAsJsonArray("sessions");
        assertEquals(1, sessions.size());
        JsonObject s = sessions.get(0).getAsJsonObject();
        assertEquals("Dave", s.get("player").getAsString());
        assertEquals("turned_away", s.get("end_reason").getAsString());
        assertEquals(0.0, s.get("minutes").getAsDouble());
        assertEquals(0, stats.get("unique_players").getAsInt());
        assertEquals(0, stats.get("peak_concurrent").getAsInt());
    }

    @Test
    void allSessionsIsNotCappedAtTwenty() {
        PlayerTracker t = new PlayerTracker(at(12, 0));
        for (int i = 0; i < 30; i++) {
            t.join("P" + i, at(8, i));
            t.leave("P" + i, at(9, i));
        }
        JsonObject stats = t.finalizeStats();
        assertEquals(20, stats.getAsJsonArray("sessions").size());
        assertEquals(30, t.allSessions().size());
    }

    @Test
    void windowScanOfTheFixtureShowsAllFourReasons() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        Files.copy(LogPatternsEndReasonTest.fixture().resolve("logs/latest.log"), logs.resolve("latest.log"));
        double cutoff = CollectSupport.epochSeconds(ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, ZONE));
        Instant now = at(12, 0).toInstant();
        PlayerWindowScanner.Scan scan = PlayerWindowScanner.scanAll(server.toString(), cutoff, 5, now);
        JsonObject stats = scan.stats();
        assertEquals(4, stats.get("unique_players").getAsInt());
        assertEquals(3, stats.get("peak_concurrent").getAsInt());
        assertEquals(CollectSupport.iso(at(8, 14)), stats.get("peak_at").getAsString());
        StringBuilder reasons = new StringBuilder();
        for (JsonObject s : scan.sessions()) {
            reasons.append(s.get("player").getAsString()).append('=').append(s.get("end_reason").getAsString()).append(';');
        }
        assertEquals("Alice=left;Bob=timed_out;Dave=turned_away;Carol=kicked;Erin=left;", reasons.toString());
        assertTrue(stats.getAsJsonArray("sessions").size() == 5);
    }
}
