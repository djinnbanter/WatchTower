package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.analyze.ModRestartNudge;
import dev.mcstatus.watchtower.core.analyze.WorldRiskAnalyzer;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.mods.Mutations;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.ModJarDisable;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.collect.ModMutateImpactFingerprint;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.ModVersionRange;
import dev.mcstatus.watchtower.core.config.ModConfigService;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Dashboard HTTP handlers for assisted mod mutate ({@code /api/mods/mutate/...}).
 * Called from thin wrappers in {@link DashboardHttpServer}.
 */
public final class ModMutateHttp {
    private static final Gson GSON = new Gson();

    private ModMutateHttp() {
    }

    public static void handleStatus(
            HttpExchange ex,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        JsonObject out = new JsonObject();
        boolean busy = state != null && state.isMutateBusy();
        out.addProperty("busy", busy);
        ModMutateJob live = state != null ? state.getActiveMutateJob() : null;
        ModMutateJob active = live != null ? live.snapshot() : null;
        if (active != null) {
            out.addProperty("job_id", active.id);
            out.addProperty("kind", active.kind);
            out.addProperty("state", active.state);
            if (active.actor_name != null) {
                out.addProperty("actor", active.actor_name);
            }
            if (active.actor_id != null) {
                out.addProperty("actor_id", active.actor_id);
            }
            if (active.mod_id != null) {
                out.addProperty("mod_id", active.mod_id);
            }
        }
        boolean needsRestart = false;
        if (serverContext != null) {
            try {
                long bootEpoch = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime() / 1000L;
                JsonObject nudge = ModRestartNudge.readAndClear(WatchtowerPaths.statePath(serverContext), bootEpoch);
                needsRestart = nudge.has("active") && nudge.get("active").getAsBoolean();
                out.add("needs_restart_detail", nudge);
            } catch (Exception ignored) {
            }
        }
        out.addProperty("needs_restart", needsRestart);
        out.addProperty("live_server", true);
        DashboardAuthHttp.sendJson(ex, 200, out);
    }

    public static void handleDisable(
            HttpExchange ex, byte[] bodyBytes, ServerContext serverContext, WatchtowerRuntimeState state)
            throws IOException {
        handleDisableEnable(ex, bodyBytes, serverContext, state, true);
    }

    public static void handleEnable(
            HttpExchange ex, byte[] bodyBytes, ServerContext serverContext, WatchtowerRuntimeState state)
            throws IOException {
        handleDisableEnable(ex, bodyBytes, serverContext, state, false);
    }

