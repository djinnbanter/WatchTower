package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageWriter;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.CgroupProbe;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.mods.CliUndoNote;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.collect.mods.ModNesting;
import dev.mcstatus.watchtower.core.collect.RunningModsCollector;
import dev.mcstatus.watchtower.core.analyze.ChunkWritePressureAnalyzer;
import dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.analyze.WeeklyDigestBuilder;
import dev.mcstatus.watchtower.core.analyze.WorldPressureAnalyzer;
import dev.mcstatus.watchtower.core.analyze.WorldRiskAnalyzer;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import dev.mcstatus.watchtower.core.ops.ActivityLedgerScanner;
import dev.mcstatus.watchtower.core.ops.IncidentStoryBuilder;
import dev.mcstatus.watchtower.core.ops.PackChangeActivityScanner;
import dev.mcstatus.watchtower.core.ops.LagIssueBuilder;
import dev.mcstatus.watchtower.core.ops.LagStreak;
import dev.mcstatus.watchtower.core.ops.LogStaleEvaluator;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.RotatedModLogCatchUp;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.status.DerivedTps;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.DiskJumpCheck;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Runs lightweight ops cache scans (crashes, unified log tail, running mods).
 */
public final class OpsScanService {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private OpsScanService() {
    }

    /** The scan the dashboard route and the activity scan call: the live tail only, never the rotated-log catch-up. */
    public static OpsLogTailScanner.ScanResult scanOpsLog(ServerContext server) throws IOException {
        return scanOpsLog(server, false);
    }

