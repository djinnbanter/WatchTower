package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.LogReader;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.PlayerNames;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;

/**
 * Builds pre-crash context (TPS, chunk gen, commands) for a crash timestamp.
 */
public final class PreCrashContextBuilder {

    private static final int DEFAULT_WINDOW_MINUTES = 10;
    private static final int MAX_COMMANDS = 15;
    private static final int MAX_LOG_TAIL = 8;
    private static final int LOG_TAIL_LINES = 12_000;

    private PreCrashContextBuilder() {
    }

    public static JsonObject build(
            long crashEpochSec,
            int windowMinutes,
            LiveHistoryStore store,
            Path logPath,
            JsonObject optional,
            JsonArray events) {
        int minutes = windowMinutes > 0 ? windowMinutes : DEFAULT_WINDOW_MINUTES;
        JsonObject live = store != null ? store.getWindowBefore(crashEpochSec, minutes) : null;
        return buildFromWindow(crashEpochSec, minutes, live, readLogLines(logPath), optional, events);
    }

    /**
     * Same as {@link #build} for a log that was already read (see {@link #readLogLines}), so the build does no
     * file access. {@code logLines} is null when the log is missing or unreadable.
     */
    public static JsonObject buildFromLines(
            long crashEpochSec,
            int windowMinutes,
            LiveHistoryStore store,
            List<String> logLines,
            JsonObject optional,
            JsonArray events) {
        int minutes = windowMinutes > 0 ? windowMinutes : DEFAULT_WINDOW_MINUTES;
        JsonObject live = store != null ? store.getWindowBefore(crashEpochSec, minutes) : null;
        return buildFromWindow(crashEpochSec, minutes, live, logLines, optional, events);
    }

    /** The last lines of the log, or null when the file is missing or cannot be read. */
    public static List<String> readLogLines(Path logPath) {
        return readLogLines(logPath, null);
    }

    /** Same, and unreadable bytes go to the staging warnings (staging may be null). */
    public static List<String> readLogLines(Path logPath, JsonObject staging) {
        if (logPath == null || !Files.isRegularFile(logPath)) {
            return null;
        }
        try {
            return tailLines(logPath, LOG_TAIL_LINES, staging);
        } catch (IOException e) {
            return null;
        }
    }

    /** Same as {@link #build} with the live window read from a {@link MetricsStore}. */
    public static JsonObject buildWithMetrics(
            long crashEpochSec,
            int windowMinutes,
            MetricsStore metrics,
            Path logPath,
            JsonObject optional,
            JsonArray events) {
        int minutes = windowMinutes > 0 ? windowMinutes : DEFAULT_WINDOW_MINUTES;
        JsonObject live = metrics != null ? metrics.liveWindowBefore(crashEpochSec, minutes) : null;
        return buildFromWindow(crashEpochSec, minutes, live, readLogLines(logPath), optional, events);
    }

    /** As {@link #buildWithMetrics}, from a live window the caller already read (for example from memory). */
    public static JsonObject buildWithWindow(
            long crashEpochSec,
            int windowMinutes,
            JsonObject liveWindow,
            Path logPath,
            JsonObject optional,
            JsonArray events) {
        int minutes = windowMinutes > 0 ? windowMinutes : DEFAULT_WINDOW_MINUTES;
        return buildFromWindow(crashEpochSec, minutes, liveWindow, readLogLines(logPath), optional, events);
    }

    private static JsonObject buildFromWindow(
            long crashEpochSec,
            int minutes,
            JsonObject live,
            List<String> logLines,
            JsonObject optional,
            JsonArray events) {
        long startEpoch = crashEpochSec - (long) minutes * 60L;

        JsonObject out = new JsonObject();
        out.addProperty("window_minutes", minutes);

        boolean hasLive = false;
        if (live != null) {
            if (live.has("tps")) {
                out.add("tps", live.getAsJsonObject("tps"));
            }
            if (live.has("mspt")) {
                out.add("mspt", live.getAsJsonObject("mspt"));
            }
            if (live.has("players")) {
                out.add("players", live.getAsJsonObject("players"));
            }
            if (live.has("retention_hours")) {
                out.addProperty("retention_hours", live.get("retention_hours").getAsInt());
            }
            JsonObject tps = live.has("tps") ? live.getAsJsonObject("tps") : null;
            hasLive = tps != null && tps.has("points") && tps.getAsJsonArray("points").size() > 0;
        }

        JsonObject chunkGen = buildChunkGen(startEpoch, crashEpochSec, logLines, optional);
        if (chunkGen != null) {
            out.add("chunk_gen", chunkGen);
        }

        JsonArray commands = buildCommands(startEpoch, crashEpochSec, logLines, optional, events);
        if (!commands.isEmpty()) {
            out.add("commands", commands);
        }

        JsonArray logTail = buildLogTail(startEpoch, crashEpochSec, logLines);
        if (!logTail.isEmpty()) {
            out.add("log_tail", logTail);
        }

        if (!hasLive) {
            out.addProperty("unavailable_reason",
                    "Live history only covers recent uptime — no samples before this crash.");
        }
        return out;
    }