    private static void handleDisableEnable(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState mutateState,
            boolean disable) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        if (mutateState.isMutateBusy()) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "mutate_busy");
            err.addProperty("error_code", "mutate_busy");
            err.addProperty("message", "A mod jar change is running — wait for it to finish");
            ModMutateJob live = mutateState.getActiveMutateJob();
            ModMutateJob active = live != null ? live.snapshot() : null;
            if (active != null) {
                err.addProperty("job_id", active.id);
            }
            DashboardAuthHttp.sendJson(ex, 409, err);
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext);
        if (!config.modDisableEnabled()) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "mod_disable_disabled");
            DashboardAuthHttp.sendJson(ex, 409, err);
            return;
        }
        JsonObject body;
        try {
            body = GSON.fromJson(bodyText(bodyBytes), JsonObject.class);
        } catch (Exception e) {
            DashboardAuthHttp.sendText(ex, 400, "Invalid JSON");
            return;
        }
        if (body == null || !body.has("jar") || body.get("jar").isJsonNull()) {
            DashboardAuthHttp.sendText(ex, 400, "jar required");
            return;
        }
        String jar = body.get("jar").getAsString().trim();
        if (jarBaseName(jar) == null) {
            sendError(ex, 400, "invalid_jar", jarNameInvalidText());
            return;
        }
        Path modsDir = serverContext.serverDirectory().resolve("mods");
        Path jarPath = modsDir.resolve(jarBaseName(jar));
        String modId = null;
        try {
            for (var entry : ModJarMetadataReader.readFromModsDir(serverContext.serverDirectory().toString())) {
                if (jar.equals(entry.jarFile()) || jar.equalsIgnoreCase(entry.jarFile())) {
                    modId = entry.id();
                    break;
                }
            }
        } catch (Exception ignored) {
            // continue without mod id
        }

        JsonObject worldRisk = new JsonObject();
        worldRisk.addProperty("level", "none");
        worldRisk.add("reasons", new JsonArray());
        if (disable && config.worldRiskEnabled() && modId != null) {
            worldRisk = WorldRiskAnalyzer.evaluateMod(
                    modId,
                    serverContext.serverDirectory(),
                    jarPath,
                    OpsScanService.liveDimensionIds(serverContext));
            boolean high = "high".equalsIgnoreCase(worldRisk.has("level") ? worldRisk.get("level").getAsString() : "");
            boolean confirmed = body.has("confirm_world_risk") && body.get("confirm_world_risk").getAsBoolean();
            if (high && !confirmed) {
                JsonObject err = new JsonObject();
                err.addProperty("ok", false);
                err.addProperty("error", "world_risk_confirm_required");
                err.add("world_risk", worldRisk);
                DashboardAuthHttp.sendJson(ex, 400, err);
                return;
            }
        }

        ModJarDisable.Result result = changeJar(modsDir, jar, disable, session,
                DashboardAuthHttp.clientIp(ex));
        if (!result.ok()) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", result.errorCode() != null ? result.errorCode() : "failed");
            err.addProperty("message", result.message());
            int code = "not_found".equals(result.errorCode()) ? 404 : 400;
            DashboardAuthHttp.sendJson(ex, code, err);
            return;
        }

        String event = disable ? "mod_disabled" : "mod_enabled";
        String detail = result.jarBefore() + " → " + result.jarAfter();

        try {
            JsonObject ev = new JsonObject();
            ev.addProperty("time", java.time.ZonedDateTime.now(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            ev.addProperty("type", event);
            ev.addProperty("detail", detail);
            ev.addProperty("source", "dashboard");
            OpsCacheWriter.applyActivityBackfillChunk(
                    StorageHandles.opsStoreForServer(serverContext.serverDirectory()),
                    java.util.List.of(ev),
                    1);
        } catch (Exception ignored) {
            // non-fatal
        }

        try {
            Path statePath = WatchtowerPaths.statePath(serverContext);
            JsonObject pending = StateManager.getModRestartPending(statePath);
            pending = ModRestartNudge.recordChange(pending, result.jarAfter(), java.time.Instant.now());
            StateManager.setModRestartPending(statePath, pending);
        } catch (Exception ignored) {
            // non-fatal
        }

        try {
            Path statePath = WatchtowerPaths.statePath(serverContext);
            JsonObject state = StateManager.loadStateObject(statePath);
            JsonArray opsBaseline = ModsInventoryDiff.loadOpsBaseline(state);
            JsonArray snap = ModsInventoryDiff.buildSnapshot(
                    serverContext.serverDirectory().toString(), opsBaseline, config.modJarDriftEnabled());
            OpsScanService.applyModsLight(serverContext, snap);
            OpsScanService.scanRunningMods(serverContext);
            recordDisableEnableHistory(serverContext, statePath, opsBaseline, snap, result, disable, session);
        } catch (Exception e) {
            ModRuntime.logger().debug("Post disable/enable rescan failed: {}", e.toString());
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("jar_before", result.jarBefore());
        out.addProperty("jar_after", result.jarAfter());
        out.add("world_risk", worldRisk);
        DashboardAuthHttp.sendJson(ex, 200, out);
    }

    /**
     * Disable or enable one jar and write the audit row for either outcome: {@code mod_disabled} / {@code mod_enabled}
     * on success, {@code mod_disable_failed} / {@code mod_enable_failed} on a refusal or failure with the reason in plain words.
     * {@link Mutations#allowed} runs first, so a path outside mods/, a non-jar or WatchTower's own jar is refused
     * before the disk is touched.
     */
    private static void recordDisableEnableHistory(
            ServerContext serverContext,
            Path statePath,
            JsonArray opsBaseline,
            JsonArray currentSnap,
            ModJarDisable.Result result,
            boolean disable,
            SessionManager.SessionState session) {
        try {
            JsonObject item = new JsonObject();
            item.addProperty("kind", disable ? "disabled" : "enabled");
            item.addProperty("jar", result.jarAfter());
            item.addProperty("prev_jar", result.jarBefore());
            JsonObject match = findSnapRowByJar(currentSnap, result.jarAfter());
            if (match == null) {
                match = findSnapRowByJar(opsBaseline, result.jarBefore());
            }
            String label = result.jarAfter();
            if (match != null) {
                String modId = dev.mcstatus.watchtower.core.util.Json.str(match, "mod_id", "");
                if (!modId.isBlank()) {
                    item.addProperty("mod_id", modId);
                }
                String displayName = dev.mcstatus.watchtower.core.util.Json.str(match, "display_name", "");
                if (!displayName.isBlank()) {
                    item.addProperty("display_name", displayName);
                    label = displayName;
                } else if (!modId.isBlank()) {
                    label = modId;
                }
                String version = dev.mcstatus.watchtower.core.util.Json.str(match, "version", "");
                if (!version.isBlank()) {
                    item.addProperty("version", version);
                }
                if (match.has("size")) {
                    item.add("size", match.get("size"));
                }
                if (match.has("mtime")) {
                    item.add("mtime", match.get("mtime"));
                }
            }
            java.time.Instant now = java.time.Instant.now();
            JsonObject entry = new JsonObject();
            entry.addProperty("at", now.toString());
            entry.addProperty("source", "watchtower");
            entry.addProperty("action", disable ? "disable" : "enable");
            if (session != null) {
                if (session.username() != null && !session.username().isBlank()) {
                    entry.addProperty("actor", session.username());
                }
                if (session.accountId() != null && !session.accountId().isBlank()) {
                    entry.addProperty("actor_id", session.accountId());
                }
            }
            entry.addProperty("summary", (disable ? "Disabled " : "Enabled ") + label);
            JsonArray items = new JsonArray();
            items.add(item);
            entry.add("items", items);

            int days = OpsScanService.modHistoryDays(serverContext);
            int max = OpsScanService.modHistoryMaxEntries(serverContext);
            ModHistoryStore.recordBatch(statePath, entry, currentSnap, now, days, max);
        } catch (Exception e) {
            ModRuntime.logger().debug("Failed to record disable/enable history: {}", e.toString());
        }
    }

    private static JsonObject findSnapRowByJar(JsonArray snap, String jar) {
        if (snap == null || jar == null || jar.isBlank()) {
            return null;
        }
        for (JsonElement el : snap) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (jar.equalsIgnoreCase(dev.mcstatus.watchtower.core.util.Json.str(row, "jar", ""))) {
                return row;
            }
        }
        return null;
    }

    static ModJarDisable.Result changeJar(
            Path modsDir, String jar, boolean disable, SessionManager.SessionState session, String ip) {
        String baseName = jarBaseName(jar);
        if (baseName == null) {
            return ModJarDisable.Result.fail("invalid_jar", jarNameInvalidText());
        }
        Path jarPath = modsDir.resolve(baseName);
        var allowed = Mutations.allowed(jarPath, modsDir);
        ModJarDisable.Result result = !allowed.ok()
                ? ModJarDisable.Result.fail("not_allowed", allowed.message())
                : disable ? ModJarDisable.disable(modsDir, jar) : ModJarDisable.enable(modsDir, jar);
        if (result.ok()) {
            DashboardAudit.record(disable ? "mod_disabled" : "mod_enabled", session, result.jarAfter(),
                    result.jarBefore() + " → " + result.jarAfter(), ip);
        } else if (session != null) {
            DashboardAudit.append(AuditEvent.of(
                    disable ? "mod_disable_failed" : "mod_enable_failed",
                    session.username(), session.accountId(), session.role(),
                    jarPath.getFileName().toString(),
                    result.message() != null ? result.message()
                            : dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                                    "text.mods.mutation.change_failed",
                                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values()), ip, AuditEvent.FAILED));
        }
        return result;
    }

    public static void handleConfigs(HttpExchange ex, byte[] bodyBytes, ServerContext serverContext)
            throws IOException {
        String method = ex.getRequestMethod();
        if (!"GET".equalsIgnoreCase(method) && !"PUT".equalsIgnoreCase(method)) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext);
        if (!config.modConfigEditEnabled()) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "mod_config_edit_disabled");
            err.addProperty("message", "Config editing is disabled (MOD_CONFIG_EDIT_ENABLED=false)");
            DashboardAuthHttp.sendJson(ex, 403, err);
            return;
        }
        Path serverDir = serverContext.serverDirectory();
        Path watchtowerDir = WatchtowerPaths.watchtowerRoot(serverContext);
        try {
            if ("GET".equalsIgnoreCase(method)) {
                String pathParam = queryParam(ex, "path");
                if (pathParam != null && !pathParam.isBlank()) {
                    DashboardAuthHttp.sendJson(ex, 200, ModConfigService.read(serverDir, pathParam));
                    return;
                }
                JsonObject out = new JsonObject();
                JsonArray files = new JsonArray();
                List<JsonObject> listed = ModConfigService.list(serverDir, watchtowerDir);
                dev.mcstatus.watchtower.core.config.ConfigOwners.attach(listed);
                for (JsonObject row : listed) {
                    files.add(row);
                }
                out.add("files", files);
                DashboardAuthHttp.sendJson(ex, 200, out);
                return;
            }
            JsonObject body;
            try {
                body = GSON.fromJson(bodyText(bodyBytes), JsonObject.class);
            } catch (Exception e) {
                DashboardAuthHttp.sendText(ex, 400, "Invalid JSON");
                return;
            }
            if (body == null || !body.has("path") || body.get("path").isJsonNull()) {
                DashboardAuthHttp.sendText(ex, 400, "path required");
                return;
            }
            if (!body.has("expected_mtime") || body.get("expected_mtime").isJsonNull()) {
                DashboardAuthHttp.sendText(ex, 400, "expected_mtime required");
                return;
            }
            String path = body.get("path").getAsString().trim();
            long expectedMtime = body.get("expected_mtime").getAsLong();
            JsonObject result;
            if (body.has("fields") && body.get("fields").isJsonArray()) {
                result = ModConfigService.saveFields(
                        serverDir, watchtowerDir, path, body.getAsJsonArray("fields"), expectedMtime);
            } else if (body.has("content") && !body.get("content").isJsonNull()) {
                String content = body.get("content").getAsString();
                result = ModConfigService.save(serverDir, watchtowerDir, path, content, expectedMtime);
            } else {
                DashboardAuthHttp.sendText(ex, 400, "content or fields required");
                return;
            }
            DashboardAudit.record("config_saved", DashboardAuthHttp.sessionOf(ex), path, path,
                    DashboardAuthHttp.clientIp(ex));
            DashboardAuthHttp.sendJson(ex, 200, result);
        } catch (ModConfigService.ConflictException e) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "mtime_conflict");
            err.addProperty("message", "file changed on disk");
            DashboardAuthHttp.sendJson(ex, 409, err);
        } catch (ModConfigService.OversizeException e) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "oversize");
            err.addProperty("message", "file too large");
            DashboardAuthHttp.sendJson(ex, 413, err);
        } catch (IllegalArgumentException e) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "bad_path");
            err.addProperty("message", "invalid path");
            DashboardAuthHttp.sendJson(ex, 400, err);
        } catch (IOException e) {
            String text = String.valueOf(e.getMessage());
            int code = text.startsWith("not found") ? 404 : 500;
            ModRuntime.logger().warn("Mod config save failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", code == 404 ? "not_found" : "io_error");
            err.addProperty("message", code == 404 ? "config not found" : "config save failed");
            DashboardAuthHttp.sendJson(ex, code, err);
        } catch (Exception e) {
            ModRuntime.logger().warn("Mods configs failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "configs failed");
            DashboardAuthHttp.sendJson(ex, 500, err);
        }
    }

    public static void handleConfigsUndo(HttpExchange ex, byte[] bodyBytes, ServerContext serverContext)
            throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return;
        }
        ReportConfig config = ModReportConfig.forServer(serverContext);
        if (!config.modConfigEditEnabled()) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "mod_config_edit_disabled");
            err.addProperty("message", "Config editing is disabled (MOD_CONFIG_EDIT_ENABLED=false)");
            DashboardAuthHttp.sendJson(ex, 403, err);
            return;
        }
        JsonObject body;
        try {
            body = GSON.fromJson(bodyText(bodyBytes), JsonObject.class);
        } catch (Exception e) {
            DashboardAuthHttp.sendText(ex, 400, "Invalid JSON");
            return;
        }
        if (body == null || !body.has("path") || body.get("path").isJsonNull()) {
            DashboardAuthHttp.sendText(ex, 400, "path required");
            return;
        }
        String path = body.get("path").getAsString().trim();
        try {
            JsonObject result = ModConfigService.undo(
                    serverContext.serverDirectory(),
                    WatchtowerPaths.watchtowerRoot(serverContext),
                    path);
            DashboardAudit.record("config_undone", DashboardAuthHttp.sessionOf(ex), path, path,
                    DashboardAuthHttp.clientIp(ex));
            DashboardAuthHttp.sendJson(ex, 200, result);
        } catch (IllegalArgumentException e) {
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", "bad_path");
            err.addProperty("message", "invalid path");
            DashboardAuthHttp.sendJson(ex, 400, err);
        } catch (IOException e) {
            String text = String.valueOf(e.getMessage());
            int code = text.startsWith("no backup") ? 404 : 500;
            ModRuntime.logger().warn("Mod config undo failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("ok", false);
            err.addProperty("error", code == 404 ? "no_backup" : "io_error");
            err.addProperty("message", code == 404 ? "no backup to undo" : "undo failed");
            DashboardAuthHttp.sendJson(ex, code, err);
        } catch (Exception e) {
            ModRuntime.logger().warn("Mods configs undo failed: {}", e.toString());
            JsonObject err = new JsonObject();
            err.addProperty("error", "undo failed");
            DashboardAuthHttp.sendJson(ex, 500, err);
        }
    }

    public static void handleVersions(
            HttpExchange ex,
            ServerContext serverContext) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return;
        }
        String modId = queryParam(ex, "mod_id");
        String projectId = queryParam(ex, "project_id");
        // beta.6: all=1 lists every version for every loader and Minecraft version (the Versions table).
        boolean all = "1".equals(queryParam(ex, "all")) || "true".equalsIgnoreCase(queryParam(ex, "all"));
        ReportConfig config = ModReportConfig.forServer(serverContext);
        JsonObject facts = null;
        if ((projectId == null || projectId.isBlank()) && modId != null && !modId.isBlank()) {
            projectId = ModMutateRunner.resolveProjectId(serverContext.serverDirectory(), modId);
        }
        if (projectId == null || projectId.isBlank()) {
            sendError(ex, 400, "missing_project",
                    "Provide project_id or a mod_id with a known Modrinth project");
            return;
        }
        try {
            if (facts == null) {
                facts = ModrinthScanJob.loadFactsForLookup(
                        serverContext.serverDirectory().toString(), config,
                        WatchtowerPaths.reportDir(serverContext.serverDirectory()), null);
            }
            JsonArray versions;
            boolean truncated = false;
            if (all) {
                ModMutateRunner.AllVersions every =
                        ModMutateRunner.fetchAllProjectVersions(projectId, ModMutateRunner.defaultMetadataFetcher());
                versions = every.versions();
                truncated = every.truncated();
            } else {
                versions = ModMutateRunner.fetchProjectVersions(
                        projectId, config, serverContext.serverDirectory(), facts,
                        ModMutateRunner.defaultMetadataFetcher());
            }
            JsonObject out = new JsonObject();
            out.addProperty("project_id", projectId);
            if (all) {
                // Only on an all=1 answer: true when the project has more than ALL_VERSIONS_CAP versions.
                out.addProperty("truncated", truncated);
            }
            if (modId != null && !modId.isBlank()) {
                out.addProperty("mod_id", modId);
            }
            if (modId != null && !modId.isBlank()) {
                versions = withVersionFingerprints(
                        versions, modId, loadImpactSnapshot(serverContext.serverDirectory(), modId));
            }
            out.add("versions", versions);
            DashboardAuthHttp.sendJson(ex, 200, out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(ex, 502, "modrinth_interrupted", "Interrupted while talking to Modrinth");
        } catch (Exception e) {
            ModRuntime.logger().warn("Modrinth versions failed: {}", e.toString());
            sendError(ex, 502, "modrinth_error",
                    "Could not list Modrinth versions");
        }
    }

    public static void handleSwap(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!requireMutatePost(ex, serverContext, state)) {
            return;
        }
        JsonObject body = parseBody(bodyBytes);
        if (!requireConfirm(ex, body)) {
            return;
        }
        String modId = text(body, "mod_id");
        String versionId = firstText(body, "modrinth_version_id", "version_id");
        if (modId.isBlank() || versionId.isBlank()) {
            sendError(ex, 400, "invalid_request", "mod_id and modrinth_version_id are required");
            return;
        }
        if (!requireImpactFingerprint(ex, serverContext, body, modId, versionId)) {
            return;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        ModMutateJob job = ModMutateJob.newSwap(
                session.accountId(),
                session.username(),
                modId,
                text(body, "jar"),
                text(body, "project_id"),
                versionId,
                blankToNull(text(body, "expected_sha512")),
                jobFingerprint(modId, versionId, loadImpactSnapshot(serverContext.serverDirectory(), modId)));
        startJob(ex, serverContext, state, job, "mod_swap");
    }

    public static void handleBatch(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!requireMutatePost(ex, serverContext, state)) {
            return;
        }
        JsonObject body = parseBody(bodyBytes);
        if (!requireConfirm(ex, body)) {
            return;
        }
        FingerprintRefusal missing = batchPreRefusal(body);
        if (missing != null) {
            sendError(ex, missing.status(), missing.code(), missing.message());
            return;
        }
        if (!body.has("steps") || !body.get("steps").isJsonArray() || body.getAsJsonArray("steps").isEmpty()) {
            sendError(ex, 400, "invalid_request", "steps array is required");
            return;
        }
        List<ModMutateJob.Step> steps = new ArrayList<>();
        String stepErr = parseBatchSteps(body.getAsJsonArray("steps"), steps);
        if (stepErr != null) {
            if ("invalid_step".equals(stepErr)) {
                sendError(ex, 400, "invalid_step",
                        batchStepErrorMessage(body.getAsJsonArray("steps")));
            } else {
                sendError(ex, 400, "invalid_request", "steps array is required");
            }
            return;
        }
        boolean continueOnFailure = body.has("continue_on_failure")
                && !body.get("continue_on_failure").isJsonNull()
                && body.get("continue_on_failure").getAsBoolean();
        boolean allowNonSafe = body.has("allow_non_safe")
                && !body.get("allow_non_safe").isJsonNull()
                && body.get("allow_non_safe").getAsBoolean();
        if (!verifyBatchFingerprint(ex, serverContext, body, steps, allowNonSafe)) {
            return;
        }
        // Stored from what the server worked out, not from the request text.
        String fingerprint = batchJobFingerprint(
                body, steps, modId -> loadImpactSnapshot(serverContext.serverDirectory(), modId));
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        ModMutateJob job = ModMutateJob.newBatchSwap(
                session.accountId(),
                session.username(),
                steps,
                fingerprint,
                continueOnFailure);
        startJob(ex, serverContext, state, job, "mod_batch");
    }

    public static void handleInstall(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!requireMutatePost(ex, serverContext, state)) {
            return;
        }
        JsonObject body = parseBody(bodyBytes);
        if (!requireConfirm(ex, body)) {
            return;
        }
        String modId = text(body, "mod_id");
        String versionId = firstText(body, "modrinth_version_id", "version_id");
        String projectId = text(body, "project_id");
        if (modId.isBlank() || versionId.isBlank()) {
            sendError(ex, 400, "invalid_request", "mod_id and modrinth_version_id are required");
            return;
        }
        if (!requireImpactFingerprint(ex, serverContext, body, modId, versionId)) {
            return;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        ModMutateJob job = ModMutateJob.newInstall(
                session.accountId(),
                session.username(),
                modId,
                blankToNull(projectId),
                versionId,
                blankToNull(text(body, "expected_sha512")),
                jobFingerprint(modId, versionId, loadImpactSnapshot(serverContext.serverDirectory(), modId)));
        startJob(ex, serverContext, state, job, "mod_install");
    }

    public static void handleQuarantine(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!requireMutatePost(ex, serverContext, state)) {
            return;
        }
        JsonObject body = parseBody(bodyBytes);
        if (!requireConfirm(ex, body)) {
            return;
        }
        String modId = text(body, "mod_id");
        String jar = firstText(body, "jar", "jar_basename");
        if (modId.isBlank() && (jar == null || jar.isBlank())) {
            sendError(ex, 400, "invalid_request", "mod_id or jar is required");
            return;
        }
        if (jar != null && !jar.isBlank() && jarBaseName(jar) == null) {
            sendError(ex, 400, "invalid_jar", jarNameInvalidText());
            return;
        }
        JsonObject worldRisk = emptyWorldRisk();
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (config.worldRiskEnabled()) {
                String idForRisk = blankToNull(modId);
                Path modsDir = serverContext.serverDirectory().resolve("mods");
                Path jarPath = null;
                String jarName = blankToNull(jar);
                if (jarName != null) {
                    jarPath = modsDir.resolve(jarBaseName(jarName));
                }
                if (idForRisk == null && jarName != null) {
                    for (var entry : ModJarMetadataReader.readFromModsDir(
                            serverContext.serverDirectory().toString())) {
                        if (jarName.equals(entry.jarFile()) || jarName.equalsIgnoreCase(entry.jarFile())) {
                            idForRisk = entry.id();
                            break;
                        }
                    }
                }
                if (idForRisk != null) {
                    worldRisk = WorldRiskAnalyzer.evaluateMod(
                            idForRisk,
                            serverContext.serverDirectory(),
                            jarPath,
                            OpsScanService.liveDimensionIds(serverContext));
                }
            }
        } catch (Exception ignored) {
            worldRisk = emptyWorldRisk();
        }
        if (needsWorldRiskConfirm(body, worldRisk)) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "world_risk_confirm_required");
            err.addProperty("error_code", "world_risk_confirm_required");
            err.addProperty("message",
                    "This mod may break the world if removed — set confirm_world_risk:true after reviewing");
            err.add("world_risk", worldRisk);
            DashboardAuthHttp.sendJson(ex, 400, err);
            return;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        ModMutateJob job = ModMutateJob.newQuarantine(
                session.accountId(),
                session.username(),
                blankToNull(modId),
                blankToNull(jar));
        startJob(ex, serverContext, state, job, "mod_quarantine");
    }

    /**
     * The backup an undo request points at, read the way handleUndo reads it, or null when none matches.
     * A backup_id wins; otherwise the newest backup of mod_id. The route gate and the job use this one answer.
     */
    public static ModMutateBackupStore.BackupRecord resolveUndoBackup(byte[] bodyBytes, ServerContext serverContext) {
        JsonObject body = parseBody(bodyBytes);
        String backupId = text(body, "backup_id");
        String modId = text(body, "mod_id");
        ModMutateBackupStore store = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverContext));
        if (!backupId.isBlank()) {
            return store.findById(backupId);
        }
        if (modId.isBlank()) {
            return null;
        }
        ModMutateBackupStore.BackupRecord newest = null;
        for (ModMutateBackupStore.BackupRecord r : store.listBackups(modId)) {
            String at = r.created_at == null ? "" : r.created_at;
            if (newest == null || at.compareTo(newest.created_at == null ? "" : newest.created_at) > 0) {
                newest = r;
            }
        }
        return newest;
    }

    public static void handleUndo(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        handleUndo(ex, bodyBytes, serverContext, state, null);
    }

    /** resolvedBackupId, when set, is the backup the route already checked; the job undoes exactly that one. */
    public static void handleUndo(
            HttpExchange ex,
            byte[] bodyBytes,
            ServerContext serverContext,
            WatchtowerRuntimeState state,
            String resolvedBackupId) throws IOException {
        if (!requireMutatePost(ex, serverContext, state)) {
            return;
        }
        JsonObject body = parseBody(bodyBytes);
        if (!requireConfirm(ex, body)) {
            return;
        }
        String backupId = text(body, "backup_id");
        String modId = text(body, "mod_id");
        if (backupId.isBlank() && modId.isBlank()) {
            sendError(ex, 400, "invalid_request", "Provide backup_id or mod_id");
            return;
        }
        if (resolvedBackupId != null && !resolvedBackupId.isBlank()) {
            backupId = resolvedBackupId;
        }
        SessionManager.SessionState session = DashboardAuthHttp.sessionOf(ex);
        ModMutateJob job = ModMutateJob.newUndo(
                session.accountId(),
                session.username(),
                blankToNull(backupId),
                blankToNull(modId));
        startJob(ex, serverContext, state, job, "mod_swap_undo");
    }

    public static void handleJobGet(
            HttpExchange ex,
            WatchtowerRuntimeState state) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String prefix = "/api/mods/mutate/jobs/";
        String jobId = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
        if (jobId.contains("/")) {
            jobId = jobId.substring(0, jobId.indexOf('/'));
        }
        jobId = jobId.trim();
        if (jobId.isBlank()) {
            // Exact /api/mods/mutate/jobs with no id
            sendError(ex, 400, "missing_job_id", "Job id required");
            return;
        }
        ModMutateJob job = state != null ? state.getMutateJob(jobId) : null;
        if (job == null) {
            sendError(ex, 404, "not_found", "No mutate job with that id");
            return;
        }
        DashboardAuthHttp.sendJson(ex, 200, GSON.toJsonTree(job.snapshot()).getAsJsonObject());
    }

    public static void handleBackups(
            HttpExchange ex,
            ServerContext serverContext) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return;
        }
        String modId = queryParam(ex, "mod_id");
        ModMutateBackupStore store = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverContext));
        List<ModMutateBackupStore.BackupRecord> list = store.listBackups(modId);
        JsonObject out = new JsonObject();
        out.add("backups", GSON.toJsonTree(list));
        DashboardAuthHttp.sendJson(ex, 200, out);
    }

    private static boolean requireMutatePost(
            HttpExchange ex,
            ServerContext serverContext,
            WatchtowerRuntimeState state) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            DashboardAuthHttp.sendText(ex, 405, "Method not allowed");
            return false;
        }
        if (serverContext == null) {
            DashboardAuthHttp.sendText(ex, 503, "Server not ready");
            return false;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(serverContext);
            if (!config.modMutateEnabled()) {
                sendError(ex, 403, "feature_disabled",
                        "Assisted mod jar changes are disabled (MOD_MUTATE_ENABLED=false)");
                return false;
            }
        } catch (Exception e) {
            sendError(ex, 500, "config_error", "Could not load WatchTower config");
            return false;
        }
        if (state != null && state.isMutateBusy()) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "mutate_busy");
            err.addProperty("error_code", "mutate_busy");
            err.addProperty("message", "Another mod change is already running");
            ModMutateJob live = state.getActiveMutateJob();
            ModMutateJob active = live != null ? live.snapshot() : null;
            if (active != null) {
                err.addProperty("job_id", active.id);
            }
            DashboardAuthHttp.sendJson(ex, 409, err);
            return false;
        }
        return true;
    }

    /**
     * Recompute fingerprint from ops-cache impact + requested version; reject stale/mismatched confirms.
     */
    static boolean isBlankImpactFingerprint(JsonObject body) {
        return text(body, "impact_fingerprint").isBlank();
    }

    /**
     * Require impact_fingerprint in body and verify against ops-cache impact + version.
     * Sends 400/409 and returns false on failure.
     */
    static boolean requireImpactFingerprint(
            HttpExchange ex,
            ServerContext serverContext,
            JsonObject body,
            String modId,
            String versionId) throws IOException {
        if (isBlankImpactFingerprint(body)) {
            sendError(ex, 400, "impact_fingerprint_required", fingerprintRequiredWords());
            return false;
        }
        return verifySwapFingerprint(
                ex, serverContext, text(body, "impact_fingerprint"), modId, versionId);
    }

    private static boolean verifySwapFingerprint(
            HttpExchange ex,
            ServerContext serverContext,
            String provided,
            String modId,
            String versionId) throws IOException {
        FingerprintRefusal refusal = swapRefusal(
                provided, modId, versionId, loadImpactSnapshot(serverContext.serverDirectory(), modId));
        if (refusal != null) {
            sendError(ex, refusal.status(), refusal.code(), refusal.message());
            return false;
        }
        return true;
    }

    /** Why a confirmed fingerprint was turned away: the status, the error code and the words the Desk shows. */
    record FingerprintRefusal(int status, String code, String message) {
    }

    /** The words for a confirm that carries no impact fingerprint; they come from the rulebook text. */
    static String fingerprintRequiredWords() {
        return RulebookText.say("text.mods.mutation.fingerprint_required", RulebookText.values());
    }

    private static String expectedFingerprint(String modId, String versionId, ImpactSnapshot impact) {
        return ModMutateImpactFingerprint.compute(
                modId, versionId, impact.verdict(), impact.summary(), impact.blockersCanonical());
    }

    /** Computes the expected impact fingerprint for a server-suggested mod update (Stage 1 S2). */
    public static String expectedFingerprintFor(Path serverDir, String modId, String versionId) {
        return expectedFingerprint(modId, versionId, loadImpactSnapshot(serverDir, modId));
    }

    /** What a swap or install job stores: the value the server worked out, never the client's text. */
    static String jobFingerprint(String modId, String versionId, ImpactSnapshot impact) {
        return expectedFingerprint(modId, versionId, impact);
    }

    /** Null when the confirmed fingerprint still matches what the server holds for this mod and version. */
    static FingerprintRefusal swapRefusal(String provided, String modId, String versionId, ImpactSnapshot impact) {
        if (!ModMutateImpactFingerprint.matches(provided, expectedFingerprint(modId, versionId, impact))) {
            return new FingerprintRefusal(409, "impact_fingerprint_mismatch",
                    RulebookText.say("text.mods.mutation.impact_changed", RulebookText.values()));
        }
        return null;
    }

    /** Each listed Modrinth version gets the fingerprint a swap of it would be checked against. */
    static JsonArray withVersionFingerprints(JsonArray versions, String modId, ImpactSnapshot impact) {
        for (JsonElement el : versions) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject v = el.getAsJsonObject();
            String id = firstText(v, "id", "version_id");
            if (!id.isBlank()) {
                v.addProperty("impact_fingerprint", expectedFingerprint(modId, id, impact));
            }
        }
        return versions;
    }

    private static boolean verifyBatchFingerprint(
            HttpExchange ex,
            ServerContext serverContext,
            JsonObject body,
            List<ModMutateJob.Step> steps,
            boolean allowNonSafe) throws IOException {
        Path serverDir = serverContext.serverDirectory();
        FingerprintRefusal refusal = batchRefusal(
                body, steps, allowNonSafe, modId -> loadImpactSnapshot(serverDir, modId));
        if (refusal != null) {
            sendError(ex, refusal.status(), refusal.code(), refusal.message());
            return false;
        }
        return true;
    }

    private static String perStepFingerprint(JsonArray perStep, String modId, String versionId) {
        for (JsonElement el : perStep) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            if (modId.equals(text(e, "mod_id"))
                    && versionId.equals(firstText(e, "version_id", "modrinth_version_id"))) {
                return text(e, "fingerprint");
            }
        }
        return "";
    }

    /**
     * Null when the batch may go ahead. A body with impact_fingerprints is checked step by step;
     * a body with only the old single impact_fingerprint is checked against the whole selection.
     * Either way a Caution or Break step needs allow_non_safe.
     */
    static FingerprintRefusal batchRefusal(
            JsonObject body,
            List<ModMutateJob.Step> steps,
            boolean allowNonSafe,
            Function<String, ImpactSnapshot> impactFor) {
        boolean needsNonSafe = requiresNonSafeConfirm(steps, impactFor);
        if (needsNonSafe && !allowNonSafe) {
            return new FingerprintRefusal(400, "non_safe_confirm_required",
                    RulebookText.say("text.mods.mutation.non_safe_confirm_required", RulebookText.values()));
        }

        String batchWords = RulebookText.say("text.mods.mutation.batch_impact_changed", RulebookText.values());
        JsonArray perStep = perStepFingerprints(body);
        if (perStep != null) {
            for (ModMutateJob.Step s : steps) {
                String modId = s.mod_id != null ? s.mod_id.trim() : "";
                String versionId = s.version_id != null ? s.version_id.trim() : "";
                String given = perStepFingerprint(perStep, modId, versionId);
                if (given.isBlank()) {
                    return new FingerprintRefusal(400, "impact_fingerprint_required", fingerprintRequiredWords());
                }
                if (!ModMutateImpactFingerprint.matches(
                        given, expectedFingerprint(modId, versionId, impactFor.apply(s.mod_id)))) {
                    return new FingerprintRefusal(409, "impact_fingerprint_mismatch", batchWords);
                }
            }
            return null;
        }

        String provided = text(body, "impact_fingerprint");
        if (provided.isBlank()) {
            return new FingerprintRefusal(400, "impact_fingerprint_required", fingerprintRequiredWords());
        }
        if (!ModMutateImpactFingerprint.matches(provided, oldBatchExpected(steps, impactFor))) {
            return new FingerprintRefusal(409, "impact_fingerprint_mismatch", batchWords);
        }
        return null;
    }

    private static boolean requiresNonSafeConfirm(
            List<ModMutateJob.Step> steps,
            Function<String, ImpactSnapshot> impactFor) {
        Map<String, String> batchVersionByMod = new HashMap<>();
        Map<String, ImpactSnapshot> snapByMod = new LinkedHashMap<>();
        for (ModMutateJob.Step s : steps) {
            String key = s.mod_id != null ? s.mod_id.trim().toLowerCase(Locale.ROOT) : "";
            String verId = s.version_id != null ? s.version_id.trim() : "";
            if (!key.isEmpty()) {
                batchVersionByMod.putIfAbsent(key, verId);
            }
            snapByMod.put(key, impactFor.apply(s.mod_id));
        }

        Set<String> satisfiedUpdateTogether = new HashSet<>();
        Set<String> broughtAlongLibs = new HashSet<>();
        for (Map.Entry<String, ImpactSnapshot> entry : snapByMod.entrySet()) {
            String key = entry.getKey();
            ImpactSnapshot snap = entry.getValue();
            if (!"caution".equals(normalizeVerdict(snap.verdict()))
                    || !"update_together".equals(snap.impactReason())) {
                continue;
            }
            List<CoUpdateRequirement> needed = new ArrayList<>();
            for (CoUpdateRequirement cu : snap.coUpdates()) {
                if ("needed_by_new_version".equals(cu.reason())
                        || "updated_with_plan".equals(cu.reason())
                        || "needs_other".equals(cu.reason())) {
                    needed.add(cu);
                }
            }
            if (needed.isEmpty()) {
                continue;
            }
            boolean allSatisfied = true;
            for (CoUpdateRequirement cu : needed) {
                String libKey = cu.modId() != null ? cu.modId().trim().toLowerCase(Locale.ROOT) : "";
                String batchLibVerId = batchVersionByMod.get(libKey);
                if (libKey.isEmpty() || batchLibVerId == null || batchLibVerId.isBlank()) {
                    allSatisfied = false;
                    break;
                }
                if (cu.targetVersionId() != null && !cu.targetVersionId().isBlank()
                        && !cu.targetVersionId().equals(batchLibVerId)) {
                    allSatisfied = false;
                    break;
                }
                if ((cu.targetVersionId() == null || cu.targetVersionId().isBlank())
                        && cu.requiredRange() != null && !cu.requiredRange().isBlank()
                        && cu.targetVersion() != null && !cu.targetVersion().isBlank()
                        && ModVersionRange.parse(cu.requiredRange()).contains(cu.targetVersion())
                                != ModVersionRange.Match.SATISFIED) {
                    allSatisfied = false;
                    break;
                }
            }
            if (allSatisfied) {
                satisfiedUpdateTogether.add(key);
                for (CoUpdateRequirement cu : needed) {
                    if (cu.modId() != null && !cu.modId().isBlank()) {
                        broughtAlongLibs.add(cu.modId().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
        }

        for (ModMutateJob.Step s : steps) {
            String key = s.mod_id != null ? s.mod_id.trim().toLowerCase(Locale.ROOT) : "";
            ImpactSnapshot snap = snapByMod.get(key);
            String verdict = normalizeVerdict(snap.verdict());
            if (verdict.isEmpty() || "safe".equals(verdict)) {
                continue;
            }
            if ("caution".equals(verdict)) {
                if (satisfiedUpdateTogether.contains(key)) {
                    continue;
                }
                if ("others_rely".equals(snap.impactReason()) && broughtAlongLibs.contains(key)) {
                    continue;
                }
            }
            return true;
        }
        return false;
    }

    /** The impact_fingerprints list when the body has a non-empty one, else null. */
    private static JsonArray perStepFingerprints(JsonObject body) {
        if (body != null && body.has("impact_fingerprints") && body.get("impact_fingerprints").isJsonArray()
                && !body.getAsJsonArray("impact_fingerprints").isEmpty()) {
            return body.getAsJsonArray("impact_fingerprints");
        }
        return null;
    }

    /** Before the steps are read: 400 when the body carries no fingerprint of either kind, else null. */
    static FingerprintRefusal batchPreRefusal(JsonObject body) {
        if (perStepFingerprints(body) == null && text(body, "impact_fingerprint").isBlank()) {
            return new FingerprintRefusal(400, "impact_fingerprint_required", fingerprintRequiredWords());
        }
        return null;
    }

    /**
     * What the batch job stores as its fingerprint: values the server worked out itself, never the client's text.
     * Per-step bodies store the expected value of each step in step order, others the old whole-batch value.
     */
    static String batchJobFingerprint(
            JsonObject body, List<ModMutateJob.Step> steps, Function<String, ImpactSnapshot> impactFor) {
        if (perStepFingerprints(body) == null) {
            return oldBatchExpected(steps, impactFor);
        }
        return steps.stream()
                .map(s -> expectedFingerprint(
                        s.mod_id != null ? s.mod_id.trim() : "",
                        s.version_id != null ? s.version_id.trim() : "",
                        impactFor.apply(s.mod_id)))
                .collect(Collectors.joining(","));
    }

    /** The old single-field value: sorted mod:version keys, the worst ops-cache verdict, the mod ids and the steps. */
    static String oldBatchExpected(List<ModMutateJob.Step> steps, Function<String, ImpactSnapshot> impactFor) {
        String keys = steps.stream()
                .map(s -> (s.mod_id != null ? s.mod_id.trim() : "")
                        + ":"
                        + (s.version_id != null ? s.version_id.trim() : ""))
                .sorted(Comparator.naturalOrder())
                .collect(Collectors.joining(","));
        String worstVerdict = "";
        JsonArray blockers = new JsonArray();
        List<String> modIdsSorted = steps.stream()
                .map(s -> s.mod_id != null ? s.mod_id.trim() : "")
                .filter(id -> !id.isEmpty())
                .sorted(Comparator.naturalOrder())
                .distinct()
                .collect(Collectors.toList());
        for (ModMutateJob.Step s : steps) {
            worstVerdict = worseVerdict(worstVerdict, impactFor.apply(s.mod_id).verdict());
            JsonObject row = new JsonObject();
            row.addProperty("mod_id", s.mod_id != null ? s.mod_id : "");
            row.addProperty("modrinth_version_id", s.version_id != null ? s.version_id : "");
            blockers.add(row);
        }
        // The verdict is the worst ops-cache impact across the selected mods, never client-supplied.
        return ModMutateImpactFingerprint.computeBatch(
                keys,
                worstVerdict,
                "batch:" + String.join(",", modIdsSorted),
                ModMutateImpactFingerprint.blockersCanonical(blockers));
    }

    /**
     * Parse batch steps. Returns null on success (out filled).
     * On failure returns error code: "invalid_request" or "invalid_step".
     */
    static String parseBatchSteps(JsonArray steps, List<ModMutateJob.Step> out) {
        if (steps == null || steps.isEmpty()) {
            return "invalid_request";
        }
        for (JsonElement el : steps) {
            if (el == null || !el.isJsonObject()) {
                out.clear();
                return "invalid_step";
            }
            JsonObject s = el.getAsJsonObject();
            ModMutateJob.Step step = new ModMutateJob.Step();
            step.mod_id = text(s, "mod_id");
            step.jar_basename = blankToNull(text(s, "jar"));
            if (step.jar_basename == null) {
                step.jar_basename = blankToNull(text(s, "jar_basename"));
            }
            step.project_id = blankToNull(text(s, "project_id"));
            step.version_id = firstText(s, "modrinth_version_id", "version_id");
            step.expected_sha512 = blankToNull(text(s, "expected_sha512"));
            step.state = ModMutateJob.STATE_QUEUED;
            if (step.mod_id.isBlank() || step.version_id == null || step.version_id.isBlank()) {
                out.clear();
                return "invalid_step";
            }
            out.add(step);
        }
        if (out.isEmpty()) {
            return "invalid_request";
        }
        return null;
    }

    static String batchStepErrorMessage(JsonArray steps) {
        for (JsonElement el : steps) {
            if (el == null || !el.isJsonObject()) {
                return "Each step must be a JSON object";
            }
            JsonObject s = el.getAsJsonObject();
            String modId = text(s, "mod_id");
            String versionId = firstText(s, "modrinth_version_id", "version_id");
            if (modId.isBlank() || versionId == null || versionId.isBlank()) {
                return "Each step needs mod_id and modrinth_version_id";
            }
        }
        return "Each step must be a JSON object";
    }

    /**
     * @return true when high world risk and body lacks confirm_world_risk:true
     */
    static boolean needsWorldRiskConfirm(JsonObject body, JsonObject worldRisk) {
        if (worldRisk == null || !worldRisk.has("level") || worldRisk.get("level").isJsonNull()) {
            return false;
        }
        boolean high = "high".equalsIgnoreCase(worldRisk.get("level").getAsString());
        if (!high) {
            return false;
        }
        boolean confirmed = body != null
                && body.has("confirm_world_risk")
                && !body.get("confirm_world_risk").isJsonNull()
                && body.get("confirm_world_risk").getAsBoolean();
        return !confirmed;
    }

    static JsonObject emptyWorldRisk() {
        JsonObject worldRisk = new JsonObject();
        worldRisk.addProperty("level", "none");
        worldRisk.add("reasons", new JsonArray());
        return worldRisk;
    }

    static boolean isNonSafeVerdict(String verdict) {
        if (verdict == null || verdict.isBlank()) {
            return false;
        }
        String v = verdict.trim().toLowerCase(java.util.Locale.ROOT);
        return "caution".equals(v) || "break".equals(v) || "unknown".equals(v);
    }

    /** Higher rank wins: break > caution > unknown > safe > empty. */
    static String worseVerdict(String a, String b) {
        return verdictRank(a) >= verdictRank(b) ? normalizeVerdict(a) : normalizeVerdict(b);
    }

    private static int verdictRank(String verdict) {
        String v = normalizeVerdict(verdict);
        return switch (v) {
            case "break" -> 4;
            case "caution" -> 3;
            case "unknown" -> 2;
            case "safe" -> 1;
            default -> 0;
        };
    }

    private static String normalizeVerdict(String verdict) {
        return verdict == null ? "" : verdict.trim().toLowerCase(java.util.Locale.ROOT);
    }

    record CoUpdateRequirement(
            String modId,
            String reason,
            String requiredRange,
            String targetVersion,
            String targetVersionId) {
    }

    record ImpactSnapshot(
            String verdict,
            String summary,
            String blockersCanonical,
            String impactReason,
            List<CoUpdateRequirement> coUpdates) {
        ImpactSnapshot(String verdict, String summary, String blockersCanonical) {
            this(verdict, summary, blockersCanonical, "", List.of());
        }

        static ImpactSnapshot empty() {
            return new ImpactSnapshot("", "", "[]", "", List.of());
        }
    }

    /**
     * The update rows the last Modrinth scan saved in the live store ({@code modrinth_scan.updates}), or null. The Desk
     * reads the same rows, so the fingerprint it sends and the one worked out here come from one list.
     */
    static JsonArray liveUpdateRows(JsonObject root) {
        if (root != null && root.has("modrinth_scan") && root.get("modrinth_scan").isJsonObject()) {
            JsonObject scan = root.getAsJsonObject("modrinth_scan");
            if (scan.has("updates") && scan.get("updates").isJsonArray()) {
                return scan.getAsJsonArray("updates");
            }
        }
        return null;
    }


    static ImpactSnapshot loadImpactSnapshot(Path serverDir, String modId) {
        if (serverDir == null || modId == null || modId.isBlank()) {
            return ImpactSnapshot.empty();
        }
        try {
            JsonObject root = StorageHandles.opsStoreForServer(serverDir).readDocument();
            JsonArray updates = liveUpdateRows(root);
            if (updates == null) {
                return ImpactSnapshot.empty();
            }
            String wanted = modId.trim();
            for (JsonElement el : updates) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject u = el.getAsJsonObject();
                String id = text(u, "mod_id");
                if (id.isBlank()) {
                    id = text(u, "id");
                }
                if (!wanted.equalsIgnoreCase(id)) {
                    continue;
                }
                String verdict = text(u, "impact_verdict");
                String summary = text(u, "impact_summary");
                String reason = text(u, "impact_reason");
                JsonElement blockers = u.has("blockers") ? u.get("blockers") : null;
                List<CoUpdateRequirement> coUpdates = new ArrayList<>();
                if (u.has("co_updates") && u.get("co_updates").isJsonArray()) {
                    for (JsonElement cuEl : u.getAsJsonArray("co_updates")) {
                        if (cuEl == null || !cuEl.isJsonObject()) {
                            continue;
                        }
                        JsonObject cu = cuEl.getAsJsonObject();
                        coUpdates.add(new CoUpdateRequirement(
                                text(cu, "mod_id"),
                                text(cu, "reason"),
                                text(cu, "required_range"),
                                firstText(cu, "target_version", "suggested"),
                                firstText(cu, "target_version_id", "modrinth_version_id")));
                    }
                }
                return new ImpactSnapshot(
                        verdict,
                        summary,
                        ModMutateImpactFingerprint.blockersCanonical(blockers),
                        reason,
                        List.copyOf(coUpdates));
            }
        } catch (Exception ignored) {
        }
        return ImpactSnapshot.empty();
    }

    private static boolean requireConfirm(HttpExchange ex, JsonObject body) throws IOException {
        boolean confirm = body != null && body.has("confirm") && !body.get("confirm").isJsonNull()
                && body.get("confirm").getAsBoolean();
        if (!confirm) {
            sendError(ex, 400, "confirm_required",
                    "Set confirm:true after reviewing the change");
            return false;
        }
        return true;
    }

    /** The start row; the job id is its target, and the result row written when the job ends carries the same id. */
    static void auditStart(String auditEvent, SessionManager.SessionState session, ModMutateJob job, String ip) {
        String detail = job.kind + " " + (job.mod_id != null ? job.mod_id : "")
                + (job.version_id != null ? " → " + job.version_id : "");
        DashboardAudit.record(auditEvent, session, job.id, detail.trim(), ip);
        ModMutateRunner.rememberOrigin(job.id, session != null ? session.role() : null, ip);
    }

    private static void startJob(
            HttpExchange ex,
            ServerContext serverContext,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            String auditEvent) throws IOException {
        if (!state.tryBeginMutate(job)) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "mutate_busy");
            err.addProperty("error_code", "mutate_busy");
            err.addProperty("message", "Another mod change is already running");
            ModMutateJob live = state.getActiveMutateJob();
            ModMutateJob active = live != null ? live.snapshot() : null;
            if (active != null) {
                err.addProperty("job_id", active.id);
            }
            DashboardAuthHttp.sendJson(ex, 409, err);
            return;
        }
        auditStart(auditEvent, DashboardAuthHttp.sessionOf(ex), job, DashboardAuthHttp.clientIp(ex));

        ModMutateRunner.continueAfterBegin(serverContext, state, job);

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("job_id", job.id);
        out.addProperty("state", job.state);
        out.add("job", GSON.toJsonTree(job.snapshot()));
        DashboardAuthHttp.sendJson(ex, 202, out);
    }

    private static String bodyText(byte[] bytes) {
        return new String(bytes == null ? new byte[0] : bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static JsonObject parseBody(byte[] bodyBytes) {
        String raw = bodyText(bodyBytes);
        if (raw.isBlank()) {
            return new JsonObject();
        }
        try {
            return GSON.fromJson(raw, JsonObject.class);
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static String text(JsonObject json, String key) {
        if (json == null || !json.has(key) || json.get(key).isJsonNull()) {
            return "";
        }
        try {
            return json.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String firstText(JsonObject json, String... keys) {
        for (String key : keys) {
            String v = text(json, key);
            if (!v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String queryParam(HttpExchange ex, String name) {
        return QueryParams.parse(ex).get(name);
    }

    /** The jar file name from a client value (any directory part dropped), or null when it is not a safe plain name. */
    static String jarBaseName(String jar) {
        if (jar == null) {
            return null;
        }
        String bare = jar.substring(Math.max(jar.lastIndexOf('/'), jar.lastIndexOf('\\')) + 1);
        return dev.mcstatus.watchtower.core.report.SupportSafePaths.isSafeBasename(bare) ? bare : null;
    }

    private static String jarNameInvalidText() {
        return dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                "text.mods.mutation.jar_name_invalid", dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
    }

    private static void sendError(HttpExchange ex, int code, String error, String message)
            throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("error", error);
        err.addProperty("message", message);
        DashboardAuthHttp.sendJson(ex, code, err);
    }
}
