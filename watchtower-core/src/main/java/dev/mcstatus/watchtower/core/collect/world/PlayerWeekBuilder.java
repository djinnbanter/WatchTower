package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.PlayerEndReason;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The body of {@code GET /api/players/week}: the last 7 days of the session ledger, as tiles and per-player rows. */
public final class PlayerWeekBuilder {

    public static final int DAYS = 7;
    private static final long DAY = 86_400L;

    private PlayerWeekBuilder() {
    }

    /**
     * @param online lower-case names of the players in the game now
     * @param uuids lower-case name to uuid, for the players the server knows
     */
    public static JsonObject build(List<PlayerSessionStore.Row> rows, Set<String> online, Map<String, String> uuids,
                                   Instant now, ZoneId zone) {
        return build(rows, online, uuids, now, zone, null);
    }

    /**
     * The 7 days that end at {@code before}, or the last 7 days when {@code before} is null or not earlier than
     * {@code now}. A visit belongs to the window its end falls in (an open visit uses its join time), so stepping
     * back week by week never counts one visit twice. In an earlier window nobody is online.
     */
    public static JsonObject build(List<PlayerSessionStore.Row> rows, Set<String> onlineNow, Map<String, String> uuids,
                                   Instant now, ZoneId zone, Instant before) {
        boolean earlier = before != null && before.isBefore(now);
        long nowEpoch = now.getEpochSecond();
        long windowEnd = earlier ? before.getEpochSecond() : nowEpoch;
        long cutoff = windowEnd - DAYS * DAY;
        Set<String> online = earlier ? Set.of() : onlineNow;
        Map<String, Long> lastSeen = lastSeenByName(earlier ? rows.stream()
                .filter(r -> r.leave() != null && r.leave() <= windowEnd).toList() : rows);

        Map<String, PlayerAcc> byPlayer = new LinkedHashMap<>();
        Map<String, Integer> ended = new LinkedHashMap<>();
        for (String r : List.of(PlayerEndReason.LEFT, PlayerEndReason.TIMED_OUT, PlayerEndReason.KICKED,
                PlayerEndReason.TURNED_AWAY)) {
            ended.put(r, 0);
        }
        List<long[]> sweep = new ArrayList<>();
        Map<String, Set<String>> playersByDay = new TreeMap<>();
        double totalMinutes = 0;

        for (PlayerSessionStore.Row row : rows) {
            long end = row.leave() != null ? row.leave() : row.join();
            if (end < cutoff || (earlier && end > windowEnd)) {
                continue;
            }
            String key = row.player().toLowerCase(Locale.ROOT);
            boolean isOnline = online.contains(key);
            boolean turnedAway = PlayerEndReason.TURNED_AWAY.equals(row.reason());
            boolean open = row.leave() == null;
            // An open row counts only while the player is in the game; otherwise it is a leftover from a crash.
            long until = open ? (isOnline ? nowEpoch : row.join()) : row.leave();
            double minutes = Math.max(0, until - row.join()) / 60.0;
            minutes = Math.round(minutes * 10.0) / 10.0;

            PlayerAcc acc = byPlayer.computeIfAbsent(key, k -> new PlayerAcc(row.player()));
            acc.minutes += minutes;
            JsonObject s = new JsonObject();
            s.addProperty("join", Instant.ofEpochSecond(row.join()).toString());
            if (!open) {
                s.addProperty("leave", Instant.ofEpochSecond(row.leave()).toString());
            }
            s.addProperty("minutes", minutes);
            if (!open && row.reason() != null) {
                s.addProperty("end_reason", row.reason());
            }
            acc.sessions.add(new Object[] {row.join(), s});

            if (!open && row.reason() != null) {
                ended.merge(row.reason(), 1, Integer::sum);
            }
            if (turnedAway) {
                continue;
            }
            acc.joined = true;
            totalMinutes += minutes;
            if (until > row.join()) {
                sweep.add(new long[] {row.join(), 1});
                sweep.add(new long[] {until, -1});
            }
            String day = Instant.ofEpochSecond(row.join()).atZone(zone).toLocalDate().toString();
            playersByDay.computeIfAbsent(day, d -> new java.util.HashSet<>()).add(key);
        }

        JsonObject out = new JsonObject();
        JsonObject week = new JsonObject();
        week.addProperty("unique_players", byPlayer.values().stream().filter(a -> a.joined).count());
        week.addProperty("total_hours", Math.round(totalMinutes / 60.0 * 10.0) / 10.0);
        week.add("peak", peak(sweep));
        String busiest = null;
        int best = 0;
        for (Map.Entry<String, Set<String>> e : playersByDay.entrySet()) {
            if (e.getValue().size() > best) {
                best = e.getValue().size();
                busiest = e.getKey();
            }
        }
        if (busiest != null) {
            week.addProperty("busiest_day", busiest);
        }
        JsonObject endedJson = new JsonObject();
        ended.forEach(endedJson::addProperty);
        week.add("ended", endedJson);
        out.add("week", week);

        List<Map.Entry<String, PlayerAcc>> ordered = new ArrayList<>(byPlayer.entrySet());
        ordered.sort(Comparator.<Map.Entry<String, PlayerAcc>>comparingDouble(e -> -e.getValue().minutes)
                .thenComparing(e -> e.getValue().name.toLowerCase(Locale.ROOT)));
        JsonArray players = new JsonArray();
        for (Map.Entry<String, PlayerAcc> e : ordered) {
            PlayerAcc acc = e.getValue();
            String key = e.getKey();
            JsonObject p = new JsonObject();
            p.addProperty("name", acc.name);
            String uuid = uuids.get(key);
            if (uuid != null) {
                p.addProperty("uuid", uuid);
            }
            boolean isOnline = online.contains(key);
            p.addProperty("online", isOnline);
            if (!isOnline && lastSeen.containsKey(key)) {
                p.addProperty("last_seen", Instant.ofEpochSecond(lastSeen.get(key)).toString());
            }
            p.addProperty("total_minutes", Math.round(acc.minutes * 10.0) / 10.0);
            acc.sessions.sort(Comparator.comparingLong(o -> (Long) o[0]));
            JsonArray sessions = new JsonArray();
            for (Object[] o : acc.sessions) {
                sessions.add((JsonObject) o[1]);
            }
            p.add("sessions", sessions);
            players.add(p);
        }
        out.add("players", players);
        out.addProperty("generated_at", now.toString());
        out.addProperty("days", DAYS);
        return out;
    }

