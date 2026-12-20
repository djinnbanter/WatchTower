package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.Files;
import java.nio.file.Path;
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

    /**
     * What a server gets when {@code STORAGE_ENGINE} is set: the key's word. When it is absent or blank (decision of
     * 14 Dec 2026): a database file already there means SQLITE; old JSON records and no database mean JSON, so an
     * existing install does not move on its own; a fresh folder gets SQLITE.
     */
    public static StorageEngineKind forServer(String raw, Path serverDir) {
        if (raw != null && !raw.isBlank()) {
            return parse(raw);
        }
        if (Files.isRegularFile(WatchtowerFiles.database(serverDir))) {
            return SQLITE;
        }
        return jsonRecordsExist(serverDir) ? JSON : SQLITE;
    }

    /** True when the watchtower folder already holds records saved as JSON by an earlier version. */
    public static boolean jsonRecordsExist(Path serverDir) {
        // The JSON record files are named in StorageImport, the one storage class allowed to name the ops-cache path.
        return StorageImport.jsonRecordsExist(serverDir);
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
