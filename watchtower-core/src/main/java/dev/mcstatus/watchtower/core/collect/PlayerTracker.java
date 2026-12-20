package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Track join/leave events within the lookback window (ported from Python).
 */
public final class PlayerTracker {

    private final ZonedDateTime windowEnd;
    private final Map<String, ZonedDateTime> online = new HashMap<>();
    private int peakConcurrent;
    private final Set<String> uniquePlayers = new HashSet<>();
    private double totalSeconds;
    private final List<JsonObject> sessions = new ArrayList<>();
    private final List<PlayerEvent> events = new ArrayList<>();
    /** What a "lost connection" line said, kept until the "left the game" line of the same player closes the session. */
    private final Map<String, String> pendingReason = new HashMap<>();
    private ZonedDateTime peakAt;

    public PlayerTracker(ZonedDateTime windowEnd) {
        this.windowEnd = windowEnd;
    }

    private void updatePeak(ZonedDateTime when) {
        if (online.size() > peakConcurrent) {
            peakConcurrent = online.size();
            peakAt = when;
        }
    }

    public void join(String name, ZonedDateTime when) {
        uniquePlayers.add(name);
        events.add(new PlayerEvent(when, "join", name));
        online.putIfAbsent(name, when);
        pendingReason.remove(name);
        updatePeak(when);
    }

    public void leave(String name, ZonedDateTime when) {
        leave(name, when, null);
    }

    /** A leave with the reason known from an earlier line; the reason a "lost connection" line left behind wins when it is null. */
    public void leave(String name, ZonedDateTime when, String reason) {
        events.add(new PlayerEvent(when, "leave", name));
        ZonedDateTime start = online.remove(name);
        if (start != null) {
            double secs = Math.max(0.0, CollectSupport.epochSeconds(when) - CollectSupport.epochSeconds(start));
            totalSeconds += secs;
            JsonObject session = new JsonObject();
            session.addProperty("player", name);
            session.addProperty("join", CollectSupport.iso(start));
            session.addProperty("leave", CollectSupport.iso(when));
            session.addProperty("minutes", Math.round(secs / 60.0 * 10.0) / 10.0);
            String why = reason != null ? reason : pendingReason.getOrDefault(name, PlayerEndReason.LEFT);
            session.addProperty("end_reason", why);
            sessions.add(session);
        }
        pendingReason.remove(name);
        updatePeak(when);
    }

    /** A "lost connection" line: the reason waits for the leave line; a refusal of a player who was never in is a turned-away row. */
    public void lostConnection(String name, String reason, boolean refused, ZonedDateTime when) {
        if (online.containsKey(name)) {
            pendingReason.put(name, reason);
        } else if (refused) {
            turnedAway(name, when);
        }
    }

    /** A join the server refused: a session of zero minutes that never counted as a player in. */
    public void turnedAway(String name, ZonedDateTime when) {
        JsonObject session = new JsonObject();
        session.addProperty("player", name);
        session.addProperty("join", CollectSupport.iso(when));
        session.addProperty("leave", CollectSupport.iso(when));
        session.addProperty("minutes", 0.0);
        session.addProperty("end_reason", PlayerEndReason.TURNED_AWAY);
        sessions.add(session);
    }

    public void disconnectAllAt(ZonedDateTime when) {
        for (String name : new ArrayList<>(online.keySet())) {
            leave(name, when);
        }
    }

    public int concurrentAt(ZonedDateTime when) {
        Set<String> atTime = new HashSet<>();
        List<PlayerEvent> sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparing(e -> e.when));
        for (PlayerEvent ev : sorted) {
            if (ev.when.isAfter(when)) {
                break;
            }
            if ("join".equals(ev.action)) {
                atTime.add(ev.name);
            } else if ("leave".equals(ev.action)) {
                atTime.remove(ev.name);
            }
        }
        return atTime.size();
    }

    public JsonObject finalizeStats() {
        for (Map.Entry<String, ZonedDateTime> entry : new ArrayList<>(online.entrySet())) {
            double secs = Math.max(0.0,
                    CollectSupport.epochSeconds(windowEnd) - CollectSupport.epochSeconds(entry.getValue()));
            totalSeconds += secs;
            JsonObject session = new JsonObject();
            session.addProperty("player", entry.getKey());
            session.addProperty("join", CollectSupport.iso(entry.getValue()));
            session.add("leave", null);
            session.addProperty("minutes", Math.round(secs / 60.0 * 10.0) / 10.0);
            sessions.add(session);
        }
        online.clear();

        JsonObject result = new JsonObject();
        result.addProperty("peak_concurrent", peakConcurrent);
        if (peakAt != null) {
            result.addProperty("peak_at", CollectSupport.iso(peakAt));
        }
        result.addProperty("unique_players", uniquePlayers.size());
        result.addProperty("player_hours", Math.round(totalSeconds / 3600.0 * 10.0) / 10.0);
        JsonArray sessionArr = new JsonArray();
        int start = Math.max(0, sessions.size() - 20);
        for (int i = start; i < sessions.size(); i++) {
            sessionArr.add(sessions.get(i));
        }
        result.add("sessions", sessionArr);
        return result;
    }

    /** Every session seen, not only the newest 20 that {@link #finalizeStats} reports. Call after it so open ones are in. */
    public List<JsonObject> allSessions() {
        return List.copyOf(sessions);
    }

    public static void replayPlayerEvents(PlayerTracker tracker, List<PlayerRawEvent> rawEvents) {
        List<PlayerRawEvent> sorted = new ArrayList<>(rawEvents);
        sorted.sort(Comparator.comparing(e -> e.when));
        for (PlayerRawEvent ev : sorted) {
            switch (ev.action) {
                case "join" -> tracker.join(ev.name, ev.when);
                case "leave" -> {
                    if (ev.reasonFor() != null) {
                        tracker.lostConnection(ev.reasonFor(), ev.reason(), ev.refused(), ev.when);
                    }
                    tracker.leave(ev.name, ev.when);
                }
                case "server_stop", "server_start" -> tracker.disconnectAllAt(ev.when);
                default -> { }
            }
        }
    }

    /**
     * One log event. {@code reason} and {@code reasonFor} are set on a "lost connection" line: why, and for whom.
     */
    public record PlayerRawEvent(ZonedDateTime when, String action, String name, String reason, String reasonFor,
                                 boolean refused) {
        public PlayerRawEvent(ZonedDateTime when, String action, String name) {
            this(when, action, name, null, null, false);
        }
    }

    private record PlayerEvent(ZonedDateTime when, String action, String name) {
    }
}
