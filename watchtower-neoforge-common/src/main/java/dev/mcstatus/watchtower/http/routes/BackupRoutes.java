package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.RequestBodies;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.BackupExternalConfigService;
import dev.mcstatus.watchtower.BackupPendingOverlay;
import dev.mcstatus.watchtower.BackupPollScheduler;
import dev.mcstatus.watchtower.BackupScanCache;
import dev.mcstatus.watchtower.BackupVerifyScheduler;
import dev.mcstatus.watchtower.DashboardAudit;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.ModReportConfig;
import dev.mcstatus.watchtower.OpsScanService;
import dev.mcstatus.watchtower.RulebookRuntime;
import dev.mcstatus.watchtower.WatchtowerConfStore;
import dev.mcstatus.watchtower.WatchtowerConfWriter;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.analyze.BackupVerifyPolicy;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.ConfList;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import dev.mcstatus.watchtower.http.ErrorBody;

public final class BackupRoutes {
    private static final Gson GSON = new GsonBuilder().create();

    /**
     * Sets the progress of the running test restore in one locked step. If Cancel cleared the job in the
     * meantime there is no job left to update, so nothing is written (a read then a write could bring it back).
     */
    static void writeRestoreProgress(Path statePath, int pct) throws IOException {
        StateManager.batch(statePath, e -> {
            JsonObject doc = e.document();
            JsonElement job = doc.get(BackupTestRestore.STATE_KEY);
            if (job == null || !job.isJsonObject() || job.getAsJsonObject().entrySet().isEmpty()) {
                e.skipWrite();
                return;
            }
            job.getAsJsonObject().addProperty("progress_pct", pct);
        });
    }

    /** Sets the step of the running test restore. Like the progress write, a cleared job is not brought back. */
    static void writeRestoreStep(Path statePath, String step) throws IOException {
        patchRunningJob(statePath, job -> job.addProperty("step", step));
    }

    /** Records the space the test restore needs (the prescan total) and the free space it saw. */
    static void writeRestoreSpace(Path statePath, long neededBytes, long freeBytes) throws IOException {
        patchRunningJob(statePath, job -> {
            job.addProperty("needed_bytes", neededBytes);
            job.addProperty("free_bytes", freeBytes);
        });
    }

    private static void patchRunningJob(Path statePath, java.util.function.Consumer<JsonObject> patch)
            throws IOException {
        StateManager.batch(statePath, e -> {
            JsonElement job = e.document().get(BackupTestRestore.STATE_KEY);
            if (job == null || !job.isJsonObject() || job.getAsJsonObject().entrySet().isEmpty()) {
                e.skipWrite();
                return;
            }
            patch.accept(job.getAsJsonObject());
        });
    }

