package dev.mcstatus.watchtower.core.collect.panel;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.BackupClock;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.storage.PreMigrateBackups;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Reads and writes external backup heartbeat markers for off-disk backup providers.
 */
public final class ExternalBackupDetector {

    public static final String DEFAULT_MARKER_REL = "watchtower/backup-heartbeat.json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private ExternalBackupDetector() {
    }

    public static boolean isConfigured(ReportConfig config) {
        if (config == null) {
            return false;
        }
        return config.isExternalBackupConfigured();
    }

    /**
     * Configured means the owner set a marker path or a webhook token, or a heartbeat file already sits at the
     * default path (something did report). The default path alone, with no file, is not a setup.
     */
    public static boolean isConfigured(String serverDir, ReportConfig config) {
        if (config == null) {
            return false;
        }
        if (config.isExternalBackupConfigured()) {
            return true;
        }
        String rel = config.backupExternalMarker();
        if (rel == null || rel.isBlank() || serverDir == null || serverDir.isBlank()) {
            return false;
        }
        Path p = resolveMarkerPath(serverDir, config);
        return p != null && Files.isRegularFile(p) && !PreMigrateBackups.isPreMigrate(p);
    }

    public static Path resolveMarkerPath(String serverDir, ReportConfig config) {
        String rel = config != null ? config.backupExternalMarker() : "";
        if (rel == null || rel.isBlank()) {
            return null;
        }
        Path p = Path.of(rel);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        if (serverDir == null || serverDir.isBlank()) {
            return p.normalize();
        }
        return Path.of(serverDir, rel).normalize();
    }

    public static JsonObject readForReport(String serverDir, ReportConfig config) {
        return read(serverDir, config, "file", null);
    }

    public static JsonObject readForReport(String serverDir, ReportConfig config, LimitResolver limits) {
        return read(serverDir, config, "file", limits);
    }

    public static JsonObject read(String serverDir, ReportConfig config, String via) {
        return read(serverDir, config, via, null);
    }

    public static JsonObject read(String serverDir, ReportConfig config, String via, LimitResolver limits) {
        if (!isConfigured(serverDir, config)) {
            return notConfiguredBlock();
        }
        Path markerPath = resolveMarkerPath(serverDir, config);
        if (markerPath == null) {
            if (config.backupWebhookToken() != null && !config.backupWebhookToken().isBlank()) {
                return missingBlock(null, via, config.backupWarnDays());
            }
            return notConfiguredBlock();
        }
        return readMarker(markerPath, config.backupWarnDays(), via, limits);
    }

    public static JsonObject readMarker(Path markerPath, int warnDays, String via) {
        return readMarker(markerPath, warnDays, via, null);
    }

    /** {@code limits} supplies {@code limit.backup.running_max_hours}; null uses the built-in book. */
    public static JsonObject readMarker(Path markerPath, int warnDays, String via, LimitResolver limits) {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        JsonObject block = new JsonObject();
        block.addProperty("configured", true);
        block.addProperty("via", via != null ? via : "file");
        if (markerPath != null) {
            block.addProperty("marker_path", markerPath.toString());
        }
        block.addProperty("received_at", now.format(ISO));

        // A pre-migrate storage copy is never the heartbeat: it reads as no marker at all.
        if (markerPath == null || !Files.isRegularFile(markerPath) || PreMigrateBackups.isPreMigrate(markerPath)) {
            applyStatus(block, "missing", warnDays, null, now);
            return block;
        }

        try {
            String raw = Files.readString(markerPath, StandardCharsets.UTF_8);
            JsonObject payload = JsonParser.parseString(raw).getAsJsonObject();
            return normalizePayload(payload, markerPath, warnDays, via, now, limits);
        } catch (Exception e) {
            JsonObject err = new JsonObject();
            err.addProperty("configured", true);
            err.addProperty("via", via != null ? via : "file");
            err.addProperty("marker_path", markerPath.toString());
            err.addProperty("received_at", now.format(ISO));
            err.addProperty("status", "missing");
            err.addProperty("detail", "Could not read heartbeat file: " + safeMessage(e));
            err.addProperty("stale", true);
            return err;
        }
    }

    public static JsonObject normalizePayload(
            JsonObject payload,
            Path markerPath,
            int warnDays,
            String via,
            ZonedDateTime receivedAt
    ) {
        return normalizePayload(payload, markerPath, warnDays, via, receivedAt, null);
    }

    public static JsonObject normalizePayload(
            JsonObject payload,
            Path markerPath,
            int warnDays,
            String via,
            ZonedDateTime receivedAt,
            LimitResolver limits
    ) {
        JsonObject block = new JsonObject();
        block.addProperty("configured", true);
        block.addProperty("via", via != null ? via : "file");
        if (markerPath != null) {
            block.addProperty("marker_path", markerPath.toString());
        }
        block.addProperty("received_at", receivedAt.format(ISO));

        String lastAt = Json.str(payload, "last_at", null);
        if (lastAt != null) {
            block.addProperty("last_at", lastAt);
        }
        String source = Json.str(payload, "source", null);
        if (source != null) {
            block.addProperty("source", source);
        }
        String detail = Json.str(payload, "detail", null);
        if (detail != null) {
            block.addProperty("detail", detail);
        }
        String remoteUri = Json.str(payload, "remote_uri", null);
        if (remoteUri != null) {
            block.addProperty("remote_uri", remoteUri);
        }
        Double sizeGb = jsonDouble(payload, "size_gb");
        if (sizeGb != null) {
            block.addProperty("size_gb", sizeGb);
        }

        String markerStatus = Json.str(payload, "status", null);
        if (markerStatus == null || markerStatus.isBlank()) {
            markerStatus = lastAt != null ? "success" : "missing";
        }
        markerStatus = markerStatus.toLowerCase(Locale.ROOT);

        if ("running".equals(markerStatus)) {
            block.addProperty("status", "running");
            block.addProperty("stale", false);
            // "Running since" is the heartbeat's last_at. Past the limit the row stays running but is flagged.
            Instant since = lastAt == null ? null : TimeParse.parseTime(lastAt);
            if (since != null) {
                long ageMs = Duration.between(since, receivedAt.toInstant()).toMillis();
                if (BackupClock.isAhead(ageMs)) {
                    BackupClock.markAgeUnknown(block, true);
                } else {
                    double hours = BackupClock.clampedAgeMs(ageMs) / 3_600_000.0;
                    double max = BackupClock.runningMaxHours(limits);
                    if (hours > max) {
                        block.addProperty("stale", true);
                        block.addProperty("detail", BackupClock.runningTooLongText(hours, max));
                    }
                }
            }
            return block;
        }
        if ("failed".equals(markerStatus)) {
            block.addProperty("status", "failed");
            block.addProperty("stale", true);
            return block;
        }
        if (lastAt == null) {
            applyStatus(block, "missing", warnDays, null, receivedAt);
            if (detail == null && payload.has("last_at") && !payload.get("last_at").isJsonNull()) {
                block.addProperty("detail", "last_at in heartbeat is not text");
            }
            return block;
        }

        Instant instant = TimeParse.parseTime(lastAt);
        if (instant == null) {
            block.addProperty("status", "missing");
            block.addProperty("detail", detail != null ? detail : "Invalid last_at in heartbeat");
            block.addProperty("stale", true);
            return block;
        }

        applyStatus(block, "success", warnDays, instant, receivedAt);
        if ("failed".equals(markerStatus)) {
            block.addProperty("status", "failed");
            block.addProperty("stale", true);
        }
        return block;
    }

    public static void writeMarker(Path markerPath, JsonObject payload) throws IOException {
        if (markerPath == null) {
            throw new IOException("marker path required");
        }
        Path parent = markerPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        SafeFiles.writeString(markerPath, GSON.toJson(payload));
    }

    public static JsonObject buildHeartbeatPayload(JsonObject body, ZonedDateTime now) {
        JsonObject payload = new JsonObject();
        String lastAt = Json.str(body, "last_at", null);
        if (lastAt == null || lastAt.isBlank()) {
            payload.addProperty("last_at", now.format(ISO));
        } else {
            payload.addProperty("last_at", lastAt);
        }
        copyIfPresent(body, payload, "source");
        copyIfPresent(body, payload, "status");
        copyIfPresent(body, payload, "detail");
        copyIfPresent(body, payload, "remote_uri");
        if (body.has("size_gb") && !body.get("size_gb").isJsonNull()) {
            payload.add("size_gb", body.get("size_gb"));
        }
        return payload;
    }

    private static void applyStatus(
            JsonObject block,
            String baseStatus,
            int warnDays,
            Instant lastAt,
            ZonedDateTime receivedAt
    ) {
        if (lastAt == null) {
            block.addProperty("status", baseStatus);
            block.addProperty("stale", !"success".equals(baseStatus) && !"running".equals(baseStatus));
            return;
        }
        long ageMs = Duration.between(lastAt, receivedAt.toInstant()).toMillis();
        if (BackupClock.isAhead(ageMs)) {
            // Ahead of the server clock: no age, and not stale. The status stays what the heartbeat said.
            block.addProperty("status", baseStatus);
            block.addProperty("stale", false);
            BackupClock.markAgeUnknown(block, true);
            return;
        }
        ageMs = BackupClock.clampedAgeMs(ageMs);
        double ageDays = ageMs / 86_400_000.0;
        double ageHours = ageMs / 3_600_000.0;
        block.addProperty("age_days", Math.round(ageDays * 10.0) / 10.0);
        block.addProperty("age_hours", Math.round(ageHours * 10.0) / 10.0);
        boolean stale = ageDays > warnDays;
        block.addProperty("stale", stale);
        if ("success".equals(baseStatus) && stale) {
            block.addProperty("status", "stale");
        } else {
            block.addProperty("status", baseStatus);
        }
    }

    private static JsonObject notConfiguredBlock() {
        JsonObject block = new JsonObject();
        block.addProperty("configured", false);
        block.addProperty("status", "unconfigured");
        return block;
    }

    private static JsonObject missingBlock(Path markerPath, String via, int warnDays) {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        JsonObject block = new JsonObject();
        block.addProperty("configured", true);
        block.addProperty("via", via != null ? via : "file");
        if (markerPath != null) {
            block.addProperty("marker_path", markerPath.toString());
        }
        block.addProperty("received_at", now.format(ISO));
        applyStatus(block, "missing", warnDays, null, now);
        return block;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    private static Double jsonDouble(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        return o.get(key).getAsDouble();
    }

    private static String safeMessage(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
