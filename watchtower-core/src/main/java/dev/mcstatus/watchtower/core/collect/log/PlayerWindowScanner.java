package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.PlayerTracker;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Live pass over the report's log window that builds only the player stats
 * (unique players, player-hours, peak, newest sessions). Same files, same cutoff and
 * same join/leave rule as {@link LogScanner}, so the numbers match a report on the same logs.
 */
public final class PlayerWindowScanner {

    private PlayerWindowScanner() {
    }

    /** The stats the report shows, and every session behind them (the stats keep only the newest 20). */
    public record Scan(JsonObject stats, List<JsonObject> sessions) {
    }

    public static JsonObject scan(String serverDir, double cutoffEpoch, int gzipCount, Instant now) {
        return scanAll(serverDir, cutoffEpoch, gzipCount, now).stats();
    }

    public static Scan scanAll(String serverDir, double cutoffEpoch, int gzipCount, Instant now) {
        ZonedDateTime end = now.atZone(ZoneId.systemDefault());
        PlayerTracker tracker = new PlayerTracker(end);
        List<PlayerTracker.PlayerRawEvent> events = new ArrayList<>();
        ZonedDateTime[] lastStart = new ZonedDateTime[1];
        for (Path logPath : GzipLineReader.iterLogFiles(serverDir, gzipCount, cutoffEpoch)) {
            try {
                GzipLineReader.forEachLine(logPath, (lineNo, line) -> {
                    String stripped = line.stripTrailing();
                    ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
                    if (ts == null || CollectSupport.epochSeconds(ts) < cutoffEpoch) {
                        return;
                    }
                    PlayerTracker.PlayerRawEvent ev = PlayerLineEvents.fromLine(stripped, ts);
                    if (ev == null) {
                        return;
                    }
                    if ("server_start".equals(ev.action())) {
                        if (lastStart[0] != null && !ts.isAfter(lastStart[0])) {
                            return;
                        }
                        lastStart[0] = ts;
                    }
                    events.add(ev);
                });
            } catch (IOException ignored) {
                // skip unreadable log
            }
        }
        PlayerTracker.replayPlayerEvents(tracker, events);
        JsonObject stats = tracker.finalizeStats();
        return new Scan(stats, tracker.allSessions());
    }
}
