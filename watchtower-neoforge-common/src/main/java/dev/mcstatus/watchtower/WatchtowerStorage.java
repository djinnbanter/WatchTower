package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteEngine;
import dev.mcstatus.watchtower.core.storage.SqliteOpenRequest;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageEngineKind;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Holds the SQLite engine for the running server. In this version nothing reads from it yet; the
 * server keeps saving to the JSON files. The conf is read first and the default engine ({@code json})
 * returns before any SQLite class is touched. The bootstrap is the only caller.
 */
public final class WatchtowerStorage {

    static final String KEY_ENGINE = "STORAGE_ENGINE";
    static final String KEY_ALLOW_NETWORK_FS = "STORAGE_SQLITE_ALLOW_NETWORK_FS";
    static final String KEY_WAL_LIMIT_MB = "STORAGE_SQLITE_WAL_SIZE_LIMIT_MB";

    private static final String FALLBACK = " WatchTower is using the JSON files.";

    /** Test seam for the Java 24 notice. */
    static volatile IntSupplier javaFeature = () -> Runtime.version().feature();

    /**
     * Test seam for "has the driver loaded yet". Null means ask the real loader. The default stays null
     * so the JSON path never names a storage class.
     */
    static volatile BooleanSupplier driverLoaded;

    private static volatile SqliteEngine engine;

    private WatchtowerStorage() {
    }

    public static void open(Path serverDir, SqliteDriverLoader.ResourceSource source, Logger log) {
        open(serverDir, null, source, log);
    }

    static void open(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source, Logger log) {
        try {
            close();
            Map<String, String> conf;
            try {
                conf = WatchtowerConfWriter.readMap(WatchtowerPaths.confPath(serverDir));
            } catch (IOException | RuntimeException e) {
                log.warn("Could not read watchtower.conf for the storage setting." + FALLBACK);
                return;
            }
            String raw = conf.get(KEY_ENGINE);
            if (!StorageEngineKind.isRecognised(raw)) {
                log.warn("STORAGE_ENGINE={} is not recognised." + FALLBACK, raw);
                return;
            }
            if (StorageEngineKind.parse(raw) != StorageEngineKind.SQLITE) {
                return;
            }
            boolean allowNetworkFs = WatchtowerConfWriter.readBool(conf, KEY_ALLOW_NETWORK_FS, false);
            int walLimitMb = WatchtowerConfWriter.readInt(conf, KEY_WAL_LIMIT_MB, 32);
            engine = SqlitePath.open(serverDir, nativeDirOverride, source, log, allowNetworkFs, walLimitMb);
        } catch (Throwable t) {
            engine = null;
            logCouldNotOpen(log, t);
        }
    }

    /** The open engine, or null when SQLite is off or did not start. */
    public static SqliteEngine engine() {
        return engine;
    }

    /** Clean stop. Safe when nothing is open; never throws. */
    public static void close() {
        SqliteEngine held = engine;
        engine = null;
        if (held != null) {
            try {
                held.close();
            } catch (Throwable ignored) {
                // the engine logs its own close failures
            }
        }
    }

    /** The disk type as shown in a log line; "unknown" when the system gave none. */
    static String diskTypeText(String type) {
        return type == null || type.isBlank() ? "unknown" : type;
    }

    private static void logCouldNotOpen(Logger log, Throwable t) {
        try {
            log.warn("SQLite could not open the WatchTower database ({})." + FALLBACK, String.valueOf(t.getMessage()), t);
        } catch (Throwable ignored) {
            // logging must not break boot
        }
    }

    /** The SQLite half. Only loaded when the conf asks for SQLite. */
    private static final class SqlitePath {

        private SqlitePath() {
        }

        static SqliteEngine open(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source,
                Logger log, boolean allowNetworkFs, int walLimitMb) {
            BooleanSupplier loadedCheck = driverLoaded != null ? driverLoaded : SqliteDriverLoader::isLoaded;
            boolean loadedBefore = loadedCheck.getAsBoolean();
            SqliteOpenRequest request = SqliteOpenRequest.defaults(WatchtowerPaths.watchtowerRoot(serverDir), source)
                    .withAllowNetworkFs(allowNetworkFs)
                    .withWalLimitMb(walLimitMb);
            if (nativeDirOverride != null) {
                request = request.withNativeDir(nativeDirOverride);
            }
            StorageOpenResult result = SqliteEngine.open(request);
            // the JVM only prints its warning when the native library loads, so say so only if that happened here
            int feature = javaFeature.getAsInt();
            boolean loadedNow = !loadedBefore && loadedCheck.getAsBoolean();
            if (feature >= 24 && (loadedNow || result.reason() == SqliteStartException.Reason.LIBRARY_BAD)) {
                log.info("Java {} prints a warning when SQLite loads. "
                        + "Start the server with --enable-native-access=ALL-UNNAMED to silence it.", feature);
            }
            if (result.unknownFsType() != null) {
                log.warn("WatchTower does not recognise this disk type ({}); continuing with SQLite.",
                        diskTypeText(result.unknownFsType()));
            }
            if (result.isOpen()) {
                log.info("SQLite storage is being prepared (database opened, schema v1). "
                        + "In this version WatchTower still saves its data in the JSON files.");
                return result.engine();
            }
            logFailure(log, result);
            return null;
        }

        private static void logFailure(Logger log, StorageOpenResult r) {
            SqliteStartException.Reason reason = r.reason() == null ? SqliteStartException.Reason.OTHER : r.reason();
            Throwable cause = r.cause();
            switch (reason) {
                case LIBRARY_MISSING, LIBRARY_BAD -> {
                    String text = "SQLite could not start on this system." + FALLBACK;
                    if (cause != null) {
                        log.warn(text, cause);
                    } else {
                        log.warn(text);
                    }
                }
                case NETWORK_FS -> log.warn("SQLite is not used on this kind of disk ({})." + FALLBACK,
                        diskTypeText(r.message()));
                case LOCK_HELD -> log.warn("Another program has the WatchTower database open." + FALLBACK);
                case NEWER_DATABASE -> log.warn("This database was made by a newer WatchTower." + FALLBACK);
                default -> {
                    log.warn("SQLite could not open the WatchTower database ({})." + FALLBACK, r.message());
                    if (cause != null) {
                        log.debug("SQLite open failure detail", cause);
                    }
                }
            }
        }
    }
}
