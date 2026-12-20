package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.util.Json;
import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ChunkyLogSupport;
import dev.mcstatus.watchtower.core.collect.FmlIssueParser;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.LogLagLines;
import dev.mcstatus.watchtower.core.collect.LogLineCap;
import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.PlayerTracker;
import dev.mcstatus.watchtower.core.collect.PregenLogSupport;
import dev.mcstatus.watchtower.core.collect.PregenParser;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.util.LogReader;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.ReportProgress;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scan Minecraft server logs (ported from {@code scan_logs}).
 */
public final class LogScanner {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(LogScanner.class.getName());

    private LogScanner() {
    }

    public static void scanLogs(String serverDir, JsonObject staging, double cutoff, ReportConfig config) {
        scanLogs(serverDir, staging, cutoff, config, ReportProgress.NOOP);
    }

    public static void scanLogs(
            String serverDir,
            JsonObject staging,
            double cutoff,
            ReportConfig config,
            ReportProgress progress
    ) {
        scanLogs(serverDir, staging, cutoff, config, progress, Instant.now());
    }

    public static void scanLogs(
            String serverDir,
            JsonObject staging,
            double cutoff,
            ReportConfig config,
            ReportProgress progress,
            Instant nowInstant
    ) {
        ReportProgress p = progress != null ? progress : ReportProgress.NOOP;
        JsonObject mc = staging.getAsJsonObject("minecraft");
        List<Path> logFiles = GzipLineReader.iterLogFiles(serverDir, config.logGzipCount(), cutoff);
        ZonedDateTime now = nowInstant.atZone(ZoneId.systemDefault());
        int total = logFiles.size();
        p.found("logs", total);
        if (total > 0) {
            p.units(0, total);
            p.detail("Found " + total + " log file" + (total == 1 ? "" : "s") + "…");
        }

        // Ruling (MN1 T5): one installed set per scan. Jar ids when there are any, else the log's own mod list;
        // every row writer reads this set. An empty set means unknown, so no filtering is done.
        Set<String> installedIds = installedIds(serverDir);
        ScanState state = new ScanState(now, config.errorIgnorePatterns(), installedIds);
        state.modLogAnalyzer.knownMods(knownMods(serverDir));

        // Pregen reads latest.log and the newest rotated logs only. debug.log repeats the INFO lines.
        Set<Path> rotatedForPregen = new HashSet<>(PregenParser.recentGzLogs(
                Path.of(serverDir, "logs"), Math.max(12, config.logGzipCount())));
        int index = 0;
        for (Path logPath : logFiles) {
            index++;
            String logName = logPath.getFileName().toString();
            state.pregenFile = logName.equals("latest.log") || rotatedForPregen.contains(logPath);
            String rel = CollectSupport.relLogPath(serverDir, logPath);
            p.units(index, total);
            p.detail("Scanning log " + index + "/" + total + ": " + rel);
            // Only the live log feeds known issues, so an old log cannot raise an issue. A window never runs
            // across two files either: the files are read newest first.
            state.knownLive = logName.equals("latest.log");
            state.knownScan = LogKnownIssues.active().newScan(installedIds);
            state.knownTs = null;
            state.oom = new OomLines();
            try {
                GzipLineReader.forEachLine(logPath, staging, (lineNo, line) ->
                        processLine(staging, mc, cutoff, rel, lineNo, line, state));
            } catch (IOException e) {
                // an unreadable log is skipped, and the report says so in plain words
                LOG.log(java.util.logging.Level.WARNING, "Log scan skipped or cut short: " + rel, e);
                if (e instanceof java.nio.file.NoSuchFileException) {
                    // rotated away between the listing and the open: nothing to warn about
                    continue;
                }
                if (dev.mcstatus.watchtower.core.util.LogReader.isOpenRefused(e)) {
                    dev.mcstatus.watchtower.core.util.LogReader.warnUnreadable(staging, logPath);
                } else {
                    dev.mcstatus.watchtower.core.util.LogReader.warnReadIncomplete(staging, logPath);
                }
            } finally {
                if (state.knownLive) {
                    state.knownRows.add(state.knownScan.finish(), isoOrNull(state.knownTs));
                }
            }
        }

        PlayerTracker.replayPlayerEvents(state.players, state.playerRawEvents);

        if (!state.maxLine.isEmpty()) {
            mc.addProperty("last_log_line",
                    state.maxLine.length() > 300 ? state.maxLine.substring(0, 300) : state.maxLine);
            mc.addProperty("last_log_file", state.maxFile);
            mc.addProperty("last_log_line_no", state.maxLineNo);
        }
        if (state.maxTs != null) {
            mc.addProperty("last_log_time", CollectSupport.iso(state.maxTs));
        }

        Path latest = Path.of(serverDir, "logs", "latest.log");
        if (Files.isRegularFile(latest)) {
            try {
                ZonedDateTime mtime = Files.getLastModifiedTime(latest).toInstant().atZone(now.getZone());
                mc.addProperty("latest_log_mtime", CollectSupport.iso(mtime));
                if (state.maxTs == null || mtime.isAfter(state.maxTs)) {
                    mc.addProperty("last_log_time", CollectSupport.iso(mtime));
                }
            } catch (IOException ignored) {
                // skip
            }
        }
        Double logGap = LogGap.minutes(latest, state.maxTs, nowInstant);
        if (logGap != null) {
            staging.addProperty("health_log_gap_minutes", logGap);
        }

        JsonObject dhBlock = PregenParser.dhBlock(state.dhState, now, state.serverStarted);
        if (dhBlock != null) {
            staging.getAsJsonObject("optional").add("dh_pregen", dhBlock);
        }
        JsonObject chunkyBlock = PregenParser.chunkyBlock(state.chunkyState, now, state.serverStarted);
        if (chunkyBlock != null) {
            staging.getAsJsonObject("optional").add("chunky_pregen", chunkyBlock);
        }

        mc.addProperty("cant_keep_up_count", state.tickLagSeen.size());
        if (state.cutLines > 0) {
            mc.addProperty("cut_lines", state.cutLines);
        }
        List<JsonObject> sessionEvidence = new ArrayList<>();
        List<JsonObject> historicalEvidence = new ArrayList<>();
        for (JsonObject ev : state.tickLagEvidence) {
            ZonedDateTime evTime = CollectSupport.parseTime(Json.str(ev, "time", ""));
            if (state.serverStarted != null && evTime != null && evTime.isBefore(state.serverStarted)) {
                historicalEvidence.add(ev);
            } else {
                sessionEvidence.add(ev);
            }
        }
        mc.add("tick_lag_evidence", toJsonArray(state.tickLagEvidence));
        mc.add("tick_lag_session_evidence", toJsonArray(sessionEvidence));
        mc.add("tick_lag_historical_evidence", toJsonArray(historicalEvidence));

        int sessionCount;
        int historicalCount = 0;
        if (state.serverStarted != null) {
            sessionCount = 0;
            for (String key : state.tickLagSeen) {
                String tsPart = key.contains("|") ? key.substring(0, key.indexOf('|')) : key;
                ZonedDateTime tsDt = CollectSupport.parseTime(tsPart);
                if (tsDt != null && tsDt.isBefore(state.serverStarted)) {
                    historicalCount++;
                } else {
                    sessionCount++;
                }
            }
        } else {
            sessionCount = state.tickLagSeen.size();
        }
        mc.addProperty("cant_keep_up_session_count", sessionCount);
        mc.addProperty("cant_keep_up_historical_count", historicalCount);

        JsonObject logErrors = new JsonObject();
        logErrors.addProperty("error", state.errorCount);
        logErrors.addProperty("fatal", state.fatalCount);
        JsonArray topArr = new JsonArray();
        state.errorSigs.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(3)
                .forEach(e -> {
                    JsonObject item = new JsonObject();
                    item.addProperty("message", e.getKey());
                    item.addProperty("count", e.getValue());
                    topArr.add(item);
                });
        logErrors.add("top", topArr);
        mc.add("log_errors", logErrors);
        mc.add("oom_evidence", toJsonArray(state.oomEvidence));
        JsonArray oomTimes = new JsonArray();
        state.oomTimes.forEach(t -> oomTimes.add(t == null ? "" : t));
        staging.add("oom_times", oomTimes);
        mc.addProperty("worst_tick_lag_ms", state.worstTickMs);
        if (state.serverStarted != null) {
            mc.addProperty("server_started", CollectSupport.iso(state.serverStarted));
        }
        mc.addProperty("launch_count", state.launchTimes.size());

        JsonObject playerStats = state.players.finalizeStats();
        if (!state.tickLagEvidence.isEmpty()) {
            JsonObject worstLag = state.tickLagEvidence.stream()
                    .max(Comparator.comparingInt(LogScanner::tickLagMsFromEvidence))
                    .orElse(null);
            if (worstLag != null) {
                ZonedDateTime lagTime = CollectSupport.parseTime(Json.str(worstLag, "time", ""));
                if (lagTime != null) {
                    playerStats.addProperty("concurrent_at_worst_lag", state.players.concurrentAt(lagTime));
                }
            }
        }
        mc.add("player_stats", playerStats);

        JsonArray startupWarnings = StartupWarnings.toJsonArray(state.startupWarnCounts);
        if (!startupWarnings.isEmpty()) {
            staging.getAsJsonObject("optional").add("startup_warnings", startupWarnings);
        }

        state.modLogAnalyzer.finish();
        JsonArray modLogErrors = state.modLogAnalyzer.toJsonArray();
        if (!modLogErrors.isEmpty()) {
            staging.getAsJsonObject("optional").add("mod_log_errors", modLogErrors);
        }
        if (!state.knownFails.isEmpty()) {
            staging.getAsJsonObject("optional").add("silent_fails", toJsonArray(state.knownFails));
        }
        if (state.mapRenderActive && state.mapRenderSource != null) {
            JsonObject mapRender = new JsonObject();
            mapRender.addProperty("active", true);
            mapRender.addProperty("source", state.mapRenderSource);
            if (state.mapRenderLastLine != null) {
                mapRender.addProperty("last_line", state.mapRenderLastLine);
            }
            staging.getAsJsonObject("optional").add("map_render", mapRender);
        }
        if (state.fmlBlockBuf.length() > 0 || state.fmlAccumulating) {
            if (state.fmlAccumulating && state.fmlBlockBuf.length() > 0) {
                // flush open block
            }
            JsonArray fmlIssues = FmlIssueParser.parse(state.fmlBlockBuf.toString());
            if (!fmlIssues.isEmpty()) {
                staging.getAsJsonObject("optional").add("fml_issues", fmlIssues);
            }
        }
        // CA-31: merge stderr; prefer last Done! boot from latest.log (outside incremental cutoff)
        {
            StderrBootMerger.Result stderr = StderrBootMerger.merge(
                    Path.of(serverDir),
                    config.forensicsStderrPaths() != null
                            ? config.forensicsStderrPaths()
                            : "logs/stderr.log,logs/stderr_stream.log",
                    staging);
            if (!stderr.lines().isEmpty()) {
                List<String> merged = new ArrayList<>(stderr.lines());
                merged.addAll(state.bootLines);
                state.bootLines.clear();
                state.bootLines.addAll(merged);
            }
            Double prevBoot = null;
            JsonObject optional = staging.getAsJsonObject("optional");
            if (optional.has("startup_profile_prev_total_sec")
                    && !optional.get("startup_profile_prev_total_sec").isJsonNull()) {
                prevBoot = optional.get("startup_profile_prev_total_sec").getAsDouble();
            }

            JsonObject profile = null;
            Path latestLog = Path.of(serverDir, "logs", "latest.log");
            if (Files.isRegularFile(latestLog)) {
                try {
                    profile = StartupProfileScanner.scanLastBootFromLog(latestLog, prevBoot, staging);
                } catch (Exception e) {
                    profile = null;
                }
            }
            String source = Json.str(profile == null ? new JsonObject() : profile, "source", "");
            if ("latest_log_no_done".equals(source) || "latest_log_last_boot".equals(source)) {
                // Unknown liveness still builds the row: the CLI says unknown when there is no world/session.lock,
                // which is exactly a first boot that failed before the world loaded.
                if (!config.javaRunning()) {
                    addLatestLogCrash(serverDir, latestLog, staging, mc, cutoff, state.installedIds, !config.disasterRecovery());
                }
            }
            // Fall back to in-window bootLines only when latest.log has no Done!
            if (profile == null
                    || "unknown".equals(Json.str(profile, "status", ""))
                    || "latest_log_no_done".equals(Json.str(profile, "source", ""))) {
                if (!state.bootLines.isEmpty()) {
                    JsonObject fromWindow = StartupProfileScanner.scan(state.bootLines, prevBoot);
                    if (fromWindow != null && fromWindow.size() > 0
                            && !"unknown".equals(Json.str(fromWindow, "status", ""))) {
                        profile = fromWindow;
                    } else if (profile == null || profile.size() == 0) {
                        profile = fromWindow;
                    }
                }
            }

            if (profile != null && profile.size() > 0) {
                if (!stderr.excerpt().isEmpty()) {
                    JsonArray excerpt = new JsonArray();
                    stderr.excerpt().forEach(excerpt::add);
                    profile.add("stderr_excerpt", excerpt);
                }
                if (!stderr.sources().isEmpty()) {
                    JsonArray sources = new JsonArray();
                    stderr.sources().forEach(sources::add);
                    profile.add("stderr_sources", sources);
                }
                optional.add("startup_profile", profile);
            } else if (!stderr.sources().isEmpty()) {
                JsonObject stderrOnly = new JsonObject();
                JsonArray excerpt = new JsonArray();
                stderr.excerpt().forEach(excerpt::add);
                stderrOnly.add("stderr_excerpt", excerpt);
                JsonArray sources = new JsonArray();
                stderr.sources().forEach(sources::add);
                stderrOnly.add("stderr_sources", sources);
                stderrOnly.addProperty("status", "unknown");
                optional.add("startup_profile", stderrOnly);
            }
        }
    }