    private BackupRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/backups/scan", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, true, true, false, BackupRoutes::handleBackupScan),
                new Route("/api/backups/verify", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, BackupRoutes::handleBackupVerify),
                new Route("/api/backups/test-restore", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, BackupRoutes::handleBackupTestRestore),
                new Route("/api/backups/test-restore/status", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, BackupRoutes::handleBackupTestRestoreStatus),
                new Route("/api/backups/test-restore/cleanup", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, true, true, false, BackupRoutes::handleBackupTestRestoreCleanup),
                new Route("/api/backups/dirs", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, BackupRoutes::handleBackupDirs),
                new Route("/api/backups/heartbeat", Set.of("POST"), Access.TOKEN, null, RequestBodies.SMALL, Upload.NONE,
                        false, true, true, false, BackupRoutes::handleBackupHeartbeat),
                new Route("/api/backups/external", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, true, true, false, BackupRoutes::handleBackupExternal),
                new Route("/api/backups/external/test", Set.of("POST"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, true, true, false, BackupRoutes::handleBackupExternalTest));
    }

    private static void handleBackupScan(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            BackupScanCache.Answer answer = BackupScanCache.scanAnswer(
                    serverContext.serverDirectory().toString(),
                    backupScanToken(config),
                    () -> {
                        double cutoff = Instant.now().getEpochSecond()
                                - RulebookRuntime.limits().value("limit.backup.stale_hours") * 3600.0;
                        JsonObject staging = new JsonObject();
                        staging.add("optional", new JsonObject());
                        CraftyCollector.scanBackups(staging, config.serverDir(), cutoff, config);
                        JsonObject optional = staging.getAsJsonObject("optional");
                        JsonObject lastBackup = optional.has("last_backup")
                                ? optional.getAsJsonObject("last_backup") : null;
                        JsonElement inventory = optional.has("backup_inventory")
                                ? optional.get("backup_inventory") : null;
                        OpsCacheWriter.applyBackupsLive(
                                StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                                lastBackup,
                                inventory,
                RulebookRuntime.limits().value("limit.backup.stale_hours"));
                        OpsScanService.refreshIssuesLive(serverContext);
                        try {
                            BackupVerifyScheduler.get().enqueueAfterScan();
                        } catch (Exception ignored) {
                        }
                        // enqueueAfterScan failing is not a failed scan.
                        return new BackupScanCache.Snapshot(lastBackup, inventory);
                    });
            BackupScanCache.Snapshot snap = answer.snapshot();
            JsonObject out = new JsonObject();
            if (snap.lastBackup() != null) {
                out.add("last_backup", snap.lastBackup());
            }
            if (snap.backupInventory() != null) {
                out.add("backup_inventory", BackupPendingOverlay.onInventory(
                        snap.backupInventory(), BackupVerifyScheduler.get().pendingDetail()));
            }
            out.addProperty("refreshing", answer.refreshing());
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup scan failed: {}", e.toString());
            ErrorBody.send(ex, 500, "scan_failed", RulebookText.say("text.common.backup_scan_failed", RulebookText.values()));
        }
    }

    private static void handleBackupVerify(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.hasBackupDirs()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "backups_unconfigured");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            JsonObject body = req.json();
            if (body == null) {
                body = new JsonObject();
            }
            String pathStr = body.has("path") ? body.get("path").getAsString() : "";
            if (pathStr == null || pathStr.isBlank()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "missing_path");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            Path file = resolveBackupChoice(serverContext.serverDirectory(), pathStr);
            if (!BackupVerifyPolicy.isPathUnderBackupDirs(file, config, config.serverDir())) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "path_not_allowed");
                DashboardHttpServer.sendJson(ex, 403, err);
                return;
            }
            if (!Files.isRegularFile(file) && !Files.isDirectory(file)) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "not_found");
                DashboardHttpServer.sendJson(ex, 404, err);
                return;
            }
            // The check runs on the scheduler's worker, never on this HTTP thread. A path already queued or being
            // checked is not queued twice. The Desk picks up the result on its next refresh.
            var session = req.session();
            String ip = DashboardAuthHttp.clientIp(ex);
            String name = file.getFileName().toString();
            BackupVerifyScheduler.ManualResult queued = BackupVerifyScheduler.get().enqueueManual(
                    file.toString(),
                    session != null ? session.username() : null,
                    status -> DashboardAudit.record("backup_verified", session, name, status, ip));
            if (queued == BackupVerifyScheduler.ManualResult.NOT_RUNNING
                    || queued == BackupVerifyScheduler.ManualResult.STOPPED) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "verify_unavailable");
                err.addProperty("message", RulebookText.say("text.common.backup_checks_not_running",
                        RulebookText.values()));
                DashboardHttpServer.sendJson(ex, 503, err);
                return;
            }
            DashboardAudit.record("backup_verify_queued", session, name, null, ip);
            JsonObject verify = new JsonObject();
            verify.addProperty("status", BackupVerifier.STATUS_PENDING);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("path", file.toString());
            out.add("verify", verify);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup verify failed: {}", e.toString());
            ErrorBody.send(ex, 500, "verify_failed", RulebookText.say("text.common.backup_verify_failed", RulebookText.values()));
        }
    }

    private static void handleBackupTestRestore(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.backupTestRestoreEnabled()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "test_restore_disabled");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            if (BackupVerifyScheduler.get().isRestoreBusy()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "busy");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            JsonObject body = req.json();
            if (body == null) {
                body = new JsonObject();
            }
            String pathStr = body.has("path") ? body.get("path").getAsString() : "";
            if (pathStr == null || pathStr.isBlank()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "missing_path");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            Path file = resolveBackupChoice(serverContext.serverDirectory(), pathStr);
            if (!BackupVerifyPolicy.isPathUnderBackupDirs(file, config, config.serverDir())) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "path_not_allowed");
                DashboardHttpServer.sendJson(ex, 403, err);
                return;
            }
            if (!Files.isRegularFile(file)) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "not_found");
                DashboardHttpServer.sendJson(ex, 404, err);
                return;
            }
            Path serverDir = Path.of(config.serverDir()).toAbsolutePath().normalize();
            String id = BackupTestRestore.sanitizeId(
                    java.time.Instant.now().getEpochSecond() + "-" + file.getFileName());
            Path dest = BackupTestRestore.sandboxForId(serverDir, id);
            JsonObject job = BackupTestRestore.newJob(id, file.toString(), dest.toString(),
                    req.session() != null ? req.session().username() : null,
                    BackupTestRestore.sandboxRelative(serverDir, id));
            StateManager.setBackupTestRestore(WatchtowerPaths.statePath(serverContext), job);
            Path statePath = WatchtowerPaths.statePath(serverContext);
            var session = req.session();
            String ip = DashboardAuthHttp.clientIp(ex);
            BackupVerifyScheduler.get().submitRestore(() -> {
                try {
                    BackupRestoreProgress progress = new BackupRestoreProgress(() -> System.nanoTime() / 1_000_000L, pct -> {
                        try {
                            writeRestoreProgress(statePath, pct);
                        } catch (Exception ignored) {
                        }
                    });
                    JsonObject verify = BackupTestRestore.extract(file, dest, progress::update, null,
                            new BackupTestRestore.StepListener() {
                                @Override
                                public void step(String step) {
                                    try {
                                        writeRestoreStep(statePath, step);
                                    } catch (Exception ignored) {
                                    }
                                }

                                @Override
                                public void space(long neededBytes, long freeBytes) {
                                    try {
                                        writeRestoreSpace(statePath, neededBytes, freeBytes);
                                    } catch (Exception ignored) {
                                    }
                                }
                            });
                    JsonObject done = StateManager.getBackupTestRestore(statePath);
                    done.addProperty("status", "ok");
                    done.addProperty("step", "done");
                    done.addProperty("progress_pct", 100);
                    done.addProperty("finished_at", java.time.Instant.now().toString());
                    done.add("verify", verify);
                    StateManager.setBackupTestRestore(statePath, done);
                    DashboardAudit.record(
                            "backup_test_restore_ok",
                            session,
                            file.getFileName().toString(),
                            id,
                            ip);
                } catch (Exception e) {
                    try {
                        JsonObject fail = StateManager.getBackupTestRestore(statePath);
                        fail.addProperty("status", "error");
                        fail.addProperty("error", e.getMessage() != null ? e.getMessage() : "extract_failed");
                        fail.addProperty("finished_at", java.time.Instant.now().toString());
                        StateManager.setBackupTestRestore(statePath, fail);
                    } catch (Exception ignored) {
                    }
                }
            });
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("job", job);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (IllegalStateException busy) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "busy");
            DashboardHttpServer.sendJson(ex, 409, err);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup test-restore start failed: {}", e.toString());
            ErrorBody.send(ex, 500, "start_failed", RulebookText.say("text.common.backup_restore_start_failed", RulebookText.values()));
        }
    }

    private static void handleBackupTestRestoreStatus(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        Path restoreStatePath = WatchtowerPaths.statePath(serverContext);
        JsonObject job = StateManager.getBackupTestRestore(restoreStatePath);
        JsonObject settled = BackupTestRestore.interruptIfStale(
                job, BackupVerifyScheduler.get().isRestoreBusy(), java.time.Instant.now());
        if (settled != job) {
            StateManager.setBackupTestRestore(restoreStatePath, settled);
            job = settled;
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("job", job);
        DashboardHttpServer.sendJson(ex, 200, out);
    }

    public static boolean shouldRejectCleanupBecauseBusy(boolean restoreBusy, String jobStatus) {
        if (restoreBusy) {
            return true;
        }
        return jobStatus != null && "running".equalsIgnoreCase(jobStatus.trim());
    }

    private static void handleBackupTestRestoreCleanup(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            JsonObject persistedJob = BackupTestRestore.interruptIfStale(
                    StateManager.getBackupTestRestore(WatchtowerPaths.statePath(serverContext)),
                    BackupVerifyScheduler.get().isRestoreBusy(), java.time.Instant.now());
            String persistedStatus = persistedJob != null && persistedJob.has("status")
                    ? persistedJob.get("status").getAsString() : null;
            if (shouldRejectCleanupBecauseBusy(BackupVerifyScheduler.get().isRestoreBusy(), persistedStatus)) {
                JsonObject err = new JsonObject();
                err.addProperty("error", "busy");
                err.addProperty("message", "Test restore is still running — wait for it to finish before Cleanup.");
                DashboardHttpServer.sendJson(ex, 409, err);
                return;
            }
            JsonObject body = req.json();
            if (body == null) {
                body = new JsonObject();
            }
            String id = body.has("id") ? body.get("id").getAsString() : "";
            if (id == null || id.isBlank()) {
                JsonObject job = StateManager.getBackupTestRestore(WatchtowerPaths.statePath(serverContext));
                if (job.has("id")) {
                    id = job.get("id").getAsString();
                }
            }
            if (id == null || id.isBlank()) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "missing_id");
                DashboardHttpServer.sendJson(ex, 400, err);
                return;
            }
            Path serverDir = Path.of(config.serverDir()).toAbsolutePath().normalize();
            BackupTestRestore.deleteSandbox(serverDir, id);
            StateManager.setBackupTestRestore(WatchtowerPaths.statePath(serverContext), new JsonObject());
            DashboardAudit.record(
                    "backup_test_restore_cleanup",
                    req.session(),
                    id,
                    null,
                    DashboardAuthHttp.clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup test-restore cleanup failed: {}", e.toString());
            ErrorBody.send(ex, 500, "cleanup_failed", RulebookText.say("text.common.backup_cleanup_failed", RulebookText.values()));
        }
    }

    /** A folder the picker sent. Relative choices are under the server directory, then stored absolute. */
    public static Path resolveBackupChoice(Path serverDir, String raw) {
        Path candidate = Path.of(raw.strip());
        if (!candidate.isAbsolute()) {
            candidate = serverDir.resolve(candidate).normalize();
        }
        return candidate.toAbsolutePath().normalize();
    }

    /** The 400 sentence when a backup folder name holds a double quote (a conf list cannot store one), else null. */
    public static String backupDirsRefusal(List<String> dirs) {
        for (String d : dirs) {
            if (d != null && d.indexOf('"') >= 0) {
                return "A folder name cannot contain a double quote.";
            }
        }
        return null;
    }

    public static String backupScanToken(ReportConfig config) {
        return ConfList.join(config.backupDirs()) + "\n" + config.backupDir();
    }

    private static void handleBackupDirs(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        List<String> dirs = new ArrayList<>();
        if (json.has("dirs") && json.get("dirs").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("dirs")) {
                if (el.isJsonPrimitive()) {
                    String d = el.getAsString().strip();
                    if (!d.isEmpty()) {
                        dirs.add(d);
                    }
                }
            }
        }
        if (dirs.isEmpty()) {
            DashboardHttpServer.send(ex, 400, "text/plain", "Missing dirs");
            return;
        }
        String quoteRefusal = backupDirsRefusal(dirs);
        if (quoteRefusal != null) {
            // Refused here, before ConfList.join runs and before anything is written.
            JsonObject err = new JsonObject();
            err.addProperty("error", quoteRefusal);
            DashboardHttpServer.sendJson(ex, 400, err);
            return;
        }
        List<String> stored = new ArrayList<>();
        Path serverDir = serverContext.serverDirectory();
        for (String d : dirs) {
            Path candidate = resolveBackupChoice(serverDir, d);
            if (!Files.isDirectory(candidate)) {
                DashboardHttpServer.send(ex, 400, "text/plain", "Not a directory: " + d);
                return;
            }
            stored.add(candidate.toString());
        }
        try {
            // Authoritative list from the dashboard — replace BACKUP_DIRS (do not merge leftovers).
            String joined = ConfList.join(stored);
            Map<ConfKey, String> changes = new LinkedHashMap<>();
            changes.put(ConfKeys.BACKUP_DIRS, joined);
            changes.put(ConfKeys.BACKUP_DIR, stored.get(0));
            WatchtowerConfStore.forServerDir(serverContext.serverDirectory()).write(changes);

            ReportConfig config = ModReportConfig.forServer(serverContext);
            BackupScanCache.Answer answer = BackupScanCache.scanAnswer(
                    serverContext.serverDirectory().toString(),
                    backupScanToken(config),
                    () -> {
                        double cutoff = Instant.now().getEpochSecond()
                                - RulebookRuntime.limits().value("limit.backup.stale_hours") * 3600.0;
                        JsonObject staging = new JsonObject();
                        staging.add("optional", new JsonObject());
                        CraftyCollector.scanBackups(staging, config.serverDir(), cutoff, config);
                        JsonObject optional = staging.getAsJsonObject("optional");
                        JsonObject lastBackup = optional.has("last_backup")
                                ? optional.getAsJsonObject("last_backup") : null;
                        JsonElement inventory = optional.has("backup_inventory")
                                ? optional.get("backup_inventory") : null;
                        OpsCacheWriter.applyBackupsLive(
                                StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                                lastBackup,
                                inventory,
                RulebookRuntime.limits().value("limit.backup.stale_hours"));
                        OpsScanService.refreshIssuesLive(serverContext);
                        return new BackupScanCache.Snapshot(lastBackup, inventory);
                    });
            BackupScanCache.Snapshot snap = answer.snapshot();

            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("backup_dirs", joined);
            JsonArray savedArr = new JsonArray();
            for (String d : stored) {
                savedArr.add(d);
            }
            out.add("saved_dirs", savedArr);
            if (snap.lastBackup() != null) {
                out.add("last_backup", snap.lastBackup());
            }
            if (snap.backupInventory() != null) {
                out.add("backup_inventory", BackupPendingOverlay.onInventory(
                        snap.backupInventory(), BackupVerifyScheduler.get().pendingDetail()));
            }
            out.addProperty("refreshing", answer.refreshing());
            try {
                BackupPollScheduler.get().refreshSchedule();
            } catch (Exception e) {
                ModRuntime.logger().warn("Failed to refresh backup poll schedule after dirs save: {}", e.toString());
            }
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (WatchtowerConfWriter.ConfValueRefused e) {
            JsonObject err = new JsonObject();
            err.addProperty("error", WatchtowerConfWriter.LINE_BREAK_REFUSAL);
            DashboardHttpServer.sendJson(ex, 400, err);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup dirs save failed: {}", e.toString());
            ErrorBody.send(ex, 500, "save_failed", RulebookText.say("text.common.backup_save_failed", RulebookText.values()));
        }
    }

    private static void handleBackupExternal(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        JsonObject json = req.json();
        try {
            Path conf = WatchtowerPaths.confPath(serverContext);
            BackupExternalConfigService.ApplyResult applied = BackupExternalConfigService.apply(conf, json);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("settings", DashboardHttpServer.buildSettingsJson(serverContext));
            if (applied.hasGeneratedToken()) {
                out.addProperty("backup_webhook_token", applied.generatedToken());
            }
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            JsonObject err = new JsonObject();
            err.addProperty("error", WatchtowerConfWriter.isLineBreakRefusal(e)
                    ? WatchtowerConfWriter.LINE_BREAK_REFUSAL : e.getMessage());
            DashboardHttpServer.sendJson(ex, 400, err);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup external config save failed: {}", e.toString());
            ErrorBody.send(ex, 500, "save_failed", RulebookText.say("text.common.backup_save_failed", RulebookText.values()));
        }
    }

    private static void handleBackupExternalTest(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.isExternalBackupConfigured()) {
                DashboardHttpServer.send(ex, 400, "text/plain", "External backup not configured");
                return;
            }
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonObject body = new JsonObject();
            body.addProperty("status", "ok");
            body.addProperty("source", "dashboard-test");
            JsonObject backupExternal = persistBackupHeartbeat(serverContext, body, config, "dashboard-test", now);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("backup_external", backupExternal);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup external test failed: {}", e.toString());
            ErrorBody.send(ex, 500, "test_failed", RulebookText.say("text.common.backup_external_test_failed", RulebookText.values()));
        }
    }

    private static void handleBackupHeartbeat(Request req) throws IOException {
        HttpExchange ex = req.exchange();
        ServerContext serverContext = req.server();
        if (serverContext == null) {
            DashboardHttpServer.send(ex, 503, "text/plain", "Server not ready");
            return;
        }
        ReportConfig config;
        try {
            config = ModReportConfig.forServer(serverContext);
        } catch (IOException e) {
            DashboardHttpServer.send(ex, 500, "text/plain", "Config error");
            return;
        }
        String expectedToken = config.backupWebhookToken();
        if (expectedToken == null || expectedToken.isBlank()) {
            DashboardHttpServer.send(ex, 404, "text/plain", "Webhook not enabled");
            return;
        }
        if (!requireBackupWebhookAuth(ex, expectedToken)) {
            DashboardHttpServer.send(ex, 401, "text/plain", "Unauthorized");
            return;
        }
        String body = new String(req.body(), StandardCharsets.UTF_8);
        JsonObject json = body != null && !body.isBlank()
                ? GSON.fromJson(body, JsonObject.class) : new JsonObject();
        try {
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonObject backupExternal = persistBackupHeartbeat(serverContext, json, config, "webhook", now);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("backup_external", backupExternal);
            DashboardHttpServer.sendJson(ex, 200, out);
        } catch (Exception e) {
            ModRuntime.logger().warn("Backup heartbeat failed: {}", e.toString());
            ErrorBody.send(ex, 500, "heartbeat_failed", RulebookText.say("text.common.backup_heartbeat_failed", RulebookText.values()));
        }
    }

    private static JsonObject persistBackupHeartbeat(
            ServerContext serverContext,
            JsonObject json,
            ReportConfig config,
            String via,
            ZonedDateTime now
    ) throws IOException {
        JsonObject payload = ExternalBackupDetector.buildHeartbeatPayload(json, now);
        Path markerPath = ExternalBackupDetector.resolveMarkerPath(
                serverContext.serverDirectory().toAbsolutePath().toString(), config);
        if (markerPath != null) {
            ExternalBackupDetector.writeMarker(markerPath, payload);
        }
        JsonObject backupExternal = ExternalBackupDetector.normalizePayload(
                payload, markerPath, config.backupWarnDays(), via, now, RulebookRuntime.limits());
        OpsCacheWriter.applyBackupExternal(
                StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                backupExternal);
        return backupExternal;
    }

    private static boolean requireBackupWebhookAuth(HttpExchange ex, String expectedToken) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return constantTimeEquals(auth.substring(7).strip(), expectedToken);
        }
        String headerToken = ex.getRequestHeaders().getFirst("X-Watchtower-Backup-Token");
        if (headerToken != null) {
            return constantTimeEquals(headerToken.strip(), expectedToken);
        }
        return false;
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] left = a.getBytes(StandardCharsets.UTF_8);
        byte[] right = b.getBytes(StandardCharsets.UTF_8);
        if (left.length != right.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < left.length; i++) {
            diff |= left[i] ^ right[i];
        }
        return diff == 0;
    }
}