    /** Lower-case name to the epoch second of the latest closed visit, from all kept history. */
    public static Map<String, Long> lastSeenByName(List<PlayerSessionStore.Row> rows) {
        Map<String, Long> out = new HashMap<>();
        for (PlayerSessionStore.Row r : rows) {
            if (r.leave() == null || PlayerEndReason.TURNED_AWAY.equals(r.reason())) {
                continue;
            }
            out.merge(r.player().toLowerCase(Locale.ROOT), r.leave(), Math::max);
        }
        return out;
    }

    /** Sweep line over join and leave points. A leave at the same second as a join comes first. */
    private static JsonObject peak(List<long[]> sweep) {
        sweep.sort(Comparator.<long[]>comparingLong(p -> p[0]).thenComparingLong(p -> p[1]));
        int now = 0;
        int best = 0;
        long bestAt = 0;
        for (long[] p : sweep) {
            now += (int) p[1];
            if (now > best) {
                best = now;
                bestAt = p[0];
            }
        }
        JsonObject peak = new JsonObject();
        peak.addProperty("count", best);
        if (best > 0) {
            peak.addProperty("at", Instant.ofEpochSecond(bestAt).toString());
        }
        return peak;
    }

    private static final class PlayerAcc {
        final String name;
        double minutes;
        boolean joined;
        final List<Object[]> sessions = new ArrayList<>();

        PlayerAcc(String name) {
            this.name = name;
        }
    }
}
