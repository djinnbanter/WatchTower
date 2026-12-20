package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogGap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Live log-stale check: {@code latest.log} mtime gap while the JVM is up.
 */
public final class LogStaleEvaluator {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private LogStaleEvaluator() {
    }

    /** True when the block says nobody is online (players_online present and 0): a quiet log is normal then. Missing means unknown. */
    public static boolean emptyServer(JsonObject block) {
        return block != null && block.has("players_online") && block.get("players_online").isJsonPrimitive()
                && block.get("players_online").getAsJsonPrimitive().isNumber()
                && block.get("players_online").getAsDouble() == 0;
    }

    public static JsonObject evaluate(Path logPath, boolean javaRunning, int staleMinutes) {
        return evaluate(logPath, javaRunning, staleMinutes, Instant.now());
    }

    public static JsonObject evaluate(Path logPath, boolean javaRunning, int staleMinutes, Instant nowInstant) {
        ZonedDateTime now = nowInstant.atZone(ZoneId.systemDefault());
        JsonObject out = new JsonObject();
        out.addProperty("checked_at", now.format(ISO));
        out.addProperty("active", false);
        if (!javaRunning || logPath == null || !Files.isRegularFile(logPath)) {
            return out;
        }
        try {
            long mtimeMs = Files.getLastModifiedTime(logPath).toMillis();
            Double gap = LogGap.minutes(logPath, null, nowInstant);
            Double raw = LogGap.rawMinutes(logPath, null, nowInstant);
            if (gap == null || raw == null) {
                return out;
            }
            out.addProperty("gap_minutes", gap);
            out.addProperty("last_mtime",
                    ZonedDateTime.ofInstant(Instant.ofEpochMilli(mtimeMs), ZoneId.systemDefault()).format(ISO));
            out.addProperty("active", raw > staleMinutes);
        } catch (IOException ignored) {
            out.addProperty("active", false);
        }
        return out;
    }
}
