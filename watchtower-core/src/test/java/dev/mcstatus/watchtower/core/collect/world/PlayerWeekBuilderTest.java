package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerWeekBuilderTest {

    private static final ZoneId ZONE = ZoneId.of("UTC");
    private static final ZonedDateTime NOW_Z = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, ZONE);
    private static final long NOW = NOW_Z.toEpochSecond();

    private static long at(int day, int h, int m) {
        return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, ZONE).toEpochSecond();
    }

    private static PlayerSessionStore.Row row(String p, long j, Long l, String r) {
        return new PlayerSessionStore.Row(p, j, l, r);
    }

    private static JsonObject build(List<PlayerSessionStore.Row> rows, Set<String> online, Map<String, String> uuids) {
        return PlayerWeekBuilder.build(rows, online, uuids, Instant.ofEpochSecond(NOW), ZONE);
    }

    @Test
    void emptyLedgerGivesZerosAndNoPeakTime() {
        JsonObject out = build(List.of(), Set.of(), Map.of());
        JsonObject week = out.getAsJsonObject("week");
        assertEquals(0, week.get("unique_players").getAsInt());
        assertEquals(0.0, week.get("total_hours").getAsDouble());
        assertEquals(0, week.getAsJsonObject("peak").get("count").getAsInt());
        assertFalse(week.getAsJsonObject("peak").has("at"));
        assertFalse(week.has("busiest_day"));
        JsonObject ended = week.getAsJsonObject("ended");
        assertEquals(0, ended.get("left").getAsInt());
        assertEquals(0, ended.get("turned_away").getAsInt());
        assertEquals(0, out.getAsJsonArray("players").size());
        assertEquals(7, out.get("days").getAsInt());
        assertTrue(out.has("generated_at"));
    }

    @Test
    void overlappingSessionsGiveTheSweepLinePeak() {
        List<PlayerSessionStore.Row> rows = List.of(
                row("A", at(7, 10, 0), at(7, 12, 0), "left"),
                row("B", at(7, 11, 0), at(7, 13, 0), "timed_out"),
                row("C", at(7, 11, 30), at(7, 11, 45), "kicked"),
                row("D", at(7, 13, 0), at(7, 14, 0), "left"));
        JsonObject peak = build(rows, Set.of(), Map.of()).getAsJsonObject("week").getAsJsonObject("peak");
        assertEquals(3, peak.get("count").getAsInt());
        assertEquals(ZonedDateTime.of(2026, 12, 7, 11, 30, 0, 0, ZONE).toInstant().toString(), peak.get("at").getAsString());
    }

    @Test
    void aLeaveAndAJoinAtTheSameSecondDoNotOverlap() {
        List<PlayerSessionStore.Row> rows = List.of(
                row("A", at(7, 10, 0), at(7, 11, 0), "left"),
                row("B", at(7, 11, 0), at(7, 12, 0), "left"));
        assertEquals(1, build(rows, Set.of(), Map.of()).getAsJsonObject("week").getAsJsonObject("peak")
                .get("count").getAsInt());
    }

    @Test
    void weekTilesAddUp() {
        List<PlayerSessionStore.Row> rows = List.of(
                row("A", at(6, 10, 0), at(6, 11, 0), "left"),
                row("A", at(7, 10, 0), at(7, 10, 30), "timed_out"),
                row("B", at(7, 9, 0), at(7, 10, 0), "kicked"),
                row("Dave", at(7, 9, 30), at(7, 9, 30), "turned_away"),
                row("Old", at(1, 9, 0), at(1, 10, 0), "left"));
        JsonObject out = build(rows, Set.of(), Map.of());
        JsonObject week = out.getAsJsonObject("week");
        assertEquals(2, week.get("unique_players").getAsInt(), "a turned-away player was never in");
        assertEquals(2.5, week.get("total_hours").getAsDouble());
        assertEquals("2026-12-07", week.get("busiest_day").getAsString());
        JsonObject ended = week.getAsJsonObject("ended");
        assertEquals(1, ended.get("left").getAsInt());
        assertEquals(1, ended.get("timed_out").getAsInt());
        assertEquals(1, ended.get("kicked").getAsInt());
        assertEquals(1, ended.get("turned_away").getAsInt());
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(3, players.size(), "A, B and Dave; Old is outside the 7 days");
        JsonObject a = players.get(0).getAsJsonObject();
        assertEquals("A", a.get("name").getAsString());
        assertEquals(90.0, a.get("total_minutes").getAsDouble());
        assertEquals(2, a.getAsJsonArray("sessions").size());
    }

    @Test
    void anOnlinePlayerHasAnOpenSessionAndNoLastSeen() {
        List<PlayerSessionStore.Row> rows = List.of(
                row("A", NOW - 3600, null, null),
                row("B", NOW - 7200, NOW - 3600, "left"));
        JsonObject out = build(rows, Set.of("a"), Map.of("a", "uuid-a"));
        JsonObject a = byName(out, "A");
        assertTrue(a.get("online").getAsBoolean());
        assertEquals("uuid-a", a.get("uuid").getAsString());
        assertFalse(a.has("last_seen"));
        JsonObject s = a.getAsJsonArray("sessions").get(0).getAsJsonObject();
        assertFalse(s.has("leave"));
        assertFalse(s.has("end_reason"));
        assertEquals(60.0, s.get("minutes").getAsDouble());
        JsonObject b = byName(out, "B");
        assertFalse(b.get("online").getAsBoolean());
        assertFalse(b.has("uuid"));
        assertEquals(Instant.ofEpochSecond(NOW - 3600).toString(), b.get("last_seen").getAsString());
    }

    @Test
    void anOpenRowOfAPlayerWhoIsNotOnlineCountsNoMinutes() {
        JsonObject out = build(List.of(row("Ghost", NOW - 50_000, null, null)), Set.of(), Map.of());
        JsonObject g = byName(out, "Ghost");
        assertEquals(0.0, g.get("total_minutes").getAsDouble());
        assertEquals(0.0, out.getAsJsonObject("week").get("total_hours").getAsDouble());
    }

    private static JsonObject byName(JsonObject out, String name) {
        for (var el : out.getAsJsonArray("players")) {
            if (name.equals(el.getAsJsonObject().get("name").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("no player " + name);
    }

    @Test
    void lastSeenByNameUsesTheLatestLeave() {
        List<PlayerSessionStore.Row> rows = List.of(
                row("A", at(1, 10, 0), at(1, 11, 0), "left"),
                row("a", at(3, 10, 0), at(3, 11, 0), "left"),
                row("B", at(2, 10, 0), null, null),
                row("Dave", at(4, 10, 0), at(4, 10, 0), "turned_away"));
        Map<String, Long> seen = PlayerWeekBuilder.lastSeenByName(rows);
        assertEquals(at(3, 11, 0), seen.get("a"));
        assertFalse(seen.containsKey("b"));
        assertFalse(seen.containsKey("dave"), "being turned away is not being seen in the game");
    }

    private static JsonObject buildBefore(List<PlayerSessionStore.Row> rows, Set<String> online, long beforeEpoch) {
        return PlayerWeekBuilder.build(rows, online, Map.of(), Instant.ofEpochSecond(NOW), ZONE,
                Instant.ofEpochSecond(beforeEpoch));
    }

    @Test
    void anEarlierWindowShowsOnlyVisitsThatEndedInsideIt() {
        // Window: 2 Dec 12:00 back to 25 Nov 12:00.
        long end = at(2, 12, 0);
        List<PlayerSessionStore.Row> rows = List.of(
                row("Alex", at(1, 10, 0), at(1, 11, 0), "left"),
                row("Alex", at(5, 10, 0), at(5, 11, 0), "left"),
                row("Cleo", ZonedDateTime.of(2026, 11, 20, 10, 0, 0, 0, ZONE).toEpochSecond(),
                        ZonedDateTime.of(2026, 11, 20, 11, 0, 0, 0, ZONE).toEpochSecond(), "left"));
        JsonObject out = buildBefore(rows, Set.of(), end);
        assertEquals(1, out.getAsJsonArray("players").size(), "only the 1 Dec visit is inside the window");
        assertEquals("Alex", out.getAsJsonArray("players").get(0).getAsJsonObject().get("name").getAsString());
        assertEquals(1, out.getAsJsonArray("players").get(0).getAsJsonObject().getAsJsonArray("sessions").size());
        assertEquals(1, out.getAsJsonObject("week").get("unique_players").getAsInt());
        assertEquals(7, out.get("days").getAsInt());
    }

    @Test
    void aVisitIsCountedInOneWindowOnly() {
        long boundary = at(2, 12, 0);
        List<PlayerSessionStore.Row> rows = List.of(row("Alex", boundary - 1800, boundary + 1800, "left"));
        assertEquals(0, buildBefore(rows, Set.of(), boundary).getAsJsonArray("players").size(),
                "it ended after this window");
        assertEquals(1, buildBefore(rows, Set.of(), boundary + 7 * 86_400L).getAsJsonArray("players").size(),
                "it ended inside the next window");
    }

    @Test
    void aWindowOlderThanTheKeptHistoryGivesEmptyTiles() {
        List<PlayerSessionStore.Row> rows = List.of(row("Alex", at(7, 10, 0), at(7, 11, 0), "left"));
        JsonObject out = buildBefore(rows, Set.of(), at(1, 0, 0) - 200 * 86_400L);
        assertEquals(0, out.getAsJsonArray("players").size());
        assertEquals(0, out.getAsJsonObject("week").get("unique_players").getAsInt());
        assertEquals(0, out.getAsJsonObject("week").getAsJsonObject("peak").get("count").getAsInt());
    }

    @Test
    void anEarlierWindowNeverShowsAnyoneOnlineAndKeepsLastSeenToItsEnd() {
        long end = at(2, 12, 0);
        List<PlayerSessionStore.Row> rows = List.of(
                row("Alex", at(1, 10, 0), at(1, 11, 0), "left"),
                row("Alex", at(6, 10, 0), at(6, 11, 0), "left"),
                row("Alex", at(7, 10, 0), null, null));
        JsonObject alex = buildBefore(rows, Set.of("alex"), end).getAsJsonArray("players").get(0).getAsJsonObject();
        assertFalse(alex.get("online").getAsBoolean());
        assertEquals(Instant.ofEpochSecond(at(1, 11, 0)).toString(), alex.get("last_seen").getAsString());
    }

    @Test
    void aBoundInTheFutureIsTheSameAsNoBound() {
        List<PlayerSessionStore.Row> rows = List.of(row("Alex", at(7, 10, 0), at(7, 11, 0), "left"));
        assertEquals(build(rows, Set.of(), Map.of()), buildBefore(rows, Set.of(), NOW + 10 * 86_400L));
    }
}
