package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.fs.StorageBrowseService;
import dev.mcstatus.watchtower.core.live.LiveRawWindow;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import dev.mcstatus.watchtower.core.storage.StorageFacts;
import dev.mcstatus.watchtower.core.storage.StoragePending;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.ErrorBody;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.http.routes.Deps;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GET /api/storage, and the four owner-only routes that change where WatchTower keeps its records. Each change
 * writes keys to {@code watchtower.conf} and nothing else: the change happens at the next start. A refused request
 * writes nothing and adds no audit row.
 */
final class StorageRoutes {

    /**
     * Whether the 14-day full-detail choice is offered. True only when the 14-day chart query measured under
     * 1.5 s on a full database. It measured 2.6 s on 24 Oct 2026, so it is off; see the sprint 29b ledger.
     */
    static final boolean FOURTEEN_DAYS_OFFERED = false;

    static final String BAD_REQUEST = "WatchTower could not read that request.";
    static final String SAVE_FAILED = "WatchTower could not save watchtower.conf. Nothing was changed.";

    private static final Gson GSON = new Gson();

    private StorageRoutes() {
    }

    static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/storage", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, StorageRoutes::handleStorage),
                new Route("/api/storage/browse", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, StorageRoutes::handleBrowse),
                new Route("/api/storage/engine", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.NONE,
                        true, true, true, false, StorageRoutes::handleEngineRoute),
                new Route("/api/storage/cancel", Set.of("POST"), Access.ROLE_OWNER, null, 0, Upload.NONE,
                        true, true, true, false, StorageRoutes::handleCancelRoute),
                new Route("/api/storage/recovery", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.NONE,
                        true, true, true, false, StorageRoutes::handleRecoveryRoute),
                new Route("/api/storage/full-detail", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.NONE,
                        true, true, true, false, StorageRoutes::handleFullDetailRoute));
    }

    private static void handleStorage(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        DashboardHttpServer.sendJson(req.exchange(), 200, StorageApi.document(req.server().serverDirectory()));
    }

    private static void handleBrowse(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        String path = req.query().getOrDefault("path", "");
        try {
            DashboardHttpServer.sendJson(req.exchange(), 200,
                    StorageBrowseService.browse(req.server().serverDirectory(), path));
        } catch (IllegalArgumentException e) {
            ErrorBody.send(req.exchange(), 400, "invalid_path", e.getMessage());
        }
    }

    private static void handleEngineRoute(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        handleEngine(req.exchange(), req.body(), req.server().serverDirectory());
    }

    private static void handleCancelRoute(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        handleCancel(req.exchange(), req.server().serverDirectory());
    }

    private static void handleRecoveryRoute(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        handleRecovery(req.exchange(), req.body(), req.server().serverDirectory());
    }

    private static void handleFullDetailRoute(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        handleFullDetail(req.exchange(), req.body(), req.server().serverDirectory());
    }

    /** Thrown inside a handler to send an error and write nothing. */
    private static final class Refusal extends Exception {
        final int code;

        Refusal(int code, String copy) {
            super(copy);
            this.code = code;
        }
    }

    /** What a finished change tells the audit log. */
    private record Done(String action, String detail) {
        /** The request asked for what is already set: nothing is written and no audit row is added. */
        static final Done NOTHING_CHANGED = new Done(null, null);
    }

    /** One change: the conf is written inside, and the result names the audit row. */
    private interface Step {
        Done apply(WatchtowerConf conf) throws Refusal, IOException;
    }

    static void handleEngine(HttpExchange ex, byte[] body, Path serverDir) throws IOException {
        run(ex, serverDir, conf -> {
            String wanted = text(readBody(body), "engine");
            if (!"sqlite".equals(wanted) && !"json".equals(wanted)) {
                throw new Refusal(400, BAD_REQUEST);
            }
            boolean toSqlite = "sqlite".equals(wanted);
            boolean onSqlite = StorageApi.onSqlite(serverDir);
            if (toSqlite == onSqlite) {
                throw new Refusal(409, "This server already keeps its records in "
                        + (onSqlite ? "the database." : "JSON files."));
            }
            if (StoragePending.of(conf) != null) {
                throw new Refusal(409, "A switch is already waiting for the next restart. Cancel it first.");
            }
            if (toSqlite) {
                StorageFacts.Availability availability = StorageApi.facts(serverDir).availability(conf);
                if (!availability.available()) {
                    throw new Refusal(409, "The database cannot run on this server. " + availability.reason());
                }
            } else if (StorageApi.degraded(serverDir)) {
                throw new Refusal(409, "The database has a problem, so WatchTower cannot copy it back to JSON files."
                        + " Use the recovery buttons instead.");
            }
            if (toSqlite) {
                writeKeys(serverDir, ConfKeys.STORAGE_ENGINE, "sqlite",
                        ConfKeys.STORAGE_IMPORT, StoragePending.PENDING);
                return new Done("storage_switch", "Asked to switch storage to the database at the next restart.");
            }
            // spec rev3 11.2: both keys. Boot runs the export only when STORAGE_ENGINE is not sqlite.
            writeKeys(serverDir, ConfKeys.STORAGE_ENGINE, "json",
                    ConfKeys.STORAGE_EXPORT, StoragePending.PENDING);
            return new Done("storage_switch", "Asked to switch storage back to JSON files at the next restart.");
        });
    }

    static void handleCancel(HttpExchange ex, Path serverDir) throws IOException {
        run(ex, serverDir, conf -> {
            String pending = StoragePending.of(conf);
            if (pending == null) {
                throw new Refusal(409, "There is no switch waiting to cancel.");
            }
            if ("import".equals(pending)) {
                writeKeys(serverDir, ConfKeys.STORAGE_IMPORT, "", ConfKeys.STORAGE_ENGINE, "json");
            } else {
                // the switch to JSON also set the engine key, so cancelling puts it back
                writeKeys(serverDir, ConfKeys.STORAGE_EXPORT, "", ConfKeys.STORAGE_ENGINE, "sqlite");
            }
            return new Done("storage_cancel", "Cancelled the pending storage switch.");
        });
    }

    static void handleRecovery(HttpExchange ex, byte[] body, Path serverDir) throws IOException {
        run(ex, serverDir, conf -> {
            String action = text(readBody(body), "action");
            String detail = switch (action) {
                case "restore" -> "Asked to restore the database from the last backup at the next restart.";
                case "new" -> "Asked to start a new database at the next restart.";
                case "json" -> "Asked to go back to JSON files at the next restart.";
                default -> throw new Refusal(400, BAD_REQUEST);
            };
            if (!StorageApi.degraded(serverDir)) {
                throw new Refusal(409, "The database is working. Recovery is only for a database with a problem.");
            }
            if (StorageApi.recoveryPending(conf) != null) {
                throw new Refusal(409, "A recovery is already waiting for the next restart.");
            }
            if ("restore".equals(action) && !hasBackup(serverDir)) {
                throw new Refusal(409, "There is no backup to restore yet.");
            }
            writeKeys(serverDir, ConfKeys.STORAGE_RECOVERY, action);
            return new Done("storage_recovery", detail);
        });
    }

    static void handleFullDetail(HttpExchange ex, byte[] body, Path serverDir) throws IOException {
        run(ex, serverDir, conf -> {
            int hours = hoursOf(readBody(body));
            if (!StorageApi.onSqlite(serverDir)) {
                throw new Refusal(409, "JSON files always keep 1 day of full detail."
                        + " Switch to the database to keep more.");
            }
            boolean offered = false;
            for (JsonElement choice : StorageApi.fullDetailChoices(FOURTEEN_DAYS_OFFERED)) {
                offered |= choice.getAsInt() == hours;
            }
            if (!offered) {
                throw new Refusal(409, FOURTEEN_DAYS_OFFERED ? "Pick 1, 3, 7 or 14 days." : "Pick 1, 3 or 7 days.");
            }
            if (currentFullDetailHours(conf) == hours) {
                return Done.NOTHING_CHANGED;
            }
            writeKeys(serverDir, ConfKeys.LIVE_RAW_HOURS, String.valueOf(hours));
            int days = hours / 24;
            return new Done("storage_full_detail", "Set the full-detail window to " + days
                    + (days == 1 ? " day" : " days") + ", from the next restart.");
        });
    }

    /** POST only; the row holds the owner rule and the same-site check. A finished step adds one audit row and returns the fresh storage document. */
    private static void run(HttpExchange ex, Path serverDir, Step step) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        Done done;
        synchronized (WatchtowerConfWriter.CONF_LOCK) {
            try {
                // A plain parse of the file, taken under the lock so two requests cannot both see "nothing
                // pending". No cached store read while CONF_LOCK is held (R41 rule 6).
                done = step.apply(WatchtowerConf.read(WatchtowerPaths.confPath(serverDir)));
            } catch (Refusal refusal) {
                sendError(ex, refusal.code, refusal.getMessage());
                return;
            } catch (IOException saveFailed) {
                sendError(ex, 500, SAVE_FAILED);
                return;
            }
            if (done != Done.NOTHING_CHANGED) {
                DashboardAudit.record(done.action(), session, DashboardAuthHttp.requestTarget(ex), done.detail(),
                        DashboardAuthHttp.clientIp(ex));
            }
        }
        DashboardAuthHttp.sendJson(ex, 200, StorageApi.document(serverDir));
    }

    /** The full-detail hours the conf holds now; when it holds none, the window that is running. */
    private static int currentFullDetailHours(WatchtowerConf conf) {
        int running = LiveMetricsService.runningRawHours();
        try {
            if (conf == null) {
                return -1;
            }
            if (conf.raw(ConfKeys.LIVE_RAW_HOURS.name()).isEmpty()) {
                return running;
            }
            return LiveRawWindow.clampSqlite(StorageApi.liveRawHoursOr(conf, running));
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** The file a restore reads at the next start; an older dated copy alone would not restore anything. */
    private static boolean hasBackup(Path serverDir) {
        return Files.isRegularFile(WatchtowerFiles.root(serverDir).resolve("backups").resolve(SqliteBackup.LATEST_FILE));
    }

    private static JsonObject readBody(byte[] bytes) throws Refusal {
        try {
            String raw = new String(bytes == null ? new byte[0] : bytes, java.nio.charset.StandardCharsets.UTF_8);
            JsonObject body = GSON.fromJson(raw, JsonObject.class);
            if (body == null) {
                throw new Refusal(400, BAD_REQUEST);
            }
            return body;
        } catch (RuntimeException e) {
            throw new Refusal(400, BAD_REQUEST);
        }
    }

    private static String text(JsonObject body, String key) throws Refusal {
        JsonElement value = body.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new Refusal(400, BAD_REQUEST);
        }
        return value.getAsString();
    }

    private static int hoursOf(JsonObject body) throws Refusal {
        JsonElement value = body.get("hours");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new Refusal(400, BAD_REQUEST);
        }
        double number = value.getAsDouble();
        if (number != Math.rint(number) || number < 0 || number > 100_000) {
            throw new Refusal(400, BAD_REQUEST);
        }
        return (int) number;
    }

    /** Sets every pair in one read and one write, so a failed save leaves none of the keys changed. */
    private static void writeKeys(Path serverDir, Object... keysAndValues) throws IOException {
        WatchtowerConfStore.forServerDir(serverDir).write(WatchtowerConfStore.pairs(keysAndValues));
    }

    private static void sendError(HttpExchange ex, int code, String copy) throws IOException {
        JsonObject out = new JsonObject();
        out.add("error", new JsonPrimitive(copy));
        DashboardAuthHttp.sendJson(ex, code, out);
    }
}