    /**
     * The scan with an explicit catch-up switch. Only the always-on job passes true: the catch-up reads old archives
     * and must not run on an HTTP thread. It runs before the tail scan because the tail resets its cursor when
     * {@code latest.log} rotates, and the catch-up reads that cursor to find where the tail stopped.
     */
    public static OpsLogTailScanner.ScanResult scanOpsLog(ServerContext server, boolean catchUp) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        Path statePath = WatchtowerPaths.statePath(server);
        noteRotatedCatchUpStart(server);
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        if (catchUp) {
            catchUpRotatedModLogs(server, config, statePath, serverDir);
        }
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanIncremental(
                serverDir, statePath, config.tickLagThrottleMs(),
                config.activityGapBackfillEnabled() ? config.activityGapThresholdBytes() : 0);
        PlayerSessionService.get().feed(server, scan);
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(server);
        Path logPath = Path.of(serverDir, "logs", "latest.log");
        JsonObject logStale = LogStaleEvaluator.evaluate(logPath, true, config.logStaleMinutes());
        // Who is online now, so the stale-log row can stay quiet for an empty server.
        logStale.addProperty("players_online", server.playerCount());
        JsonObject pregenHint = buildPregenHint(server);
        OpsCacheWriter.applyOpsLogScanResult(
                StorageHandles.opsStoreForServer(server.serverDirectory()), rollupsPath, scan, pregenHint, null, logStale, RulebookRuntime.limits());
        ActivityGapBackfillScheduler.maybeEnqueue(server, config);
        scanPackChanges(server);
        scanDiskJump(server);
        scanDiskProjection(server);
        scanDailyFacts(server);
        scanWorldPressure(server);
        scanBackupExternal(server);
        OpsCacheWriter.applyLagStreak(StorageHandles.opsStoreForServer(server.serverDirectory()), LagStreak.seconds(
                LagSpikeDetector.breachStreak(), ModRuntime.config().liveSampleIntervalSeconds()));
        rebuildIncidentStories(server);
        refreshIssuesLive(server);
        return scan;
    }

    /**
     * Takes the catch-up's "ran before" reading. Boot calls it at bind, before any scan or the first discovery; the
     * scan calls it too as a fallback, and the first reading wins.
     */
    public static void noteRotatedCatchUpStart(ServerContext server) {
        try {
            RotatedModLogCatchUp.noteStart(StorageHandles.opsStoreForServer(server.serverDirectory()),
                    WatchtowerPaths.statePath(server));
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Rotated log catch-up start reading failed: {}", e.toString());
        }
    }

    /** Reads the rotated logs that are new since the last pass; core warns once and backs off on a failure. */
    private static void catchUpRotatedModLogs(ServerContext server, ReportConfig config, Path statePath, String serverDir) {
        try {
            RotatedModLogCatchUp.catchUp(StorageHandles.opsStoreForServer(server.serverDirectory()), statePath, serverDir,
                    config.lookbackHours(), config.logGzipCount(), RulebookRuntime.limits());
        } catch (IOException | RuntimeException e) {
            ModRuntime.logger().debug("Rotated log catch-up failed: {}", e.toString());
        }
    }

    /** Snapshot-poll mods/ + config/ into activity ledger (1.1.24 server diary). */
    public static void scanPackChanges(ServerContext server) throws IOException {
        Path statePath = WatchtowerPaths.statePath(server);
        Path serverDir = server.serverDirectory().toAbsolutePath();
        JsonObject prev = StateManager.getPackChangeSnapshot(statePath);
        long now = Instant.now().getEpochSecond();
        PackChangeActivityScanner.Result r = PackChangeActivityScanner.scan(serverDir, prev, now, serverStartEpoch());
        if (!r.events().isEmpty()) {
            OpsCacheWriter.applyActivityBackfillChunk(
                    StorageHandles.opsStoreForServer(server.serverDirectory()), r.events(), r.events().size());
        }
        // Events first: a failed write leaves the old snapshot so the next pass sees the same changes again.
        StateManager.setPackChangeSnapshot(statePath, r.nextSnapshot());
    }

    /** When this server process started, in epoch seconds; 0 when the JVM will not say. */
    private static long serverStartEpoch() {
        try {
            return java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime() / 1000L;
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /** B13: the first scan after local midnight keeps the day's sizes. Never throws; the next scan tries again. */
    static void scanDailyFacts(ServerContext server) {
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            JsonObject opsCache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            DailyFactsScan.run(WatchtowerPaths.statePath(server), java.time.ZoneId.systemDefault(), Instant.now(), live, opsCache);
        } catch (Exception e) {
            ModRuntime.logger().debug("Daily facts write failed: {}", e.toString());
        }
    }

    /** The day rows' inputs for the weekly digest: stored daily facts and runtime changes, and the world size now. */
    static WeeklyDigestBuilder.DayInputs digestDayInputs(ServerContext server) {
        java.util.List<JsonObject> facts = java.util.List.of();
        java.util.List<JsonObject> changes = java.util.List.of();
        try {
            JsonObject state = StateManager.loadStateObject(WatchtowerPaths.statePath(server));
            if (state != null) {
                if (state.has(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION)
                        && state.get(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION).isJsonObject()) {
                    facts = dev.mcstatus.watchtower.core.collect.DailyFactsStore.rows(
                            state.getAsJsonObject(dev.mcstatus.watchtower.core.collect.DailyFactsStore.SECTION));
                }
                if (state.has(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION)
                        && state.get(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION).isJsonObject()) {
                    changes = dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.changes(
                            state.getAsJsonObject(dev.mcstatus.watchtower.core.collect.RuntimeChangeStore.SECTION));
                }
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Digest day inputs read failed: {}", e.toString());
        }
        return new WeeklyDigestBuilder.DayInputs(java.time.ZoneId.systemDefault(), facts,
                DailyFactsScan.worldGbNow(LiveMetricsService.get().getLiveResponse()), changes);
    }

    /** Cheap continuous issue ledger refresh from ops-cache peeks (no StagingBuilder). */
    public static void refreshIssuesLive(ServerContext server) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        if (!config.issuesLiveEnabled()) {
            return;
        }
        IssueSuppressionStore suppressions = IssueSuppressionStore.load(
                WatchtowerPaths.statePath(server),
                config.issueSuppressions(),
                config.issueSuppressionRegex());
        OpsCacheWriter.refreshIssuesLive(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                config.backupTrackingEnabled(),
                config.diskFillWarnDays(),
                DetectorSettings.from(config),
                config.backupStaleHours(),
                suppressions,
                RulebookRuntime.isInstalled()
                        ? dev.mcstatus.watchtower.core.findings.Findings.live(RulebookRuntime.service())
                        : null,
                RuleCards.scopeOf(server));
    }

    public static void scanBackupExternal(ServerContext server) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        if (!ExternalBackupDetector.isConfigured(serverDir, config)) {
            // Clear a block left from when this was configured, so Issues stops reporting it. Once cleared, each poll
            // would write the same not-configured block again, so skip the save.
            JsonObject cache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            JsonObject old = cache != null && cache.has("backup_external") && cache.get("backup_external").isJsonObject()
                    ? cache.getAsJsonObject("backup_external") : null;
            if (old != null && !dev.mcstatus.watchtower.core.util.Json.bool(old, "configured", true)
                    && "unconfigured".equals(dev.mcstatus.watchtower.core.util.Json.str(old, "status", ""))) {
                return;
            }
            OpsCacheWriter.applyBackupExternal(
                    StorageHandles.opsStoreForServer(server.serverDirectory()),
                    ExternalBackupDetector.read(serverDir, config, "file", RulebookRuntime.limits()));
            return;
        }
        JsonObject block = ExternalBackupDetector.read(serverDir, config, "file", RulebookRuntime.limits());
        OpsCacheWriter.applyBackupExternal(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                block);
    }

    public static void scanDiskJump(ServerContext server) throws IOException {
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        Path statePath = WatchtowerPaths.statePath(server);
        JsonObject system = HostMetricsCollector.collectSystemBasics(serverDir);
        double jumpPct = 5.0;
        double jumpGb = 10.0;
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh();
            jumpPct = conf.decimal(ConfKeys.DISK_JUMP_PCT);
            jumpGb = conf.decimal(ConfKeys.DISK_JUMP_GB);
        } catch (RuntimeException ignored) {
        }
        DiskJumpCheck.run(StorageHandles.opsStoreForServer(server.serverDirectory()), statePath, system, jumpPct, jumpGb, false, Instant.now());
    }

    /** The scan's disk projection, decided by the live rulebook's disk rules and limits. */
    static JsonObject diskProjection(List<JsonObject> rows, Double freeGb, Double usePct,
                                     int lookbackHours, int minSpanHours, double outlierGb) {
        return diskProjection(rows, freeGb, usePct, lookbackHours, minSpanHours, outlierGb, Instant.now());
    }

    /** Same projection with the clock passed in, so a test can build its rows from the same instant. */
    static JsonObject diskProjection(List<JsonObject> rows, Double freeGb, Double usePct,
                                     int lookbackHours, int minSpanHours, double outlierGb, Instant now) {
        return DiskProjectionAnalyzer.analyze(rows, freeGb, usePct, lookbackHours, minSpanHours, outlierGb, null,
                now, RulebookRuntime.limits());
    }

    public static void scanDiskProjection(ServerContext server) throws IOException {
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(server);
        JsonObject system = HostMetricsCollector.collectSystemBasics(serverDir);
        ReportConfig config = ModReportConfig.forServer(server);
        int lookback = Math.max(config.diskFillLookbackHours(), config.diskFillMinSpanHours());
        List<JsonObject> rows = StorageHandles.rollupSource(rollupsPath).rollupsForHours(lookback + 1);
        Double freeGb = system.has("disk_free_gb") && !system.get("disk_free_gb").isJsonNull()
                ? system.get("disk_free_gb").getAsDouble() : null;
        Double usePct = system.has("disk_use_pct") && !system.get("disk_use_pct").isJsonNull()
                ? system.get("disk_use_pct").getAsDouble() : null;
        JsonObject projection = diskProjection(rows, freeGb, usePct,
                config.diskFillLookbackHours(), config.diskFillMinSpanHours(), config.diskFillOutlierGb());
        projection.addProperty("scanned_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
        OpsCacheWriter.applyDiskProjection(StorageHandles.opsStoreForServer(server.serverDirectory()), projection);
    }

    public static void scanWorldPressure(ServerContext server) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        if (!config.worldPressureEnabled()) {
            return;
        }
        JsonObject census = LiveMetricsService.get().latestWorldCensus();
        if (census == null) {
            return;
        }
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(server);
        // 7d lookback for quiet-hour learning / MSPT correlation (UI compare bars come from dashboard window)
        List<JsonObject> rows = StorageHandles.rollupSource(rollupsPath).rollupsForHours(168);
        JsonObject prev = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
        JsonObject block = WorldPressureAnalyzer.analyze(
                census, rows, prev, OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                RulebookRuntime.limits());
        if (config.chunkWritePressureEnabled()) {
            JsonObject signals = new JsonObject();
            LiveMetricsService live = LiveMetricsService.get();
            JsonObject dh = live.latestDhPregen();
            JsonObject chunky = live.latestChunkyPregen();
            if (dh != null) {
                signals.add("dh_pregen", dh);
            }
            if (chunky != null) {
                signals.add("chunky_pregen", chunky);
            }
            JsonObject disk = live.latestDiskIo();
            if (disk != null) {
                if (disk.has("write_await_ms") && !disk.get("write_await_ms").isJsonNull()) {
                    signals.add("write_await_ms", disk.get("write_await_ms"));
                }
                if (disk.has("write_mb_s") && !disk.get("write_mb_s").isJsonNull()) {
                    signals.add("write_mb_s", disk.get("write_mb_s"));
                }
            }
            signals.add("census", census.deepCopy());
            ChunkWritePressureAnalyzer.enrich(
                    block,
                    signals,
                    prev,
                    config.diskIoLatencyWarnMs(),
                    RulebookRuntime.limits());
        }
        OpsCacheWriter.applyWorldPressure(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                block);
    }

    public static void scanModsInventory(ServerContext server) throws IOException {
        scanModsInventory(server, true);
    }

    /**
     * @param maybeAutoModrinth when true, start a dedicated Modrinth scan if jar inventory
     *                          changed since the last ops poll and auto-scan is enabled
     * @return true when jars changed vs the previous ops snapshot (false on first baseline)
     */
    public static boolean scanModsInventory(ServerContext server, boolean maybeAutoModrinth) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        Path statePath = WatchtowerPaths.statePath(server);
        JsonObject state = StateManager.loadStateObject(statePath);
        JsonArray reportBaseline = ModsInventoryDiff.loadBaseline(state);
        JsonArray opsBaseline = ModsInventoryDiff.loadOpsBaseline(state);
        JsonArray hashCache = opsBaseline.size() > 0 ? opsBaseline : reportBaseline;
        JsonArray current = ModsInventoryDiff.buildSnapshot(
                serverDir, hashCache, config.modJarDriftEnabled());
        JsonObject block = ModsInventoryDiff.buildOpsBlock(current, reportBaseline);
        JsonObject opsDoc = OpsCacheWriter.applyModsInventory(
                StorageHandles.opsStoreForServer(server.serverDirectory()), block);

        boolean hadOpsBaseline = opsBaseline.size() > 0;
        JsonObject vsOps = ModsInventoryDiff.diff(current, opsBaseline);
        boolean changed = hadOpsBaseline && vsOps.has("has_changes") && vsOps.get("has_changes").getAsBoolean();
        CliUndoNote.Applied cliUndo = consumeCliUndoNote(server, current, vsOps, changed, true);
        if (changed) {
            Instant now = Instant.now();
            JsonObject entry = ModHistoryStore.fromInventoryDiff(cliUndo.remainingDiff(), now);
            JsonObject undoEntry = cliUndo.undoEntry();
            if (entry != null && undoEntry != null) {
                ModHistoryStore.recordBatch(
                        statePath, entry, (JsonArray) null, now,
                        modHistoryDays(server), modHistoryMaxEntries(server));
                entry = undoEntry;
            } else if (entry == null) {
                entry = undoEntry;
            }
            if (entry != null) {
                ModHistoryStore.recordBatch(
                        statePath,
                        entry,
                        current,
                        now,
                        modHistoryDays(server),
                        modHistoryMaxEntries(server));
            } else {
                StateManager.saveLastModsOpsSnapshot(statePath, current);
            }
        } else {
            StateManager.saveLastModsOpsSnapshot(statePath, current);
        }
        // The note goes only after the history entry is written, so a crash in between keeps the record.
        deleteCliUndoNote(server);

        if (maybeAutoModrinth) {
            // One scan per start: the first inventory scan after start takes it, a later mod change takes the other.
            boolean started = BOOT_SCAN_SEEN.add(server.serverDirectory().toAbsolutePath().normalize())
                    && maybeStartModrinthBootScan(server);
            if (!started && changed) {
                maybeStartModrinthAutoScan(server);
            }
        }
        if (changed || !hasModsLight(opsDoc, current)) {
            applyModsLight(server, current, changed ? "jar_change" : "boot_seed");
        }
        if (changed) {
            ModsDeepJobScheduler.enqueueOnJarChange(server);
        }
        rebuildIncidentStories(server);
        return changed;
    }

    private static void deleteCliUndoNote(ServerContext server) {
        try {
            CliUndoNote.delete(server.serverDirectory());
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("Could not delete cli-undo-pending.json: {}", e.toString());
        }
    }

    /**
     * Reads the note the command-line undo left behind (if any), matches it to the jar folder, and deletes it.
     * The undo entry (when the jars match) replaces the by-hand entry for those jars. Always safe: a stale,
     * unreadable or non-matching note leaves the diff as it was.
     */
    static CliUndoNote.Applied consumeCliUndoNote(
            ServerContext server, JsonArray current, JsonObject vsOps, boolean changed) {
        return consumeCliUndoNote(server, current, vsOps, changed, false);
    }

    /** With deferDelete the note stays on disk; the caller deletes it after the history entry is written. */
    static CliUndoNote.Applied consumeCliUndoNote(
            ServerContext server, JsonArray current, JsonObject vsOps, boolean changed, boolean deferDelete) {
        CliUndoNote.Applied none = new CliUndoNote.Applied(null, vsOps);
        try {
            Path dir = server.serverDirectory();
            Instant now = Instant.now();
            var note = CliUndoNote.read(dir, now);
            if (!deferDelete) {
                CliUndoNote.delete(dir);
            }
            if (note.isEmpty()) {
                return none;
            }
            if (!changed) {
                ModRuntime.logger().warn("cli-undo-pending.json found but the mods folder had not changed; ignoring it.");
                return none;
            }
            CliUndoNote.Applied applied = CliUndoNote.apply(note.get(), current, vsOps, now);
            if (applied.undoEntry() == null) {
                ModRuntime.logger().warn("cli-undo-pending.json did not match the mods folder; ignoring it.");
            }
            return applied;
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("Could not use cli-undo-pending.json: {}", e.toString());
            return none;
        }
    }

    static boolean hasModsLight(JsonObject opsDoc, JsonArray currentInventory) {
        if (opsDoc == null || !opsDoc.has("mods_light") || !opsDoc.get("mods_light").isJsonObject()) {
            return false;
        }
        JsonObject light = opsDoc.getAsJsonObject("mods_light");
        if (!light.has("mods") || !light.get("mods").isJsonArray()) {
            return false;
        }
        return !light.getAsJsonArray("mods").isEmpty() || currentInventory == null || currentInventory.isEmpty();
    }

    static int modHistoryDays(ServerContext server) {
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh();
            return ModHistoryStore.parseConfInt(conf.raw(ConfKeys.MOD_HISTORY_DAYS.name()), ModHistoryStore.DEFAULT_RETENTION_DAYS, 0);
        } catch (RuntimeException ignored) {
            return ModHistoryStore.DEFAULT_RETENTION_DAYS;
        }
    }

    static int modHistoryMaxEntries(ServerContext server) {
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh();
            return ModHistoryStore.parseConfInt(conf.raw(ConfKeys.MOD_HISTORY_MAX_ENTRIES.name()), ModHistoryStore.DEFAULT_MAX_ENTRIES, 1);
        } catch (RuntimeException ignored) {
            return ModHistoryStore.DEFAULT_MAX_ENTRIES;
        }
    }

    /** Light mods side-score snapshot on jar change (no forensics walk). */
    public static void applyModsLight(ServerContext server, JsonArray inventorySnapshot) {
        applyModsLight(server, inventorySnapshot, "jar_change");
    }

    /** Light mods side-score snapshot on jar change or first-boot seed (no forensics walk). */
    public static void applyModsLight(ServerContext server, JsonArray inventorySnapshot, String trigger) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.modsLightOnJarChange()) {
                return;
            }
            String serverDir = server.serverDirectory().toString();
            JsonObject optional = new JsonObject();
            optional.add("mods_inventory_snapshot", inventorySnapshot.deepCopy());
            try {
                JsonObject ignores = StateManager.getIgnoredClientMods(WatchtowerPaths.statePath(server));
                if (ignores != null && ignores.size() > 0) {
                    optional.add("ignored_client_mods", ignores);
                }
            } catch (Exception ignored) {
                // ignore load failures
            }
            // Reuse running_mods when present, else seed from disk jars.
            JsonObject cache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            if (cache.has(OpsCacheSchema.RUNNING_MODS)
                    && cache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS).has(OpsCacheSchema.RUNNING_MODS_MODS)) {
                optional.add("mods",
                        cache.getAsJsonObject(OpsCacheSchema.RUNNING_MODS)
                                .get(OpsCacheSchema.RUNNING_MODS_MODS).deepCopy());
            }
            if (!optional.has("mods") || optional.getAsJsonArray("mods").isEmpty()) {
                optional.add("mods", ModJarMetadataReader.listModsFromDir(serverDir));
            }
            JsonArray mods = optional.getAsJsonArray("mods");
            ModJarMetadataReader.mergeDisabledJarsFromDisk(mods, serverDir);
            if (!hasAnyDependencies(mods)) {
                ModJarMetadataReader.enrichModArray(mods, serverDir);
            }
            if (config.worldRiskEnabled()) {
                Set<String> liveDims = liveDimensionIds(server);
                WorldRiskAnalyzer.attachToMods(
                        mods,
                        server.serverDirectory(),
                        liveDims);
            }
            dev.mcstatus.watchtower.core.collect.mods.ModSideScorer.apply(optional, config, serverDir,
                    RulebookRuntime.limits());
            JsonObject light = new JsonObject();
            light.addProperty("updated_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            light.addProperty("trigger", trigger != null ? trigger : "jar_change");
            if (optional.has("mods")) {
                light.add("mods", optional.get("mods"));
            }
            if (optional.has("client_only_mods")) {
                light.add("client_only_mods", optional.get("client_only_mods"));
            }
            if (optional.has("client_only_mods_summary")) {
                light.add("client_only_mods_summary", optional.get("client_only_mods_summary"));
            }
            if (optional.has("ignored_client_mods")) {
                light.add("ignored_client_mods", optional.get("ignored_client_mods"));
            }
            OpsCacheWriter.applyModsLight(StorageHandles.opsStoreForServer(server.serverDirectory()), light);
        } catch (Exception e) {
            ModRuntime.logger().debug("Mods light on jar change failed: {}", e.toString());
        }
    }

    private static boolean hasAnyDependencies(JsonArray mods) {
        if (mods == null || mods.isEmpty()) {
            return true;
        }
        for (var el : mods) {
            if (el.isJsonObject() && el.getAsJsonObject().has("dependencies")) {
                return true;
            }
        }
        return false;
    }

    /** Live dimension resource locations from world_pressure census when present. */
    static Set<String> liveDimensionIds(ServerContext server) {
        Set<String> out = new HashSet<>();
        try {
            JsonObject cache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            if (!cache.has("world_pressure") || !cache.get("world_pressure").isJsonObject()) {
                return out;
            }
            JsonObject wp = cache.getAsJsonObject("world_pressure");
            if (!wp.has("dimensions") || !wp.get("dimensions").isJsonArray()) {
                return out;
            }
            for (var el : wp.getAsJsonArray("dimensions")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject d = el.getAsJsonObject();
                if (d.has("name") && !d.get("name").isJsonNull()) {
                    out.add(d.get("name").getAsString());
                } else if (d.has("id") && !d.get("id").isJsonNull()) {
                    out.add(d.get("id").getAsString());
                }
            }
        } catch (Exception ignored) {
            // empty
        }
        return out;
    }

    /** Servers whose first inventory scan since start has already looked at the start-up Modrinth scan. */
    private static final Set<Path> BOOT_SCAN_SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** What starts the scan; tests swap it so nothing reaches the internet. */
    static volatile java.util.function.Consumer<ServerContext> modrinthScanStarter = OpsScanService::startModrinthScan;

    static void resetBootScanForTests() {
        BOOT_SCAN_SEEN.clear();
        modrinthScanStarter = OpsScanService::startModrinthScan;
    }

    /** The start-up scan runs only with lookup on, setup finished and not in disaster-recovery mode. */
    static boolean bootModrinthScanWanted(ReportConfig config, boolean setupFinished) {
        return config.modrinthLookup() && !config.disasterRecovery() && setupFinished;
    }

    /**
     * Starts one Modrinth scan after the first inventory scan at start, however recent the last scan was.
     * Returns true when a scan was started.
     */
    static boolean maybeStartModrinthBootScan(ServerContext server) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            boolean setupFinished = new SetupWizardStore(WatchtowerPaths.watchtowerRoot(server)).finished();
            if (!bootModrinthScanWanted(config, setupFinished)) {
                return false;
            }
            modrinthScanStarter.accept(server);
            return true;
        } catch (Exception e) {
            ModRuntime.logger().warn("[Watchtower] Modrinth start-up scan failed to start: {}", e.toString());
            return false;
        }
    }

    /** Starts a dedicated Modrinth scan when lookup + auto-scan-on-mod-changes are enabled. */
    public static void maybeStartModrinthAutoScan(ServerContext server) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.modrinthLookup() || !config.modrinthAutoScanOnModChanges() || config.disasterRecovery()) {
                return;
            }
            modrinthScanStarter.accept(server);
        } catch (Exception e) {
            ModRuntime.logger().warn("[Watchtower] Modrinth auto-scan failed to start: {}", e.toString());
        }
    }

    static void startModrinthScan(ServerContext server) {
        WatchtowerRuntimeState runtime = ModRuntime.state();
        if (runtime == null) {
            return;
        }
        if (!runtime.tryBeginModrinthScan()) {
            ModRuntime.logger().info("[Watchtower] Modrinth scan skipped, a scan is already running");
            return;
        }
        runtime.setModrinthScanStage("prepare", "Preparing Modrinth scan");
        // The runner ends its own begin lock if it throws (R49 D9 M1).
        ModrinthScanRunner.continueAfterBegin(
                server,
                runtime,
                msg -> ModRuntime.logger().info("[Watchtower] {}", msg)
        );
    }

    public static void scanBackupsLive(ServerContext server) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        if (!config.hasBackupDirs()) {
            return;
        }
        // BAU freshness window: limit.backup.stale_hours (24 h unless BACKUP_STALE_HOURS says otherwise) — not report LOOKBACK_HOURS (in_lookback is informational only)
        double cutoff = Instant.now().getEpochSecond()
                - RulebookRuntime.limits().value("limit.backup.stale_hours") * 3600.0;
        JsonObject staging = new JsonObject();
        staging.add("optional", new JsonObject());
        CraftyCollector.scanBackups(staging, config.serverDir(), cutoff, config);
        JsonObject optional = staging.getAsJsonObject("optional");
        JsonObject lastBackup = optional.has("last_backup")
                ? optional.getAsJsonObject("last_backup") : null;
        com.google.gson.JsonElement inventory = optional.has("backup_inventory")
                ? optional.get("backup_inventory") : null;
        OpsCacheWriter.applyBackupsLive(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                lastBackup,
                inventory,
                RulebookRuntime.limits().value("limit.backup.stale_hours"));
        rebuildIncidentStories(server);
        refreshIssuesLive(server);
        try {
            BackupVerifyScheduler.get().enqueueAfterScan();
        } catch (Exception ignored) {
        }
    }

    /**
     * A full sample for the calling thread (D6): the server is sampled only on its own thread; elsewhere this is the
     * last sample the server thread took ({@link LiveMetricsService#lastSample()}), or null before the first one.
     */
    static WatchtowerSample.Sample sampleForThisThread(ServerContext server) {
        return ServerThread.isCurrent() ? server.collectSample() : LiveMetricsService.get().lastSample();
    }

    public static JsonArray scanRunningMods(ServerContext server) throws IOException {
        WatchtowerSample.Sample sample = sampleForThisThread(server);
        if (sample == null) {
            // No sample yet this world: keep the stored running-mods list rather than write an empty one.
            scanModsInventory(server);
            return new JsonArray();
        }
        List<RunningModsCollector.ModRow> rows = new ArrayList<>();
        for (WatchtowerSample.ModSample m : sample.mods()) {
            rows.add(new RunningModsCollector.ModRow(
                    m.id(),
                    m.version(),
                    m.displayName(),
                    m.jarFile(),
                    m.nested(),
                    m.parentJar(),
                    m.nestedPath()));
        }
        JsonArray mods = RunningModsCollector.toJsonArray(rows);
        // Fold nested ModList peers under parents before persisting.
        ModNesting.foldRunningMods(mods, server.serverDirectory().toAbsolutePath().toString());
        OpsCacheWriter.applyRunningMods(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                mods,
                RulebookRuntime.limits());
        scanModsInventory(server);
        return mods;
    }

    public static ActivityLedgerScanner.ScanResult scanActivity(ServerContext server) throws IOException {
        OpsLogTailScanner.ScanResult unified = scanOpsLog(server);
        return new ActivityLedgerScanner.ScanResult(
                unified.scannedAt(),
                unified.newActivityCount(),
                unified.activityEvents(),
                unified.updatedOffset(),
                unified.context()
        );
    }

    public static CrashMtimeScanner.ScanResult scanCrashes(ServerContext server) throws IOException {
        Path statePath = WatchtowerPaths.statePath(server);
        Path rollupsPath = WatchtowerPaths.performanceRollupsPath(server);
        String serverDir = server.serverDirectory().toAbsolutePath().toString();
        ReportConfig config = ModReportConfig.forServer(server);
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(
                serverDir, statePath, config.crashEnrichOnMtime());
        OpsCacheWriter.applyScanResult(
                StorageHandles.opsStoreForServer(server.serverDirectory()), statePath, rollupsPath, scan, OpsCacheSchema.SOURCE_SCAN);
        rebuildIncidentStories(server);
        writeCrashPages(server);
        return scan;
    }

    /** Writes the HTML page beside each stale crash text. Uses live scan data only. */
    private static void writeCrashPages(ServerContext server) {
        try {
            CrashPageWriter.Result result = CrashPageWriter.writeForBoot(
                    server.serverDirectory(),
                    (java.util.function.Supplier<JsonObject>) null,
                    20,
                    DashboardHttpServer.crashFamilies(),
                    dev.mcstatus.watchtower.HostSetup.hostMemorySteps(server));
            CrashPageLog.logFailures(server.serverDirectory(), result.failedFiles());
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Crash page write failed: {}", e.toString());
        }
    }

    public static void runRoutinePoll(ServerContext server) {
        try {
            scanCrashes(server);
        } catch (Exception e) {
            ModRuntime.logger().debug("Ops routine crash poll failed: {}", e.toString());
        }
        try {
            maybeBuildWeeklyDigest(server);
        } catch (Exception e) {
            ModRuntime.logger().debug("Weekly digest poll failed: {}", e.toString());
        }
        try {
            writeExternalKillHeartbeat(server);
        } catch (Exception e) {
            ModRuntime.logger().debug("External-kill heartbeat failed: {}", e.toString());
        }
    }

    /** Touch last_alive_at + cgroup oom_kill counter for post-mortem external-kill detection. */
    static void writeExternalKillHeartbeat(ServerContext server) {
        if (server == null) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.externalKillDetectEnabled()) {
                return;
            }
            Path statePath = WatchtowerPaths.statePath(server);
            Instant now = Instant.now();
            ExternalKillSessionWriter.heartbeat(statePath, now, CgroupProbe.oomKillCount(), hostMemorySplit(now));
        } catch (Exception e) {
            ModRuntime.logger().debug("External-kill heartbeat write failed: {}", e.toString());
        }
    }

    /** The memory split from the newest live sample, or null when the sample cannot give one. */
    private static JsonObject hostMemorySplit(Instant now) {
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            JsonObject latest = live.has("latest") && live.get("latest").isJsonObject()
                    ? live.getAsJsonObject("latest") : live;
            return dev.mcstatus.watchtower.core.analyze.ExternalKillHostMemory.build(latest, now).orElse(null);
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Host memory split unavailable: {}", e.toString());
            return null;
        }
    }

    /** The digest's scorecard: the same low-TPS minutes setting the Overview scorecard follows. */
    static JsonObject digestScorecard(JsonObject facts, JsonObject opsCache, Path rollupsPath, ReportConfig config) {
        JsonObject scorecard = ScorecardBuilder.build(opsCache, rollupsPath,
                OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config),
                OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                OverviewMetaBuilder.scorecardLowTpsMinutes(RulebookRuntime.limits()));
        // The digest keeps its time-stamped snapshot, but its grade is the stored status of that moment.
        OverviewMetaBuilder.adoptStoredStatus(scorecard, opsCache);
        return scorecard;
    }

    /**
     * Build and persist a weekly ops digest now. {@code trigger} is {@code "auto"} or {@code "manual"}.
     *
     * @return the new digest entry, or null when disabled / build failed
     */
    public static JsonObject buildWeeklyDigest(ServerContext server, String trigger) {
        return buildWeeklyDigest(server, trigger, false);
    }

    /**
     * As above. With {@code redoNewest} the newest stored digest is made again in place (same week, same id) because
     * the jar or rulebook that wrote it is not the one running now.
     */
    static JsonObject buildWeeklyDigest(ServerContext server, String trigger, boolean redoNewest) {
        if (server == null) {
            return null;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.weeklyDigestEnabled()) {
                return null;
            }
            OpsStore ops = StorageHandles.opsStoreForServer(server.serverDirectory());
            Path rollupsPath = WatchtowerPaths.performanceRollupsPath(server);
            JsonObject opsCache = ops.readDocument();
            int loadHours = Math.max(1, config.weeklyDigestIntervalDays()) * 24 * 2;
            List<JsonObject> rows = StorageHandles.rollupSource(rollupsPath).rollupsForHours(loadHours);

            JsonObject scorecard = digestScorecard(null, opsCache, rollupsPath, config);
            JsonArray priorHistory = priorDigestHistory(opsCache);
            JsonObject replaced = null;
            if (redoNewest && priorHistory.size() > 0 && priorHistory.get(0).isJsonObject()) {
                replaced = priorHistory.get(0).getAsJsonObject();
                JsonArray rest = new JsonArray();
                for (int i = 1; i < priorHistory.size(); i++) {
                    rest.add(priorHistory.get(i));
                }
                priorHistory = rest;
            }
            WeeklyDigestBuilder.Settings settings = new WeeklyDigestBuilder.Settings(
                    config.weeklyDigestEnabled(),
                    config.weeklyDigestIntervalDays(),
                    config.weeklyDigestHistoryMax()
            );
            JsonObject entry = WeeklyDigestBuilder.build(
                    opsCache, scorecard, rows, priorHistory,
                    trigger != null ? trigger : "auto",
                    settings,
                    Instant.now(),
                    RulebookRuntime.limits(),
                    digestDayInputs(server),
                    server.modVersion(),
                    RulebookText.bookVersion());
            if (entry == null) {
                return null;
            }
            if (replaced != null) {
                entry = WeeklyDigestBuilder.carryOver(replaced, entry);
            }
            OpsCacheWriter.applyWeeklyDigest(
                    ops, entry, config.weeklyDigestHistoryMax(), replaced != null);
            return entry;
        } catch (Exception e) {
            ModRuntime.logger().debug("Weekly digest build failed: {}", e.toString());
            return null;
        }
    }

    /**
     * Cadence gate — builds a digest when history is empty or the newest entry is older than the interval.
     */
    public static void maybeBuildWeeklyDigest(ServerContext server) {
        if (server == null) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.weeklyDigestEnabled()) {
                return;
            }
            JsonObject opsCache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
            JsonArray history = priorDigestHistory(opsCache);
            if (history.size() > 0 && history.get(0).isJsonObject()) {
                JsonObject latest = history.get(0).getAsJsonObject();
                boolean due = true;
                if (latest.has("generated_at") && !latest.get("generated_at").isJsonNull()) {
                    Instant last = TimeParse.parseTime(latest.get("generated_at").getAsString());
                    if (last != null) {
                        long intervalSec = (long) Math.max(1, config.weeklyDigestIntervalDays()) * 86400L;
                        due = Instant.now().getEpochSecond() - last.getEpochSecond() >= intervalSec;
                    }
                }
                if (!due) {
                    // First scan after a jar or rulebook change: make the newest digest again, in place. A digest
                    // that is already due is left alone; the normal build below makes a new one for the new week.
                    if (WeeklyDigestBuilder.madeByOlder(latest, server.modVersion(), RulebookText.bookVersion())) {
                        buildWeeklyDigest(server, "auto", true);
                    }
                    return;
                }
            }
            buildWeeklyDigest(server, "auto");
        } catch (Exception e) {
            ModRuntime.logger().debug("Weekly digest cadence check failed: {}", e.toString());
        }
    }

    private static JsonArray priorDigestHistory(JsonObject opsCache) {
        if (opsCache != null
                && opsCache.has(OpsCacheSchema.WEEKLY_DIGEST)
                && opsCache.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()) {
            JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST);
            if (block.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    && block.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()) {
                return block.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
            }
        }
        return new JsonArray();
    }

    private static JsonObject buildPregenHint(ServerContext server) {
        JsonObject hint = new JsonObject();
        try {
            JsonObject live = LiveMetricsService.get().getLiveResponse();
            if (live.has("chunky_pregen")) {
                JsonObject chunky = live.getAsJsonObject("chunky_pregen");
                boolean active = chunky.has("pregen_active") && chunky.get("pregen_active").getAsBoolean();
                hint.addProperty("chunky_active", active);
                if (chunky.has("last") && chunky.get("last").isJsonObject()) {
                    JsonObject last = chunky.getAsJsonObject("last");
                    if (last.has("pct")) {
                        hint.addProperty("chunky_detail", last.get("pct").getAsDouble() + "%");
                    }
                }
            }
            if (live.has("dh_pregen")) {
                JsonObject dh = live.getAsJsonObject("dh_pregen");
                boolean active = dh.has("pregen_active") && dh.get("pregen_active").getAsBoolean();
                hint.addProperty("dh_active", active);
                if (dh.has("last") && dh.get("last").isJsonObject()) {
                    JsonObject last = dh.getAsJsonObject("last");
                    if (last.has("pct")) {
                        hint.addProperty("dh_detail", last.get("pct").getAsDouble() + "%");
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return hint;
    }

    public static JsonObject buildManualIncident(ServerContext server, String note, String trigger) {
        return buildManualIncident(server, note, trigger, LiveMetricsService.get().entitySnapshot());
    }

    static JsonObject buildManualIncident(ServerContext server, String note, String trigger,
                                          LiveMetricsService.EntitySnapshot cached) {
        List<OnlinePlayerView> live = server.onlinePlayers();
        List<OnlinePlayerView> players = live == null || live.isEmpty() ? List.of() : List.copyOf(live);
        return buildManualIncident(server, note, trigger, cached, server.playerCount(), players,
                server.smoothedMspt(), lagMsptWarn(server), RulebookRuntime.limits());
    }

    /** What an incident needs from the live server, copied once on a thread that may read it. */
    public record IncidentInputs(LiveMetricsService.EntitySnapshot entities, int playersOnline,
                                 List<OnlinePlayerView> players, double mspt) {
    }

    /** Call on the server thread. Reads memory only. */
    public static IncidentInputs captureIncidentInputs(ServerContext server) {
        List<OnlinePlayerView> live = server.onlinePlayers();
        List<OnlinePlayerView> players = live == null || live.isEmpty() ? List.of() : List.copyOf(live);
        return new IncidentInputs(LiveMetricsService.get().entitySnapshot(), server.playerCount(),
                players, server.smoothedMspt());
    }

    /**
     * Runs {@link #captureIncidentInputs} on the server thread and waits for it, so a caller on another thread never
     * reads the live player list itself. Throws {@link java.util.concurrent.TimeoutException} when the server thread
     * does not get to it within {@code wait} or refuses the task because it is stopping. Never call it on the server
     * thread itself.
     */
    public static IncidentInputs captureIncidentInputsOnServerThread(ServerContext server, java.time.Duration wait)
            throws java.util.concurrent.TimeoutException, InterruptedException {
        java.util.concurrent.CompletableFuture<IncidentInputs> done = new java.util.concurrent.CompletableFuture<>();
        try {
            server.execute(() -> {
                if (done.isDone()) {
                    return;
                }
                try {
                    done.complete(captureIncidentInputs(server));
                } catch (RuntimeException e) {
                    done.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) {
            throw new java.util.concurrent.TimeoutException("the server thread refused the task");
        }
        try {
            return done.get(wait.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            done.cancel(false);
            throw e;
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            throw cause instanceof RuntimeException re ? re : new IllegalStateException(cause);
        }
    }

    /** Safe off the server thread: tails the log and builds the incident from the copied inputs. */
    public static JsonObject buildManualIncident(ServerContext server, String note, String trigger,
                                                 IncidentInputs inputs) {
        return buildManualIncident(server, note, trigger, inputs.entities(), inputs.playersOnline(),
                inputs.players(), inputs.mspt(), lagMsptWarn(server), RulebookRuntime.limits());
    }

    /** Reads nothing live from the server. The caller copies players and MSPT on its own thread. */
    static JsonObject buildManualIncident(ServerContext server, String note, String trigger,
                                          LiveMetricsService.EntitySnapshot cached,
                                          int playersOnline, List<OnlinePlayerView> players,
                                          double mspt, double msptWarn,
                                          dev.mcstatus.watchtower.core.rulebook.LimitResolver limits) {
        return buildManualIncident(server, note, trigger, cached, playersOnline, players, mspt, msptWarn, limits, 5000);
    }

    /** As above, with the configured tick-lag throttle so the caller does not read the log tail a second time. */
    static JsonObject buildManualIncident(ServerContext server, String note, String trigger,
                                          LiveMetricsService.EntitySnapshot cached,
                                          int playersOnline, List<OnlinePlayerView> players,
                                          double mspt, double msptWarn,
                                          dev.mcstatus.watchtower.core.rulebook.LimitResolver limits,
                                          int tickLagThrottleMs) {
        Instant now = Instant.now();
        String id = IncidentWriter.newIncidentId(now);

        JsonObject incident = new JsonObject();
        incident.addProperty("id", id);
        incident.addProperty("pinned_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
        incident.addProperty("source", "manual");
        incident.addProperty("trigger", trigger != null ? trigger : "manual");
        incident.addProperty("severity",
                LagSpikeDetector.severity(mspt, DerivedTps.fromMspt(mspt), msptWarn, limits));
        if (note != null && !note.isBlank()) {
            incident.addProperty("note", note);
        }
        if (!Double.isNaN(mspt)) {
            incident.addProperty("tps", round2(DerivedTps.fromMspt(mspt)));
            incident.addProperty("mspt", round1(mspt));
        }
        incident.addProperty("players_online", playersOnline);
        incident.add("players", playersArray(players));
        WatchtowerSample.HeapMb heap = WatchtowerSample.sampleHeapOnly();
        if (heap != null) {
            incident.addProperty("heap_used_gb", round2(heap.used() / 1024.0));
            incident.addProperty("heap_max_gb", round2(heap.max() / 1024.0));
        }
        if (cached != null && cached.entities() >= 0) {
            incident.addProperty("entities", cached.entities());
        }
        if (cached != null && cached.chunks() >= 0) {
            incident.addProperty("chunks", cached.chunks());
        }

        try {
            OpsLogTailScanner.ScanResult tail = OpsLogTailScanner.scanTail(
                    server.serverDirectory().toAbsolutePath().toString(),
                    OpsLogTailScanner.DEFAULT_TAIL_LINES,
                    tickLagThrottleMs);
            JsonObject ctx = tail.context();
            CpuUsageSampler.Reading cpu = LiveHostSampler.cpu();
            if (cpu.hostCpuPct() != null) {
                ctx.addProperty("host_cpu_pct", round1(cpu.hostCpuPct()));
            }
            if (cpu.coresUsed() != null) {
                ctx.addProperty("cpu_cores_used", round2(cpu.coresUsed()));
            }
            if (cpu.limitCores() != null) {
                ctx.addProperty("cpu_limit_cores", round2(cpu.limitCores()));
            }
            incident.add("context", ctx);
        } catch (IOException e) {
            incident.add("context", new JsonObject());
        }

        incident.addProperty("narrative", LagIssueBuilder.buildNarrative(incident));
        incident.add("findings", LagIssueBuilder.buildFindings(incident, RulebookRuntime.limits()));
        String suspect = LagIssueBuilder.primarySuspect(incident, RulebookRuntime.limits());
        if (suspect != null) {
            incident.addProperty("primary_suspect", suspect);
        }
        return incident;
    }

    public static JsonObject writeIncident(ServerContext server, JsonObject incident) throws IOException {
        ReportConfig config = ModReportConfig.forServer(server);
        StorageHandles.incidentStore(WatchtowerFiles.incidentsDir(server.serverDirectory())).write(incident, config.incidentMaxFiles());

        JsonObject lagIssue = LagIssueBuilder.buildPeekEntry(incident, RulebookRuntime.limits());
        JsonObject lagEvent = OpsLogTailScanner.lagIncidentEvent(
                incident.get("id").getAsString(), Instant.now());
        OpsCacheWriter.applyLagIncident(
                StorageHandles.opsStoreForServer(server.serverDirectory()),
                incident,
                lagIssue,
                lagEvent);
        LagSpikeDetector.armResolveConfirm();
        rebuildIncidentStories(server);
        return incident;
    }

    /** Rebuild cross-domain incident stories into ops-cache (best-effort). */
    public static void rebuildIncidentStories(ServerContext server) {
        if (server == null) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            IncidentStoryBuilder.Settings settings = new IncidentStoryBuilder.Settings(
                    config.incidentStoryEnabled(),
                    config.incidentStoryWindowMin(),
                    config.incidentStoryLookbackHours(),
                    config.incidentStoryMax(),
                    config.backupStaleHours()
            );
            OpsCacheWriter.applyIncidentStories(
                    StorageHandles.opsStoreForServer(server.serverDirectory()),
                    settings,
                    null);
        } catch (Exception e) {
            ModRuntime.logger().debug("Incident story rebuild failed: {}", e.toString());
        }
    }

    private static JsonArray playersArray(List<OnlinePlayerView> players) {
        JsonArray arr = new JsonArray();
        if (players == null) {
            return arr;
        }
        for (OnlinePlayerView p : players) {
            JsonObject row = new JsonObject();
            row.addProperty("name", p.name());
            row.addProperty("uuid", p.uuid());
            row.addProperty("ping", p.ping());
            row.addProperty("dimension", p.dimension());
            arr.add(row);
        }
        return arr;
    }

    /** The MSPT warn line the lag detector uses. The conf is read the same way the detector reads it. */
    private static double lagMsptWarn(ServerContext server) {
        try {
            return OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), ModReportConfig.forServer(server));
        } catch (Exception e) {
            double v = RulebookRuntime.limits().value("limit.band.mspt.danger");
            return Double.isNaN(v) ? 50.0 : v;
        }
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
