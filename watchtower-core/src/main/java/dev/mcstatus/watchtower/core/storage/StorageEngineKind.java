package dev.mcstatus.watchtower.core.storage;

import java.util.Locale;

/** Which storage engine {@code STORAGE_ENGINE} asks for. Unknown values fall back to JSON. */
public enum StorageEngineKind {
    JSON,
    SQLITE;

    /** Trimmed, case-insensitive. Null, blank and anything unknown give {@link #JSON}. */
    public static StorageEngineKind parse(String raw) {
        if (raw != null && "sqlite".equals(raw.trim().toLowerCase(Locale.ROOT))) {
            return SQLITE;
        }
        return JSON;
    }

    /** True for null, blank, {@code json} and {@code sqlite} (trimmed, any case). */
    public static boolean isRecognised(String raw) {
        if (raw == null) {
            return true;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return v.isEmpty() || v.equals("json") || v.equals("sqlite");
    }
}
