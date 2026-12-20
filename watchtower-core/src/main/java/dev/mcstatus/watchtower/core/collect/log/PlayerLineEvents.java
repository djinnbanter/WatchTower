package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.PlayerEndReason;
import dev.mcstatus.watchtower.core.collect.PlayerTracker.PlayerRawEvent;

import java.time.ZonedDateTime;
import java.util.regex.Matcher;

/**
 * One join/leave/start/stop rule for a log line, shared by the report scan and the live window pass.
 */
public final class PlayerLineEvents {

    private PlayerLineEvents() {
    }

    /** Returns a join, leave, server_start or server_stop event, or null when the line is none of them. */
    public static PlayerRawEvent fromLine(String stripped, ZonedDateTime ts) {
        if (stripped == null || ts == null) {
            return null;
        }
        if (StartupProfileScanner.isDoneBootLine(stripped)) {
            return new PlayerRawEvent(ts, "server_start", "");
        }
        if (stripped.contains("Stopping server")) {
            return new PlayerRawEvent(ts, "server_stop", "");
        }
        Matcher jm = LogPatterns.PLAYER_JOIN.matcher(stripped);
        if (jm.find()) {
            return new PlayerRawEvent(ts, "join", jm.group(1).strip());
        }
        Matcher jmb = LogPatterns.PLAYER_JOIN_BRACKET.matcher(stripped);
        if (jmb.find()) {
            return new PlayerRawEvent(ts, "join", jmb.group(1).strip());
        }
        Matcher jme = LogPatterns.PLAYER_JOIN_ENTITY.matcher(stripped);
        if (jme.find()) {
            return new PlayerRawEvent(ts, "join", jme.group(1).strip());
        }
        Matcher lm = LogPatterns.PLAYER_LEAVE.matcher(stripped);
        if (lm.find()) {
            return new PlayerRawEvent(ts, "leave", lm.group(1).strip());
        }
        Matcher lmb = LogPatterns.PLAYER_LEAVE_BRACKET.matcher(stripped);
        if (lmb.find()) {
            return new PlayerRawEvent(ts, "leave", lmb.group(1).strip());
        }
        Matcher lost = LogPatterns.PLAYER_LOST_CONNECTION.matcher(stripped);
        if (lost.find()) {
            String reasonText = lost.group(2);
            return new PlayerRawEvent(ts, "leave", "?", PlayerEndReason.classify(reasonText), lost.group(1).strip(),
                    PlayerEndReason.isRefusal(reasonText));
        }
        if (LogPatterns.PLAYER_DISCONNECT.matcher(stripped).find()) {
            return new PlayerRawEvent(ts, "leave", "?");
        }
        return null;
    }
}