    /**
     * A boot with no {@code Done}, a fatal line and no crash report in the window becomes a crash row built from
     * latest.log (LL2 #5), so the crash rules can name the cause. A boot that reached {@code Done} gives a row when the
     * server then stopped on an exception and wrote no report (LL4 #8).
     */
    private static void addLatestLogCrash(String serverDir, Path latestLog, JsonObject staging, JsonObject mc,
                                          double cutoff, Set<String> installed, boolean keepStage) {
        try {
            List<String> lines = LogReader.readAllLines(latestLog, null);
            List<String> unfinished = StartupProfileScanner.extractUnfinishedBootWindow(lines);
            boolean done = unfinished.isEmpty();
            List<String> window = done ? StartupProfileScanner.extractFinishedBootWindow(lines) : unfinished;
            if (!done && keepStage) {
                keepBootStage(serverDir, window);
            }
            // A report counts only when it is newer than the start of this unfinished boot (I7). Without a time on
            // the boot window, the log file's creation time stands in, then the old report cutoff.
            double since = bootStartEpoch(window, latestLog, cutoff);
            boolean reportPresent = crashReportInWindow(Path.of(serverDir, "crash-reports"), since);
            // An empty set keeps the name the fatal line gives.
            LogFatalCrash.active().fromBootWindow(window, done, reportPresent, installed).ifPresent(rec -> {
                if (!rec.has("time")) {
                    rec.addProperty("time", CollectSupport.iso(java.time.Instant
                            .ofEpochMilli(latestLog.toFile().lastModified()).atZone(java.time.ZoneId.systemDefault())));
                }
                JsonArray reports = mc.has("new_crash_reports") && mc.get("new_crash_reports").isJsonArray()
                        ? mc.getAsJsonArray("new_crash_reports") : new JsonArray();
                reports.add(rec);
                mc.add("new_crash_reports", reports);
            });
        } catch (Exception e) {
            CollectionWarnings.add(staging, "latest.log crash summary skipped: " + e.getMessage());
        }
    }

