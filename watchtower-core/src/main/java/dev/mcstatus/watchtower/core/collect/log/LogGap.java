package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;

/**
 * One rule for the log gap, shared by the report and the live check: minutes since
 * {@code latest.log} was last written. The newest parsed line counts only when there
 * is no {@code latest.log} (a DR zip or an offline folder).
 */
public final class LogGap {

    private LogGap() {
    }

    /** The gap for display: not below 0, one decimal. */
    public static Double minutes(Path latestLog, ZonedDateTime newestLine, Instant now) {
        Double raw = rawMinutes(latestLog, newestLine, now);
        return raw == null ? null : CollectSupport.clampLogGap(raw);
    }

    /** The same gap before rounding, not below 0. Limits compare this value. */
    public static Double rawMinutes(Path latestLog, ZonedDateTime newestLine, Instant now) {
        if (latestLog != null && Files.isRegularFile(latestLog)) {
            try {
                long mtimeMs = Files.getLastModifiedTime(latestLog).toMillis();
                return Math.max(0.0, (now.toEpochMilli() - mtimeMs) / 60000.0);
            } catch (IOException ignored) {
                // fall through to the newest line
            }
        }
        if (newestLine != null) {
            return Math.max(0.0, (now.toEpochMilli() - newestLine.toInstant().toEpochMilli()) / 60000.0);
        }
        return null;
    }
}