    private static JsonObject buildChunkGen(long startEpoch, long endEpoch, List<String> logLines, JsonObject optional) {
        if (optional != null && optional.has("map_render") && optional.get("map_render").isJsonObject()) {
            JsonObject mr = optional.getAsJsonObject("map_render");
            if (Json.bool(mr, "active", false)) {
                String source = Json.str(mr, "source", null);
                if (source != null && (source.toLowerCase(Locale.ROOT).contains("squaremap")
                        || source.toLowerCase(Locale.ROOT).contains("bluemap"))) {
                    JsonObject out = new JsonObject();
                    out.addProperty("active", true);
                    out.addProperty("source", source);
                    if (Json.str(mr, "last_line", null) != null) {
                        out.addProperty("last_line", Json.str(mr, "last_line", null));
                    }
                    return out;
                }
            }
        }
        JsonObject fromLog = chunkGenFromLog(startEpoch, endEpoch, logLines);
        if (fromLog != null) {
            return fromLog;
        }
        if (optional == null || !optional.has("dh_pregen")) {
            return null;
        }
        JsonObject dh = optional.getAsJsonObject("dh_pregen");
        JsonObject last = dh.has("last") ? dh.getAsJsonObject("last") : null;
        if (last == null) {
            return null;
        }
        Instant lastTime = TimeParse.parseTime(Json.str(last, "time", null));
        if (lastTime == null || lastTime.getEpochSecond() < startEpoch || lastTime.getEpochSecond() > endEpoch) {
            if (!Json.bool(dh, "pregen_active", false)) {
                return null;
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("active", Json.bool(dh, "pregen_active", false));
        out.addProperty("source", "dh_pregen");
        if (Json.str(last, "quote", null) != null) {
            out.addProperty("last_line", Json.str(last, "quote", null));
        }
        if (last.has("pct") && !last.get("pct").isJsonNull()) {
            out.addProperty("pct", last.get("pct").getAsDouble());
        }
        return out;
    }

    private static JsonObject chunkGenFromLog(long startEpoch, long endEpoch, List<String> logLines) {
        if (logLines == null) {
            return null;
        }
        JsonObject bestMap = null;
        long bestMapEpoch = 0;
        JsonObject bestDh = null;
        long bestDhEpoch = 0;
        JsonObject bestChunky = null;
        long bestChunkyEpoch = 0;
        List<String> lines = logLines;
        for (String line : lines) {
            ZonedDateTime ts = CollectSupport.parseLogTs(line);
            if (ts == null) {
                continue;
            }
            long epoch = ts.toEpochSecond();
            if (epoch < startEpoch || epoch > endEpoch) {
                continue;
            }
            if (LogPatterns.SQUAREMAP_RUNTIME.matcher(line).find()
                    && !line.toLowerCase(Locale.ROOT).contains("moddiscoverer")
                    && !line.contains(" SCAN")) {
                if (epoch >= bestMapEpoch) {
                    bestMapEpoch = epoch;
                    bestMap = new JsonObject();
                    bestMap.addProperty("active", true);
                    bestMap.addProperty("source", "squaremap");
                    bestMap.addProperty("last_line", line.strip());
                }
            } else if (LogPatterns.BLUEMAP_RUNTIME.matcher(line).find()
                    && !line.toLowerCase(Locale.ROOT).contains("moddiscoverer")
                    && !line.contains(" SCAN")) {
                if (epoch >= bestMapEpoch) {
                    bestMapEpoch = epoch;
                    bestMap = new JsonObject();
                    bestMap.addProperty("active", true);
                    bestMap.addProperty("source", "bluemap");
                    bestMap.addProperty("last_line", line.strip());
                }
            }
            Matcher dh = LogPatterns.PREGEN.matcher(line);
            if (dh.find()) {
                if (epoch >= bestDhEpoch) {
                    bestDhEpoch = epoch;
                    bestDh = new JsonObject();
                    bestDh.addProperty("active", true);
                    bestDh.addProperty("source", "dh_pregen");
                    bestDh.addProperty("last_line", line.strip());
                    if (dh.group(4) != null) {
                        try {
                            bestDh.addProperty("pct", Double.parseDouble(dh.group(4)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            Matcher chunkyTask = LogPatterns.CHUNKY_TASK.matcher(line);
            if (chunkyTask.find()) {
                if (epoch >= bestChunkyEpoch) {
                    bestChunkyEpoch = epoch;
                    bestChunky = new JsonObject();
                    bestChunky.addProperty("active", true);
                    bestChunky.addProperty("source", "chunky");
                    bestChunky.addProperty("last_line", line.strip());
                    try {
                        bestChunky.addProperty("pct", Double.parseDouble(chunkyTask.group(3)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else {
                Matcher chunky = LogPatterns.CHUNKY_PROGRESS.matcher(line);
                if (chunky.find()) {
                    if (epoch >= bestChunkyEpoch) {
                        bestChunkyEpoch = epoch;
                        bestChunky = new JsonObject();
                        bestChunky.addProperty("active", true);
                        bestChunky.addProperty("source", "chunky");
                        bestChunky.addProperty("last_line", line.strip());
                        try {
                            bestChunky.addProperty("pct", Double.parseDouble(chunky.group(1)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
        }
        if (bestMap != null) {
            return bestMap;
        }
        if (bestDh != null) {
            return bestDh;
        }
        return bestChunky;
    }

    private static JsonArray buildLogTail(long startEpoch, long endEpoch, List<String> logLines) {
        JsonArray out = new JsonArray();
        if (logLines == null) {
            return out;
        }
        List<String> inWindow = new ArrayList<>();
        for (String line : logLines) {
            ZonedDateTime ts = CollectSupport.parseLogTs(line);
            if (ts == null) {
                continue;
            }
            long epoch = ts.toEpochSecond();
            if (epoch < startEpoch || epoch > endEpoch) {
                continue;
            }
            inWindow.add(line.strip());
        }
        int from = Math.max(0, inWindow.size() - MAX_LOG_TAIL);
        for (int i = from; i < inWindow.size(); i++) {
            out.add(inWindow.get(i));
        }
        return out;
    }

    private static JsonArray buildCommands(
            long startEpoch,
            long endEpoch,
            List<String> logLines,
            JsonObject optional,
            JsonArray events) {
        List<CommandRow> rows = new ArrayList<>();

        if (logLines != null) {
            for (String line : logLines) {
                ZonedDateTime ts = CollectSupport.parseLogTs(line);
                if (ts == null) {
                    continue;
                }
                long epoch = ts.toEpochSecond();
                if (epoch < startEpoch || epoch > endEpoch) {
                    continue;
                }
                Matcher issued = LogPatterns.COMMAND_ISSUED.matcher(line);
                if (issued.find()) {
                    String player = extractPlayer(line);
                    rows.add(new CommandRow(epoch, CollectSupport.iso(ts), player, issued.group(1).strip(), null));
                    continue;
                }
                Matcher console = LogPatterns.CONSOLE_COMMAND.matcher(line);
                if (console.find()) {
                    rows.add(new CommandRow(epoch, CollectSupport.iso(ts), null, console.group(1).strip(), null));
                }
            }
        }

        if (optional != null && optional.has("crafty_commands")) {
            for (JsonElement el : optional.getAsJsonArray("crafty_commands")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject cmd = el.getAsJsonObject();
                Instant t = TimeParse.parseTime(Json.str(cmd, "time", null));
                if (t == null || t.getEpochSecond() < startEpoch || t.getEpochSecond() > endEpoch) {
                    continue;
                }
                String command = Json.str(cmd, "cmd", null);
                if (command == null || command.isBlank()) {
                    continue;
                }
                rows.add(new CommandRow(t.getEpochSecond(), Json.str(cmd, "time", null), null, command, "panel"));
            }
        }

        if (events != null) {
            for (JsonElement el : events) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject ev = el.getAsJsonObject();
                if (!"panel_command".equals(Json.str(ev, "type", null))) {
                    continue;
                }
                Instant t = TimeParse.parseTime(Json.str(ev, "time", null));
                if (t == null || t.getEpochSecond() < startEpoch || t.getEpochSecond() > endEpoch) {
                    continue;
                }
                String detail = Json.str(ev, "detail", null);
                if (detail == null || detail.isBlank()) {
                    continue;
                }
                rows.add(new CommandRow(t.getEpochSecond(), Json.str(ev, "time", null), null, detail, "panel"));
            }
        }

        rows.sort(Comparator.comparingLong(CommandRow::epoch).reversed());
        JsonArray out = new JsonArray();
        int limit = Math.min(MAX_COMMANDS, rows.size());
        for (int i = 0; i < limit; i++) {
            CommandRow row = rows.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("time", row.timeIso());
            if (row.player() != null) {
                o.addProperty("player", row.player());
            }
            if (row.source() != null) {
                o.addProperty("source", row.source());
            }
            o.addProperty("command", row.command());
            out.add(o);
        }
        return out;
    }

    private static String extractPlayer(String line) {
        String player = PlayerNames.beforeIssuedCommand(line);
        return player.isEmpty() ? null : player;
    }

    private static List<String> tailLines(Path path, int maxLines, JsonObject staging) throws IOException {
        List<String> all = LogReader.readAllLines(path, staging);
        if (all.size() <= maxLines) {
            return all;
        }
        return all.subList(all.size() - maxLines, all.size());
    }

    private record CommandRow(long epoch, String timeIso, String player, String command, String source) {
    }
}