    /** B18: remembers how far this unfinished boot got, so a boot-failure crash group can show it. Never throws. */
    private static void keepBootStage(String serverDir, List<String> window) {
        try {
            dev.mcstatus.watchtower.core.collect.BootStage.fromLines(window).ifPresent(w -> {
                try {
                    dev.mcstatus.watchtower.core.collect.BootStage.record(
                            dev.mcstatus.watchtower.core.WatchtowerFiles.state(Path.of(serverDir)), w);
                } catch (java.io.IOException | RuntimeException e) {
                    // The stage is a nice-to-have; the crash row does not depend on it.
                }
            });
        } catch (RuntimeException e) {
            // Same: never let this stop the log scan.
        }
    }

    /** Start of the boot: its first timestamp, else latest.log's creation time, else the cutoff. */
    static double bootStartEpoch(List<String> window, Path latestLog, double cutoff) {
        for (String line : window) {
            java.time.ZonedDateTime at = CollectSupport.parseLogTs(line);
            if (at != null) {
                return at.toEpochSecond();
            }
        }
        try {
            java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(
                    latestLog, java.nio.file.attribute.BasicFileAttributes.class);
            return a.creationTime().toMillis() / 1000.0;
        } catch (Exception e) {
            return cutoff;
        }
    }

    private static boolean crashReportInWindow(Path dir, double cutoff) throws java.io.IOException {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            return s.anyMatch(p -> p.getFileName().toString().endsWith(".txt")
                    && p.toFile().lastModified() / 1000.0 >= cutoff);
        }
    }

    private static JsonArray toJsonArray(List<JsonObject> items) {
        JsonArray arr = new JsonArray();
        items.forEach(arr::add);
        return arr;
    }

    private static int tickLagMsFromEvidence(JsonObject ev) {
        return (int) Math.min(LogPatterns.tickLagMs(Json.str(ev, "quote", "")), Integer.MAX_VALUE);
    }

    /** True when the full log scan counts this line as lag (the shared list, {@link LogLagLines}). */
    public static boolean countsAsLag(String strippedLine) {
        return LogLagLines.active().countedByScan(strippedLine);
    }

    private static void processLine(
            JsonObject staging,
            JsonObject mc,
            double cutoff,
            String rel,
            int lineNo,
            String line,
            ScanState state) {
        if (LogLineCap.isCut(line)) {
            state.cutLines++;
        }
        String stripped = LogLineCap.cap(line).stripTrailing();
        StartupWarnings.countLine(stripped, state.startupWarnCounts);
        ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
        if (ts != null && CollectSupport.epochSeconds(ts) < cutoff) {
            return;
        }

        // Known issues (list.log.known_issues) read every line in the window, like the live tail does.
        if (ts != null) {
            state.knownTs = ts;
        }
        if (state.knownLive) {
            state.knownRows.add(state.knownScan.line(stripped), isoOrNull(state.knownTs));
        }

        boolean inBootWindow = !state.bootComplete;
        if (inBootWindow) {
            state.bootLines.add(stripped);
        }

        state.modLogAnalyzer.processLine(stripped, inBootWindow);
        // No client-class reader here: the line classifier leaves each such line to the known issues and never answers with that class.
        accumulateFml(stripped, state);

        if (ts != null && CollectSupport.epochSeconds(ts) >= cutoff) {
            mc.addProperty("log_had_activity_in_window", true);
        }
        if (ts != null && (state.maxTs == null || ts.isAfter(state.maxTs))) {
            state.maxTs = ts;
            state.maxLine = stripped;
            state.maxFile = rel;
            state.maxLineNo = lineNo;
        }

        if (StartupProfileScanner.isDoneBootLine(stripped)) {
            state.bootComplete = true;
            state.modLogAnalyzer.setBootComplete(true);
            if (ts != null && (state.serverStarted == null || ts.isAfter(state.serverStarted))) {
                state.serverStarted = ts;
                state.playerRawEvents.add(PlayerLineEvents.fromLine(stripped, ts));
            }
            // Every finished boot in the window is a start. Files are read newest first, so the
            // "current session" check above must not decide which boots get an event.
            if (ts != null) {
                JsonObject ev = new JsonObject();
                ev.addProperty("time", CollectSupport.iso(ts));
                ev.addProperty("type", "server_start");
                ev.addProperty("source", "log");
                ev.addProperty("detail", "Server started");
                ev.addProperty("importance", 8);
                CollectSupport.appendEvent(staging, ev);
            }
        }
        if (ts != null && stripped.contains("ModLauncher running: args")) {
            state.launchTimes.add(CollectSupport.iso(ts));
        }

        if (stripped.contains("Stopping server")) {
            mc.addProperty("clean_shutdown_seen", true);
            if (ts != null) {
                state.playerRawEvents.add(PlayerLineEvents.fromLine(stripped, ts));
                JsonObject ev = new JsonObject();
                ev.addProperty("time", CollectSupport.iso(ts));
                ev.addProperty("type", "clean_stop");
                ev.addProperty("source", "log");
                ev.addProperty("detail", "Stopping server");
                ev.addProperty("importance", 8);
                JsonArray evArr = new JsonArray();
                evArr.add(CollectSupport.evidence(rel, lineNo, stripped, CollectSupport.iso(ts)));
                ev.add("evidence", evArr);
                CollectSupport.appendEvent(staging, ev);
            }
        }

        if (state.oom.takes(stripped)) {
            mc.addProperty("oom_in_logs", true);
            state.oomTimes.add(isoOrNull(state.knownTs));
            if (ts != null) {
                state.oomEvidence.add(CollectSupport.evidence(rel, lineNo, stripped, CollectSupport.iso(ts)));
                JsonObject ev = new JsonObject();
                ev.addProperty("time", CollectSupport.iso(ts));
                ev.addProperty("type", "oom");
                ev.addProperty("source", "log");
                ev.addProperty("detail", stripped.length() > 200 ? stripped.substring(0, 200) : stripped);
                ev.addProperty("importance", 10);
                JsonArray evArr = new JsonArray();
                evArr.add(CollectSupport.evidence(rel, lineNo, stripped, CollectSupport.iso(ts)));
                ev.add("evidence", evArr);
                CollectSupport.appendEvent(staging, ev);
            }
        }

        if (LogPatterns.ERROR_LINE.matcher(stripped).find()) {
            boolean ignored = false;
            for (Pattern p : state.errorIgnore) {
                if (p.matcher(stripped).find()) {
                    ignored = true;
                    break;
                }
            }
            if (!ignored) {
                if (stripped.toUpperCase(Locale.ROOT).contains("[FATAL]")) {
                    state.fatalCount++;
                } else {
                    state.errorCount++;
                }
                state.errorSigs.merge(CollectSupport.normalizeErrorMessage(stripped), 1, Integer::sum);
            }
        }

        LogLagLines lagLines = LogLagLines.active();
        boolean cantKeepUp = lagLines.matchesCantKeepUp(stripped);
        // LL5 Seam 4: only a WARN "Can't keep up" line counts toward cant_keep_up_*. A watchdog or TabTPS line from
        // the scan items stays as lag evidence; a line only a both item matches (a chat quote) is neither.
        // Gap 15: a line that says 5 minutes or more behind is a frozen machine, so it is not lag at all here.
        long lagMs = LogPatterns.tickLagMs(stripped);
        if (lagMs < LogPatterns.HUGE_STALL_MS
                && countsAsLag(stripped) && (cantKeepUp || !lagLines.countedByTail(stripped))) {
            int msBehind = (int) lagMs;
            String lagKey = (ts != null ? CollectSupport.iso(ts) : stripped.substring(0, Math.min(40, stripped.length())))
                    + "|" + msBehind + "|" + stripped.hashCode();
            if (cantKeepUp) {
                state.tickLagSeen.add(lagKey);
            }
            if (state.tickLagKeys.add(lagKey)) {
                if (msBehind > 0) {
                    state.worstTickMs = Math.max(state.worstTickMs, msBehind);
                }
                if (state.tickLagEvidence.size() < 5) {
                    state.tickLagEvidence.add(CollectSupport.evidence(rel, lineNo, stripped,
                            ts != null ? CollectSupport.iso(ts) : null));
                }
            }
        }

        if (state.pregenFile) {
            PregenParser.line(stripped, lineNo, rel, null, state.chunkyState, state.dhState);
        }

        if (LogPatterns.SQUAREMAP_RUNTIME.matcher(stripped).find()
                && !stripped.toLowerCase(Locale.ROOT).contains("moddiscoverer")
                && !stripped.contains(" SCAN")) {
            state.mapRenderActive = true;
            state.mapRenderSource = "squaremap";
            state.mapRenderLastLine = stripped.length() > 300 ? stripped.substring(0, 300) : stripped;
        } else if (LogPatterns.BLUEMAP_RUNTIME.matcher(stripped).find()
                && !stripped.toLowerCase(Locale.ROOT).contains("moddiscoverer")
                && !stripped.contains(" SCAN")) {
            state.mapRenderActive = true;
            state.mapRenderSource = "bluemap";
            state.mapRenderLastLine = stripped.length() > 300 ? stripped.substring(0, 300) : stripped;
        }

        if (ts != null) {
            PlayerTracker.PlayerRawEvent pev = PlayerLineEvents.fromLine(stripped, ts);
            if (pev != null && "join".equals(pev.action())) {
                state.playerRawEvents.add(pev);
            } else if (pev != null && "leave".equals(pev.action())) {
                recordLeave(staging, state, ts, pev, rel, lineNo, stripped);
            }
        }
    }

    static final int STORM_LEAVES = 5;
    static final long STORM_WINDOW_SECONDS = 60;

    /** One leave line, kept sorted by time so a storm window is found without re-sorting. */
    private record Leave(long epoch, String iso, String rel, int lineNo, String line) {
    }

    private static void recordLeave(
            JsonObject staging,
            ScanState state,
            ZonedDateTime ts,
            PlayerTracker.PlayerRawEvent leaveEvent,
            String rel,
            int lineNo,
            String stripped) {
        state.playerRawEvents.add(leaveEvent);
        long epoch = (long) CollectSupport.epochSeconds(ts);
        if (state.disconnectStormEmitted) {
            // One storm per scan. Once it is out, no leave is kept, so a very large log holds nothing here.
            return;
        }
        List<Leave> leaves = state.recentLeaves;
        Leave added = new Leave(epoch, CollectSupport.iso(ts), rel, lineNo, stripped);
        int at = Collections.binarySearch(leaves, added, Comparator.comparingLong(Leave::epoch));
        int idx = at >= 0 ? at + 1 : -at - 1;
        leaves.add(idx, added);
        {
            // Only the windows that contain the new leave can be new.
            int from = Math.max(0, idx - STORM_LEAVES + 1);
            int first = -1;
            for (int s = from; s <= idx && s + STORM_LEAVES - 1 < leaves.size(); s++) {
                if (leaves.get(s + STORM_LEAVES - 1).epoch() - leaves.get(s).epoch() <= STORM_WINDOW_SECONDS) {
                    first = s;
                    break;
                }
            }
            if (first < 0) {
                return;
            }
            state.disconnectStormEmitted = true;
            List<Leave> win = leaves.subList(first, first + STORM_LEAVES);
            JsonObject ev = new JsonObject();
            ev.addProperty("time", win.get(win.size() - 1).iso());
            ev.addProperty("type", "disconnect_storm");
            ev.addProperty("source", "log");
            ev.addProperty("detail", STORM_LEAVES + " disconnects in " + STORM_WINDOW_SECONDS + "s");
            ev.addProperty("importance", 7);
            JsonArray evArr = new JsonArray();
            for (Leave l : win) {
                evArr.add(CollectSupport.evidence(l.rel(), l.lineNo(), l.line(), l.iso()));
            }
            ev.add("evidence", evArr);
            CollectSupport.appendEvent(staging, ev);
            leaves.clear();
        }
    }

    private static void accumulateFml(String stripped, ScanState state) {
        String s = stripped.strip();
        if (LogPatterns.FML_ISSUE_HEADER.matcher(s).matches()
                || s.startsWith("-- Mod loading issue")) {
            state.fmlAccumulating = true;
            if (state.fmlBlockBuf.length() > 0) {
                state.fmlBlockBuf.append('\n');
            }
            state.fmlBlockBuf.append(stripped).append('\n');
            return;
        }
        if (state.fmlAccumulating) {
            state.fmlBlockBuf.append(stripped).append('\n');
            if (s.startsWith("-- ") && s.endsWith(" --") && !s.contains("Mod loading issue")) {
                state.fmlAccumulating = false;
            } else if (s.isEmpty() && state.fmlBlockBuf.toString().contains("Failure message:")) {
                // keep accumulating through blank lines inside a block
            }
        }
    }

    private static String isoOrNull(ZonedDateTime t) {
        return t == null ? null : CollectSupport.iso(t);
    }

    private static final class ScanState {
        final ZonedDateTime now;
        final List<JsonObject> knownFails = new ArrayList<>();
        final LogKnownIssues.Rows knownRows = new LogKnownIssues.Rows(knownFails, new HashSet<>());
        LogKnownIssues.Scan knownScan;
        ZonedDateTime knownTs;
        boolean knownLive;
        final PlayerTracker players;
        final List<PlayerTracker.PlayerRawEvent> playerRawEvents = new ArrayList<>();
        final List<Pattern> errorIgnore;
        final List<JsonObject> tickLagEvidence = new ArrayList<>();
        /** The "Can't keep up" lines only: the cant_keep_up_* counts (LL5 Seam 4). */
        final Set<String> tickLagSeen = new HashSet<>();
        /** Every lag line kept as evidence, so a repeated line is kept once. */
        final Set<String> tickLagKeys = new HashSet<>();
        int cutLines;
        final List<JsonObject> oomEvidence = new ArrayList<>();
        /** The time of the record of every out of memory line. A stack line has no time of its own. */
        final List<String> oomTimes = new ArrayList<>();
        OomLines oom = new OomLines();
        final Map<String, Integer> errorSigs = new HashMap<>();
        ZonedDateTime maxTs;
        String maxLine = "";
        String maxFile = "";
        int maxLineNo;
        final PregenLogSupport.DhState dhState = new PregenLogSupport.DhState();
        boolean pregenFile;
        final ChunkyLogSupport.ChunkyState chunkyState = new ChunkyLogSupport.ChunkyState();
        int worstTickMs;
        ZonedDateTime serverStarted;
        int errorCount;
        int fatalCount;
        final Map<String, Integer> startupWarnCounts = StartupWarnings.newCounter();
        final ModLogAnalyzer modLogAnalyzer;
        /** The installed mod ids for this scan (lower case); empty when neither jars nor a log list name any. */
        final Set<String> installedIds;
        boolean bootComplete;
        final java.util.Set<String> launchTimes = new java.util.TreeSet<>();
        final List<String> bootLines = new ArrayList<>();
        boolean mapRenderActive;
        String mapRenderSource;
        String mapRenderLastLine;
        final StringBuilder fmlBlockBuf = new StringBuilder();
        boolean fmlAccumulating;
        final List<Leave> recentLeaves = new ArrayList<>();
        boolean disconnectStormEmitted;

        ScanState(ZonedDateTime now, List<Pattern> errorIgnore, Set<String> installedIds) {
            this.now = now;
            this.installedIds = installedIds;
            this.knownScan = LogKnownIssues.active().newScan(installedIds);
            this.modLogAnalyzer = new ModLogAnalyzer(installedIds);
            this.players = new PlayerTracker(now);
            this.errorIgnore = errorIgnore;
            this.bootComplete = false;
            this.mapRenderActive = false;
            this.mapRenderSource = null;
            this.mapRenderLastLine = null;
            this.fmlAccumulating = false;
            this.disconnectStormEmitted = false;
        }
    }

    /** The log-list answer for one latest.log, kept while its size and time stay the same and the book is the same. */
    private record LogListEntry(String stamp, LogModList lists, Set<String> ids) {
    }

    private static final Map<String, LogListEntry> LOG_LIST_CACHE = Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LogListEntry> eldest) {
                    return size() > 16;
                }
            });

    /** Lines read from the head of latest.log when looking for the mod list it prints at boot. */
    private static final int MOD_LIST_HEAD_LINES = 20_000;

    /**
     * The installed mod ids for one scan, lower case. The jars in mods/ are the source when there are any
     * ({@link InstalledModIds}, cached per server folder). A server with no jar folder falls back to the mod list
     * the log prints at boot ({@link LogModList}). Neither gives an empty set.
     *
     * <p>The two sources differ on purpose: jar ids leave out jar-in-jar children, while the log list includes them
     * (Fabric prints them under their parent). That is fine: the children are libraries the loader really loaded, and
     * a bundled id is named only when it is the one installed match; ids in {@code list.mods.library} or {@code list.mods.server_library} never are. Only
     * the last boot's list counts (see {@link LogModList}).
     */
    public static Set<String> installedIds(String serverDir) {
        return installedIds(serverDir, MOD_LIST_HEAD_LINES);
    }

    /** Which ids are on the server: the jars and the mods inside them, else the mod list of the log. */
    public static dev.mcstatus.watchtower.core.collect.mods.KnownModIds knownMods(String serverDir) {
        if (serverDir != null && !InstalledModIds.forServer(serverDir).isEmpty()) {
            return InstalledModIds.knownForServer(serverDir);
        }
        return dev.mcstatus.watchtower.core.collect.mods.KnownModIds.of(installedIds(serverDir));
    }

    /** Same as {@link #installedIds(String)} with a smaller read cap (tests). */
    static Set<String> installedIds(String serverDir, int maxLines) {
        Set<String> out = new java.util.LinkedHashSet<>();
        if (serverDir == null || serverDir.isBlank()) {
            return out;
        }
        for (String id : InstalledModIds.forServer(serverDir)) {
            out.add(id.toLowerCase(java.util.Locale.ROOT));
        }
        if (!out.isEmpty()) {
            return out;
        }
        Path latest = Path.of(serverDir, "logs", "latest.log");
        if (!Files.isRegularFile(latest)) {
            return out;
        }
        LogModList lists = LogModList.active();
        String key = latest.toAbsolutePath().normalize() + "|" + maxLines;
        String stamp;
        try {
            stamp = Files.size(latest) + "|" + Files.getLastModifiedTime(latest).toMillis();
        } catch (IOException | RuntimeException e) {
            stamp = null;
        }
        if (stamp != null) {
            LogListEntry hit = LOG_LIST_CACHE.get(key);
            if (hit != null && hit.stamp().equals(stamp) && hit.lists() == lists) {
                out.addAll(hit.ids());
                return out;
            }
        }
        List<String> head = new ArrayList<>();
        boolean cutHead = false;
        try (LogReader r = LogReader.open(latest)) {
            String line;
            while (head.size() < maxLines && (line = r.readLine(2000, 16_000_000L)) != null) {
                head.add(line);
            }
            cutHead = head.size() >= maxLines && r.readLine(2000, 16_000_000L) != null;
        } catch (IOException | RuntimeException e) {
            return out;
        }
        Set<String> found = new java.util.LinkedHashSet<>(lists.installed(head, cutHead));
        if (stamp != null) {
            LOG_LIST_CACHE.put(key, new LogListEntry(stamp, lists, Set.copyOf(found)));
        }
        out.addAll(found);
        return out;
    }
}
