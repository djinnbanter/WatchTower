package dev.mcstatus.watchtower.core.live;

/** Clamps configurable full-detail retention windows for JSON vs SQLite backends. */
public final class LiveRawWindow {

    private static final int JSON_RAW_HOURS = 24;
    private static final int SQLITE_MIN_HOURS = 24;
    private static final int SQLITE_MAX_HOURS = 336;

    private LiveRawWindow() {
    }

    public static int clampJson(int rawHours) {
        return JSON_RAW_HOURS;
    }

    public static int clampSqlite(int rawHours) {
        if (rawHours < SQLITE_MIN_HOURS) {
            return SQLITE_MIN_HOURS;
        }
        if (rawHours > SQLITE_MAX_HOURS) {
            return SQLITE_MAX_HOURS;
        }
        return rawHours;
    }
}
