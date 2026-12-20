package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.live.LiveRawWindow;
import dev.mcstatus.watchtower.core.storage.JavaFeature;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import dev.mcstatus.watchtower.core.storage.StorageFacts;
import dev.mcstatus.watchtower.core.storage.StoragePending;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageImport;
import dev.mcstatus.watchtower.core.storage.StorageUsage;

import java.io.IOException;
import java.nio.file.Files;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** The body of {@code GET /api/storage}: which engine runs, how much disk it uses and the last move between engines. */
final class StorageApi {

    private StorageApi() {
    }

    /** True while the running server keeps its records in the database, healthy or not. */
    static boolean onSqlite(Path serverDir) {
        return handleFor(serverDir)
                .map(h -> !h.isClosed()
                        && (h.engine() == StorageHandle.Engine.SQLITE || h.engine() == StorageHandle.Engine.MEMORY))
                .orElse(false);
    }

    /** True while the world's storage is degraded (D29: read from the handle, not the static). */
    static boolean degraded(Path serverDir) {
        return handleFor(serverDir).map(h -> h.health().current().isPresent()).orElse(false);
    }

    /** The handle-owned facts for this world: last move, skipped files, availability. */
    static StorageFacts facts(Path serverDir) {
        return handleFor(serverDir).orElseGet(() -> WatchtowerStorage.handle(serverDir)).facts();
    }

    /** "import", "export", or null: which move the conf still waits to make. Read from the conf at call time. */
    static String pending(Path serverDir) {
        try {
            return StoragePending.of(WatchtowerConfStore.forServerDir(serverDir).currentFresh());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Optional<StorageHandle> handleFor(Path serverDir) {
        return StorageHandles.existing(serverDir);
    }

    static JsonObject document(Path serverDir) {
        Path root = WatchtowerFiles.root(serverDir);
        boolean sqlite = onSqlite(serverDir);
        JsonObject out = new JsonObject();
        out.addProperty("engine", sqlite ? "sqlite" : "json");
        String pending = pending(serverDir);
        out.add("pending", pending == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(pending));
        out.add("health", health(serverDir));
        out.add("usage", StorageUsage.measure(root, sqlite).toJson());
        out.add("lastMove", lastMove(serverDir));
        JsonArray skipped = new JsonArray();
        for (StorageImport.Skipped s : facts(serverDir).importSkipped()) {
            JsonObject o = new JsonObject();
            o.addProperty("file", s.file());
            o.addProperty("reason", s.reason());
            skipped.add(o);
        }
        out.add("importSkipped", skipped);
        out.add("migrationBackups", migrationBackups(root));
        out.addProperty("javaNativeAccessNote", handleFor(serverDir).map(h -> h.sqliteEngine() != null).orElse(false)
                && JavaFeature.current() >= 24);
        int running = LiveMetricsService.runningRawHours();
        out.addProperty("fullDetailHours", running);
        Integer pendingHours = sqlite ? pendingFullDetail(serverDir, running) : null;
        out.add("fullDetailPendingHours", pendingHours == null ? JsonNull.INSTANCE : new JsonPrimitive(pendingHours));
        out.add("fullDetailChoices", fullDetailChoices(StorageRoutes.FOURTEEN_DAYS_OFFERED));
        StorageFacts.Availability availability = facts(serverDir).availability(null);
        out.addProperty("sqliteAvailable", availability.available());
        out.add("sqliteUnavailableReason",
                availability.reason() == null ? JsonNull.INSTANCE : new JsonPrimitive(availability.reason()));
        out.add("latestBackup", latestBackup(root));
        String recovery = recoveryPending(serverDir);
        out.add("recoveryPending", recovery == null ? JsonNull.INSTANCE : new JsonPrimitive(recovery));
        return out;
    }

    /** The file a restore reads at the next start, with its last-modified time; null when it is missing. */
    private static com.google.gson.JsonElement latestBackup(Path root) {
        Path file = root.resolve("backups").resolve(SqliteBackup.LATEST_FILE);
        try {
            if (!Files.isRegularFile(file)) {
                return JsonNull.INSTANCE;
            }
            JsonObject o = new JsonObject();
            o.addProperty("file", SqliteBackup.LATEST_FILE);
            o.addProperty("at", Files.getLastModifiedTime(file).toInstant().toString());
            return o;
        } catch (IOException | RuntimeException e) {
            return JsonNull.INSTANCE;
        }
    }

    /** The recovery waiting for the next start ("restore", "new" or "json"), from {@code STORAGE_RECOVERY}; else null. */
    static String recoveryPending(Path serverDir) {
        try {
            return recoveryPending(WatchtowerConfStore.forServerDir(serverDir).currentFresh());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Same as {@link #recoveryPending(Path)} from a conf the caller already read; null conf gives null. */
    static String recoveryPending(WatchtowerConf conf) {
        if (conf == null) {
            return null;
        }
        try {
            String raw = conf.raw(ConfKeys.STORAGE_RECOVERY.name()).orElse(null);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            StorageRecovery.Parsed parsed = StorageRecovery.parse(raw);
            return parsed.action() == StorageRecovery.Action.UNKNOWN ? null : parsed.word();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The full-detail windows the dashboard may offer, in hours. */
    static JsonArray fullDetailChoices(boolean fourteenDays) {
        JsonArray choices = new JsonArray();
        for (int hours : new int[] {24, 72, 168}) {
            choices.add(hours);
        }
        if (fourteenDays) {
            choices.add(336);
        }
        return choices;
    }

    /** The {@code LIVE_RAW_HOURS} value waiting for the next start, or null when it matches what runs now. */
    private static Integer pendingFullDetail(Path serverDir, int running) {
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
            if (conf.raw(ConfKeys.LIVE_RAW_HOURS.name()).isEmpty()) {
                return null;
            }
            int wanted = LiveRawWindow.clampSqlite(liveRawHoursOr(conf, running));
            return wanted == running ? null : wanted;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** LIVE_RAW_HOURS as written; the given fallback when the text is blank or not a number. */
    static int liveRawHoursOr(WatchtowerConf conf, int fallback) {
        String text = conf.raw(ConfKeys.LIVE_RAW_HOURS.name()).orElse("").trim();
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static JsonObject health(Path serverDir) {
        JsonObject h = new JsonObject();
        Optional<StorageHandle> handle = handleFor(serverDir);
        Optional<StorageHealth.Snapshot> snap = handle.flatMap(x -> x.health().current());
        if (snap.isEmpty()) {
            if (handle.isPresent() && handle.get().healthUnknown()) {
                // D15: open and saving, only the start-up check did not finish. One calm line, not an Issues row.
                h.addProperty("state", "unknown");
                h.add("cause", JsonNull.INSTANCE);
                h.add("since", JsonNull.INSTANCE);
                h.addProperty("note", dev.mcstatus.watchtower.core.storage.StorageOpenSentences.healthUnknown());
                return h;
            }
            h.addProperty("state", "ok");
            h.add("cause", JsonNull.INSTANCE);
            h.add("since", JsonNull.INSTANCE);
            return h;
        }
        h.addProperty("state", snap.get().cause() == StorageHealth.Cause.DAMAGED ? "damaged" : "degraded");
        h.addProperty("cause", snap.get().cause().name());
        h.addProperty("since", snap.get().since().toString());
        return h;
    }

    private static com.google.gson.JsonElement lastMove(Path serverDir) {
        return facts(serverDir).lastMove().<com.google.gson.JsonElement>map(m -> {
            JsonObject o = new JsonObject();
            o.addProperty("kind", m.kind());
            o.addProperty("at", m.at().toString());
            o.addProperty("ok", m.ok());
            o.addProperty("message", m.message());
            return o;
        }).orElse(JsonNull.INSTANCE);
    }

    /** One entry per folder directly under {@code .migration-backup/}, newest first; the stamp in the name sorts by time. */
    private static JsonArray migrationBackups(Path root) {
        JsonArray out = new JsonArray();
        Path dir = root.resolve(".migration-backup");
        if (!Files.isDirectory(dir)) {
            return out;
        }
        List<Path> folders = new ArrayList<>();
        try (Stream<Path> children = Files.list(dir)) {
            children.filter(Files::isDirectory).forEach(folders::add);
        } catch (IOException e) {
            return out;
        }
        folders.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        for (Path folder : folders) {
            JsonObject o = new JsonObject();
            o.addProperty("folder", folder.getFileName().toString());
            o.addProperty("bytes", sizeOf(folder));
            out.add(o);
        }
        return out;
    }

    private static long sizeOf(Path folder) {
        long total = 0;
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                try {
                    total += Files.size(p);
                } catch (IOException ignored) {
                    // a file that vanished mid-count adds nothing
                }
            }
        } catch (IOException ignored) {
            // an unreadable folder counts what was read
        }
        return total;
    }
}
