package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.util.LogReader;
import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.collect.LogLagLines;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.LogLineCap;
import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.PlayerEndReason;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.collect.log.JoinRejectionSignatures;
import dev.mcstatus.watchtower.core.collect.SilentFailSignatures;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Unified incremental tail scan of {@code logs/latest.log} for activity ledger,
 * mod log errors, KubeJS failures, and background job signals.
 */
public final class OpsLogTailScanner {

    public static final int MAX_LEDGER_EVENTS = 1500;
    public static final int DEFAULT_TAIL_LINES = 200;
    public static final int MAX_BYTES_PER_SCAN = 4 * 1024 * 1024;

    public record ScanResult(
            Instant scannedAt,
            int newActivityCount,
            List<JsonObject> activityEvents,
            JsonArray modLogErrors,
            List<JsonObject> kubejsFailures,
            List<JsonObject> silentFails,
            List<JsonObject> joinRejections,
            List<JsonObject> backgroundJobs,
            JsonObject updatedOffset,
            JsonObject context,
            boolean hadNewData,
            java.util.Set<String> installed
    ) {
        /** Without the server's installed mod ids: a mod-log row is never called optional for its namespace. */
        public ScanResult(Instant scannedAt, int newActivityCount, List<JsonObject> activityEvents, JsonArray modLogErrors,
                          List<JsonObject> kubejsFailures, List<JsonObject> silentFails, List<JsonObject> joinRejections,
                          List<JsonObject> backgroundJobs, JsonObject updatedOffset, JsonObject context,
                          boolean hadNewData) {
            this(scannedAt, newActivityCount, activityEvents, modLogErrors, kubejsFailures, silentFails, joinRejections,
                    backgroundJobs, updatedOffset, context, hadNewData, null);
        }
    }

    private OpsLogTailScanner() {
    }

    public static ScanResult scanIncremental(String serverDir, Path statePath, int tickLagThrottleMs)
            throws IOException {
        return scanIncremental(serverDir, statePath, tickLagThrottleMs, 0);
    }

    /**
     * Incremental tail scan. When {@code deferGapBytes} &gt; 0 and unread bytes exceed it,
     * returns a tail-only scan and leaves the cursor for {@link ActivityGapBackfill}.
     */
    public static ScanResult scanIncremental(
            String serverDir,
            Path statePath,
            int tickLagThrottleMs,
            long deferGapBytes
    ) throws IOException {
        return scanIncremental(serverDir, statePath, tickLagThrottleMs, deferGapBytes, Instant.now());
    }

    /** Same as above with the poll time given, so the age of an open known-issue window can be tested. */
    public static ScanResult scanIncremental(
            String serverDir,
            Path statePath,
            int tickLagThrottleMs,
            long deferGapBytes,
            Instant clock
    ) throws IOException {
        Path logPath = Path.of(serverDir, "logs", "latest.log");
        if (!Files.isRegularFile(logPath)) {
            // The log is gone, so a frame can no longer arrive: an open window closes on age like a quiet log.
            return closeStaleWindows(StateManager.getOpsLogOffset(statePath), statePath, tickLagThrottleMs, clock, serverDir);
        }

        JsonObject priorOffset = StateManager.getOpsLogOffset(statePath);
        long fileSize = Files.size(logPath);
        long startOffset = resolveStartOffset(logPath, priorOffset, fileSize);
        if (fileSize <= startOffset) {
            return closeStaleWindows(priorOffset, statePath, tickLagThrottleMs, clock, serverDir);
        }

        long unread = fileSize - startOffset;
        if (deferGapBytes > 0 && unread > deferGapBytes) {
            ScanResult tail = scanTail(serverDir, DEFAULT_TAIL_LINES, tickLagThrottleMs);
            return new ScanResult(
                    tail.scannedAt(),
                    tail.newActivityCount(),
                    tail.activityEvents(),
                    tail.modLogErrors(),
                    tail.kubejsFailures(),
                    tail.silentFails(),
                    tail.joinRejections(),
                    tail.backgroundJobs(),
                    priorOffset,
                    tail.context(),
                    tail.hadNewData(),
                    tail.installed()
            );
        }

        long bytesToRead = Math.min(unread, MAX_BYTES_PER_SCAN);
        Chunk read = readCompleteLines(logPath, startOffset, bytesToRead, fileSize);
        long newOffset = startOffset + read.consumed();
        boolean truncated = bytesToRead < fileSize - startOffset;

        List<String> lines = read.text().lines().toList();

        long now = clock.getEpochSecond();
        long lastTickLagAt = StateManager.getLastTickLagEventAt(statePath);
        ParseState state = new ParseState(tickLagThrottleMs, lastTickLagAt, now, LogScanner.installedIds(serverDir));
        state.modLogAnalyzer.knownMods(LogScanner.knownMods(serverDir));
        resumeKnownWindows(state, priorOffset, startOffset > 0);
        for (String line : lines) {
            processLine(line, state);
        }
        boolean readFromStart = startOffset == 0;

        JsonObject updatedOffset = new JsonObject();
        updatedOffset.addProperty("file", logPath.toString());
        updatedOffset.addProperty("byte_offset", newOffset);
        updatedOffset.addProperty("size", fileSize);
        keepKnownWindows(state, updatedOffset, now);
        if (truncated) {
            updatedOffset.addProperty("truncated", true);
        }
        StateManager.batch(statePath, edit -> {
            edit.updateOpsLogOffset(updatedOffset);
            if (state.lastTickLagAt > lastTickLagAt) {
                edit.setLastTickLagEventAt(state.lastTickLagAt);
            }
        });

        state.modLogAnalyzer.finish();
        boolean hadNewData = !state.events.isEmpty()
                || state.modLogAnalyzer.toJsonArray().size() > 0
                || !state.kubejsFailures.isEmpty()
                || !state.silentRows().isEmpty()
                || !state.joinRejections.isEmpty()
                || !state.backgroundJobs.isEmpty();
        return new ScanResult(
                clock,
                state.events.size(),
                state.events,
                state.modLogAnalyzer.toJsonArray(),
                List.copyOf(state.kubejsFailures),
                state.silentRows(),
                List.copyOf(state.joinRejections),
                List.copyOf(state.backgroundJobs),
                updatedOffset,
                withFromStart(state.buildContext(), readFromStart),
                hadNewData,
                state.installed
        );
    }

    /** Marks a scan that read latest.log from its first byte: a new server start (or a log that shrank). */
    public static final String LOG_FROM_START = "log_from_start";

    private static JsonObject withFromStart(JsonObject ctx, boolean fromStart) {
        if (fromStart) {
            ctx.addProperty(LOG_FROM_START, true);
        }
        return ctx;
    }

    public static ScanResult scanTail(String serverDir, int maxLines, int tickLagThrottleMs) throws IOException {
        return scanTail(serverDir, maxLines, tickLagThrottleMs, Instant.now());
    }

    public static ScanResult scanTail(
            String serverDir, int maxLines, int tickLagThrottleMs, Instant clock) throws IOException {
        Path logPath = Path.of(serverDir, "logs", "latest.log");
        if (!Files.isRegularFile(logPath)) {
            return emptyResult(new JsonObject());
        }

        List<String> allLines = LogReader.readAllLines(logPath, null);
        int start = Math.max(0, allLines.size() - maxLines);
        List<String> lines = allLines.subList(start, allLines.size());

        long now = clock.getEpochSecond();
        ParseState state = new ParseState(tickLagThrottleMs, 0, now, LogScanner.installedIds(serverDir));
        state.modLogAnalyzer.knownMods(LogScanner.knownMods(serverDir));
        if (start > 0) {
            state.knownScan.startInside();
        }
        for (String line : lines) {
            processLine(line, state);
        }
        addKnownIssues(state.knownScan.finish(), state);
        state.modLogAnalyzer.finish();
        boolean hadNewData = !state.events.isEmpty()
                || state.modLogAnalyzer.toJsonArray().size() > 0
                || !state.kubejsFailures.isEmpty()
                || !state.silentRows().isEmpty()
                || !state.joinRejections.isEmpty()
                || !state.backgroundJobs.isEmpty();
        return new ScanResult(
                clock,
                state.events.size(),
                state.events,
                state.modLogAnalyzer.toJsonArray(),
                List.copyOf(state.kubejsFailures),
                state.silentRows(),
                List.copyOf(state.joinRejections),
                List.copyOf(state.backgroundJobs),
                new JsonObject(),
                state.buildContext(),
                hadNewData,
                state.installed
        );
    }

    private static final String KNOWN_PENDING = "known_pending";
    private static final String KNOWN_LAST_TS = "known_last_ts";
    private static final String KNOWN_PENDING_AT = "known_pending_at";
    private static final String KNOWN_RECORD = "known_record";
    private static final String SILENT_OPEN = "silent_open";
    private static final String SILENT_OPEN_TS = "silent_open_ts";
    /** A window with no new log lines for this long is closed and its row is raised without a frame. */
    private static final long KNOWN_PENDING_MAX_AGE_SECONDS = 120;

    /**
     * Nothing new in the log. A known-issue window that has waited past {@link #KNOWN_PENDING_MAX_AGE_SECONDS}
     * is closed here and its row is raised, so a quiet server does not hold a row for hours.
     */
    private static ScanResult closeStaleWindows(
            JsonObject priorOffset, Path statePath, int tickLagThrottleMs, Instant clock, String serverDir)
            throws IOException {
        if (!waits(priorOffset)) {
            return emptyResult(priorOffset);
        }
        long since = priorOffset.has(KNOWN_PENDING_AT) && priorOffset.get(KNOWN_PENDING_AT).isJsonPrimitive()
                ? priorOffset.get(KNOWN_PENDING_AT).getAsLong() : 0L;
        if (clock.getEpochSecond() - since < KNOWN_PENDING_MAX_AGE_SECONDS) {
            return emptyResult(priorOffset);
        }
        ParseState state = new ParseState(tickLagThrottleMs, 0, clock.getEpochSecond(), LogScanner.installedIds(serverDir));
        resumeKnownWindows(state, priorOffset, true);
        addKnownIssues(state.knownScan.closeWindows(), state);
        JsonObject cleared = priorOffset.deepCopy();
        cleared.remove(KNOWN_PENDING);
        JsonObject boot = state.knownScan.pendingState();
        if (boot.size() > 0) {
            cleared.add(KNOWN_PENDING, boot);
        }
        cleared.remove(KNOWN_LAST_TS);
        cleared.remove(KNOWN_PENDING_AT);
        StateManager.updateOpsLogOffset(statePath, cleared);
        return new ScanResult(
                clock, 0, List.of(), new JsonArray(), List.of(), state.silentRows(), List.of(), List.of(),
                cleared, state.buildContext(), !state.silentRows().isEmpty(), state.installed);
    }

    /** True when a window or a record is open. What waits for the end of the boot or the server alone has no age. */
    private static boolean waits(JsonObject offset) {
        if (!offset.has(KNOWN_PENDING)) {
            return false;
        }
        return !offset.get(KNOWN_PENDING).isJsonObject() || offset.getAsJsonObject(KNOWN_PENDING).keySet().stream()
                .anyMatch(k -> !k.equals("boot") && !k.equals("stop_rows"));
    }

    /** Copies the open windows from the offset before into the offset about to be written. */
    private static void carryKnownWindows(JsonObject from, JsonObject to) {
        for (String key : new String[] {KNOWN_PENDING, KNOWN_LAST_TS, KNOWN_PENDING_AT}) {
            if (from.has(key)) {
                to.add(key, from.get(key).deepCopy());
            }
        }
    }

    /**
     * Carries the known-issue windows that were still open at the end of the last poll into this one, so a
     * message at the end of one poll still finds its frame at the start of the next. When the log was rotated
     * ({@code sameFile} false) the old windows close here, because their frames can no longer arrive.
     */
    private static void resumeKnownWindows(ParseState state, JsonObject priorOffset, boolean sameFile) {
        resumeKnownPending(state, priorOffset, sameFile);
        if (!sameFile) {
            return;
        }
        if (priorOffset.has(KNOWN_RECORD) && priorOffset.get(KNOWN_RECORD).isJsonPrimitive()) {
            state.knownScan.resumeRecord(priorOffset.get(KNOWN_RECORD).getAsString());
        }
        ZonedDateTime open = priorOffset.has(SILENT_OPEN_TS) && priorOffset.get(SILENT_OPEN_TS).isJsonPrimitive()
                ? CollectSupport.parseTime(priorOffset.get(SILENT_OPEN_TS).getAsString()) : null;
        if (open != null && priorOffset.has(SILENT_OPEN) && priorOffset.get(SILENT_OPEN).isJsonPrimitive()) {
            state.silentOpen = priorOffset.get(SILENT_OPEN).getAsString();
            state.silentOpenTs = open;
        }
    }

    private static void resumeKnownPending(ParseState state, JsonObject priorOffset, boolean sameFile) {
        if (!priorOffset.has(KNOWN_PENDING) || !priorOffset.get(KNOWN_PENDING).isJsonObject()) {
            return;
        }
        state.knownScan = LogKnownIssues.resume(LogKnownIssues.active(), priorOffset.getAsJsonObject(KNOWN_PENDING),
                state.installed);
        ZonedDateTime carried = priorOffset.has(KNOWN_LAST_TS) && priorOffset.get(KNOWN_LAST_TS).isJsonPrimitive()
                ? CollectSupport.parseTime(priorOffset.get(KNOWN_LAST_TS).getAsString()) : null;
        if (carried != null) {
            state.lastTs = carried;
        }
        if (!sameFile) {
            addKnownIssues(state.knownScan.finish(), state);
            state.knownScan = LogKnownIssues.active().newScan(state.installed);
            state.lastTs = null;
        }
    }

    /** Stores the windows still open at the end of this poll next to the offset. */
    private static void keepKnownWindows(ParseState state, JsonObject offset, long nowEpoch) {
        keepRecord(state, offset);
        JsonObject pending = state.knownScan.pendingState();
        if (pending.size() == 0) {
            return;
        }
        offset.add(KNOWN_PENDING, pending);
        offset.addProperty(KNOWN_PENDING_AT, nowEpoch);
        if (state.lastTs != null) {
            offset.addProperty(KNOWN_LAST_TS, CollectSupport.iso(state.lastTs));
        }
    }

    /** Keeps which kind of record the chunk ended in, so the next poll reads the rest of that record the same way. */
    private static void keepRecord(ParseState state, JsonObject offset) {
        String record = state.knownScan.recordState();
        if (record != null) {
            offset.addProperty(KNOWN_RECORD, record);
        }
        if (state.silentOpen != null && state.silentOpenTs != null) {
            offset.addProperty(SILENT_OPEN, state.silentOpen);
            offset.addProperty(SILENT_OPEN_TS, CollectSupport.iso(state.silentOpenTs));
        }
    }

    /** Unread bytes in {@code latest.log} from the persisted cursor (0 when caught up). */
    public static long gapBytes(Path logPath, JsonObject priorOffset) throws IOException {
        if (!Files.isRegularFile(logPath)) {
            return 0;
        }
        long fileSize = Files.size(logPath);
        return Math.max(0, fileSize - resolveStartOffset(logPath, priorOffset, fileSize));
    }

    /**
     * Activity-only backfill chunk — advances {@code ops_log_offset} when complete.
     */
    public record BackfillChunkResult(
            Instant scannedAt,
            int newActivityCount,
            List<JsonObject> activityEvents,
            JsonObject updatedOffset,
            long fileSize,
            boolean complete
    ) {
    }

    public static BackfillChunkResult scanBackfillChunk(
            String serverDir,
            Path statePath,
            long startOffset,
            long maxBytes,
            int tickLagThrottleMs
    ) throws IOException {
        Path logPath = Path.of(serverDir, "logs", "latest.log");
        if (!Files.isRegularFile(logPath)) {
            JsonObject offset = StateManager.getOpsLogOffset(statePath);
            return new BackfillChunkResult(Instant.now(), 0, List.of(), offset, 0, true);
        }

        long fileSize = Files.size(logPath);
        long safeStart = Math.min(Math.max(0, startOffset), fileSize);
        if (safeStart >= fileSize) {
            JsonObject offset = new JsonObject();
            offset.addProperty("file", logPath.toString());
            offset.addProperty("byte_offset", fileSize);
            offset.addProperty("size", fileSize);
            carryKnownWindows(StateManager.getOpsLogOffset(statePath), offset);
            StateManager.updateOpsLogOffset(statePath, offset);
            return new BackfillChunkResult(Instant.now(), 0, List.of(), offset, fileSize, true);
        }

        long bytesToRead = Math.min(fileSize - safeStart, maxBytes);
        Chunk read = readCompleteLines(logPath, safeStart, bytesToRead, fileSize);
        long newOffset = safeStart + read.consumed();
        boolean complete = safeStart + bytesToRead >= fileSize;

        List<String> lines = read.text().lines().toList();

        long now = Instant.now().getEpochSecond();
        long lastTickLagAt = StateManager.getLastTickLagEventAt(statePath);
        ParseState state = new ParseState(tickLagThrottleMs, lastTickLagAt, now);
        for (String line : lines) {
            processLine(line, state);
        }
        JsonObject updatedOffset = new JsonObject();
        updatedOffset.addProperty("file", logPath.toString());
        updatedOffset.addProperty("byte_offset", newOffset);
        updatedOffset.addProperty("size", fileSize);
        updatedOffset.addProperty("backfill", true);
        keepRecord(state, updatedOffset);
        carryKnownWindows(StateManager.getOpsLogOffset(statePath), updatedOffset);
        if (!complete) {
            updatedOffset.addProperty("truncated", true);
        }
        StateManager.batch(statePath, edit -> {
            if (state.lastTickLagAt > lastTickLagAt) {
                edit.setLastTickLagEventAt(state.lastTickLagAt);
            }
            edit.updateOpsLogOffset(updatedOffset);
        });

        return new BackfillChunkResult(
                Instant.now(),
                state.events.size(),
                state.events,
                updatedOffset,
                fileSize,
                complete
        );
    }

    /** Index after the last newline in {@code buf[0..len)}, or 0 when there is none. */
    static int lastCompleteLineEnd(byte[] buf, int len) {
        for (int i = Math.min(len, buf.length) - 1; i >= 0; i--) {
            if (buf[i] == (byte) 0x0A) {
                return i + 1;
            }
        }
        return 0;
    }

    static long resolveStartOffset(Path logPath, JsonObject priorOffset, long fileSize) {
        if (!priorOffset.has("file") || !logPath.toString().equals(priorOffset.get("file").getAsString())) {
            return 0;
        }
        long priorSize = priorOffset.has("size") ? priorOffset.get("size").getAsLong() : 0;
        if (fileSize < priorSize) {
            return 0;
        }
        return priorOffset.has("byte_offset") ? priorOffset.get("byte_offset").getAsLong() : 0;
    }

    private record Chunk(String text, long consumed) {
    }

    /**
     * Reads up to {@code bytesToRead} bytes and keeps only whole lines. A half-written last line is left for
     * the next scan. A chunk that holds no newline and stops short of end of file is consumed whole, so one
     * huge line cannot stall the cursor.
     */
    private static Chunk readCompleteLines(Path logPath, long startOffset, long bytesToRead, long fileSize)
            throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(logPath.toFile(), "r")) {
            raf.seek(startOffset);
            byte[] buf = new byte[(int) bytesToRead];
            int read = raf.read(buf);
            if (read <= 0) {
                return new Chunk("", 0);
            }
            int end = lastCompleteLineEnd(buf, read);
            if (end == 0 && startOffset + read < fileSize) {
                end = read;
            }
            return new Chunk(new String(buf, 0, end, StandardCharsets.UTF_8), end);
        }
    }

    private static ScanResult emptyResult(JsonObject offset) {
        return new ScanResult(
                Instant.now(), 0, List.of(), new JsonArray(), List.of(), List.of(), List.of(), List.of(),
                offset, new JsonObject(), false);
    }

    /** True when the live tail counts this line as lag (the shared list, {@link LogLagLines}). */
    public static boolean countsAsLag(String strippedLine) {
        return LogLagLines.active().countedByTail(strippedLine);
    }

    static void processLine(String line, ParseState state) {
        String stripped = LogLineCap.cap(line).stripTrailing();
        ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
        if (ts != null) {
            state.lastTs = ts;
        }
        addKnownIssues(state.knownScan.line(stripped), state);
        if (ts == null) {
            // A stack frame or wrapped line starts nothing, but it can name the mod of a client-class line before it.
            state.modLogAnalyzer.continuationLine(stripped);
            continueSilentFail(stripped, state);
            return;
        }
        state.silentOpen = null;
        boolean known = LogKnownIssues.active().takesLine(stripped);

        state.modLogAnalyzer.processLine(stripped, state.modLogAnalyzer.isBootWindowActive(), ts.toEpochSecond());
        if (!known) {
            detectKubejsFailure(stripped, ts, state);
            detectSilentFail(stripped, ts, state);
        }
        detectJoinRejection(stripped, ts, state);
        Matcher lostConn = LogPatterns.PLAYER_LOST_CONNECTION.matcher(stripped);
        if (lostConn.find()) {
            // The "lost connection" line comes before "left the game"; keep its reason for the leave line.
            state.lostReasons.put(lostConn.group(1).strip().toLowerCase(java.util.Locale.ROOT),
                    PlayerEndReason.classify(lostConn.group(2)));
        }

        Matcher jm = LogPatterns.PLAYER_JOIN.matcher(stripped);
        if (jm.find()) {
            addEvent(state, ts, "player_join", jm.group(1).strip());
            state.recentJoinsLeaves.add(eventCopy(ts, "player_join", jm.group(1).strip()));
            return;
        }
        jm = LogPatterns.PLAYER_JOIN_BRACKET.matcher(stripped);
        if (jm.find()) {
            addEvent(state, ts, "player_join", jm.group(1).strip());
            state.recentJoinsLeaves.add(eventCopy(ts, "player_join", jm.group(1).strip()));
            return;
        }
        jm = LogPatterns.PLAYER_JOIN_ENTITY.matcher(stripped);
        if (jm.find()) {
            addEvent(state, ts, "player_join", jm.group(1).strip());
            state.recentJoinsLeaves.add(eventCopy(ts, "player_join", jm.group(1).strip()));
            return;
        }

        Matcher lm = LogPatterns.PLAYER_LEAVE.matcher(stripped);
        if (lm.find()) {
            leaveEvent(state, ts, lm.group(1).strip());
            return;
        }
        lm = LogPatterns.PLAYER_LEAVE_BRACKET.matcher(stripped);
        if (lm.find()) {
            leaveEvent(state, ts, lm.group(1).strip());
            return;
        }

        Matcher cm = LogPatterns.COMMAND_ISSUED.matcher(stripped);
        if (cm.find()) {
            String cmd = cm.group(1).strip();
            String player = extractCommandPlayer(stripped);
            JsonObject ev = addEvent(state, ts, "command", cmd);
            if (player != null) {
                ev.addProperty("player", player);
            }
            state.recentCommands.add(commandCopy(ts, player, cmd));
            return;
        }
        cm = LogPatterns.CONSOLE_COMMAND.matcher(stripped);
        if (cm.find()) {
            String cmd = cm.group(1).strip();
            addEvent(state, ts, "command", cmd);
            state.recentCommands.add(commandCopy(ts, null, cmd));
            return;
        }

        // LL5 Seam 4: a tick-lag event is a WARN "Can't keep up" line of the server, never a chat line that quotes it.
        if (countsAsLag(stripped) && LogLagLines.active().matchesCantKeepUp(stripped)) {
            long lagMs = LogPatterns.tickLagMs(stripped);
            int msBehind = (int) Math.min(lagMs, Integer.MAX_VALUE);
            if (lagMs < LogPatterns.HUGE_STALL_MS && msBehind >= state.tickLagThrottleMs) {
                long epoch = (long) CollectSupport.epochSeconds(ts);
                if (epoch - state.lastTickLagAt >= 60) {
                    state.lastTickLagAt = epoch;
                    JsonObject ev = addEvent(state, ts, "tick_lag",
                            stripped.length() > 200 ? stripped.substring(0, 200) : stripped);
                    ev.addProperty("ms_behind", msBehind);
                }
            }
        }

        Matcher chunky = LogPatterns.CHUNKY_TASK.matcher(stripped);
        if (chunky.find() && stripped.contains("Server thread")) {
            addBackgroundJob(state, backgroundJob("chunky_pregen",
                    chunky.group(1) + " " + chunky.group(3) + "%"));
        }
        Matcher pregen = LogPatterns.PREGEN.matcher(stripped);
        if (pregen.find()) {
            addBackgroundJob(state, backgroundJob("dh_pregen",
                    pregen.group(2) + " chunks " + (pregen.group(4) != null ? pregen.group(4) + "%" : "")));
        }

        if (LogPatterns.BACKUP_JOB_START.matcher(stripped).find()) {
            String detail = jobDetailFromLine(stripped, 120);
            addBackgroundJob(state, backgroundJob("backup_job", detail));
            addEvent(state, ts, "backup_job", detail);
        } else if (LogPatterns.RESTART_SOON.matcher(stripped).find()
                || LogPatterns.RESTART_SCHEDULED.matcher(stripped).find()) {
            String detail = jobDetailFromLine(stripped, 120);
            addBackgroundJob(state, backgroundJob("restart_scheduled", detail));
            addEvent(state, ts, "restart_scheduled", detail);
        }

        if (state.logTail.size() < 20) {
            state.logTail.add(stripped.length() > 300 ? stripped.substring(0, 300) : stripped);
        } else {
            state.logTail.remove(0);
            state.logTail.add(stripped.length() > 300 ? stripped.substring(0, 300) : stripped);
        }
    }

    private static void detectKubejsFailure(String stripped, ZonedDateTime ts, ParseState state) {
        // Same rule as the silent-fail KubeJS rows: ERROR/FATAL from a KubeJS logger, or a summary with errors.
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(stripped);
        if (hit == null || !"kubejs".equals(hit.kind())) {
            return;
        }
        String sample = stripped.length() > 240 ? stripped.substring(0, 240) : stripped;
        String key = CollectSupport.iso(ts) + "|" + sample;
        if (!state.kubejsKeys.add(key)) {
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("time", CollectSupport.iso(ts));
        row.addProperty("mod_id", "kubejs");
        row.addProperty("sample_line", sample);
        if (stripped.toLowerCase(Locale.ROOT).contains("error")) {
            row.addProperty("severity", "warning");
        }
        state.kubejsFailures.add(row);
    }

    /** Known-issue hits (list.log.known_issues) become silent-failure rows of kind known.<id>. */
    private static void addKnownIssues(List<LogKnownIssues.Hit> hits, ParseState state) {
        state.knownRows.add(hits, state.lastTs == null ? null : CollectSupport.iso(state.lastTs));
    }

    private static void detectSilentFail(String stripped, ZonedDateTime ts, ParseState state) {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(stripped);
        if (hit == null) {
            return;
        }
        state.silentOpen = stripped;
        state.silentOpenTs = ts;
        addSilentFail(hit, ts, state);
    }

    /** A later line of the record that {@code silentOpen} starts: the game prints the exception below its message. */
    private static void continueSilentFail(String stripped, ParseState state) {
        if (state.silentOpen == null) {
            return;
        }
        if (LogKnownIssues.isRecordStart(stripped)) {
            state.silentOpen = null;
            return;
        }
        SilentFailSignatures.Hit hit = SilentFailSignatures.matchNext(state.silentOpen, stripped);
        if (hit != null) {
            addSilentFail(hit, state.silentOpenTs, state);
            state.silentOpen = null;
        }
    }

    private static String silentFailKey(SilentFailSignatures.Hit hit) {
        return hit.kind() + "|" + (hit.path() != null
                ? hit.path() + (hit.line() != null ? ":" + hit.line() : "")
                : Integer.toHexString(SilentFailSignatures.dedupeToken(hit.sampleLine()).hashCode()));
    }

    private static void addSilentFail(SilentFailSignatures.Hit hit, ZonedDateTime ts, ParseState state) {
        String dedupeKey = silentFailKey(hit);
        if (!state.silentFailKeys.add(dedupeKey)) {
            JsonObject have = state.silentFailRows.get(dedupeKey);
            if (have != null && !"info".equals(hit.severity()) && "info".equals(have.get("severity").getAsString())) {
                have.addProperty("severity", hit.severity());
                have.addProperty("sample_line", hit.sampleLine());
            }
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("kind", hit.kind());
        row.addProperty("severity", hit.severity());
        row.addProperty("title", hit.title());
        row.addProperty("time", CollectSupport.iso(ts));
        if (hit.path() != null) {
            row.addProperty("path", hit.path());
        }
        if (hit.line() != null) {
            row.addProperty("line", hit.line());
        }
        row.addProperty("sample_line", hit.sampleLine());
        state.silentFails.add(row);
        state.silentFailRows.put(dedupeKey, row);
    }

    private static void detectJoinRejection(String stripped, ZonedDateTime ts, ParseState state) {
        JoinRejectionSignatures.Hit hit = JoinRejectionSignatures.match(stripped);
        if (hit == null) {
            return;
        }
        String dedupeKey = hit.kind() + "|" + hit.player() + "|"
                + String.join(",", hit.modIds()) + "|"
                + Integer.toHexString(hit.sampleLine().hashCode());
        if (!state.joinRejectionKeys.add(dedupeKey)) {
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("kind", hit.kind());
        row.addProperty("platform", hit.platform());
        if (!hit.player().isBlank()) {
            row.addProperty("player", hit.player());
        }
        JsonArray ids = new JsonArray();
        for (String id : hit.modIds()) {
            ids.add(id);
        }
        row.add("mod_ids", ids);
        row.addProperty("reason", hit.reason());
        row.addProperty("confidence", hit.confidence());
        row.addProperty("time", CollectSupport.iso(ts));
        row.addProperty("sample_line", hit.sampleLine());
        state.joinRejections.add(row);
    }

    private static void addBackgroundJob(ParseState state, JsonObject job) {
        String key = job.get("type").getAsString() + "|" + job.get("detail").getAsString();
        if (state.backgroundJobKeys.add(key)) {
            state.backgroundJobs.add(job);
        }
    }

    private static JsonObject backgroundJob(String type, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("detail", detail.strip());
        return o;
    }

    private static String jobDetailFromLine(String stripped, int maxLen) {
        String detail = stripped;
        int bracket = stripped.indexOf("]: ");
        if (bracket >= 0 && bracket + 3 < stripped.length()) {
            detail = stripped.substring(bracket + 3).strip();
        }
        if (detail.length() > maxLen) {
            return detail.substring(0, maxLen);
        }
        return detail;
    }

    private static JsonObject commandCopy(ZonedDateTime ts, String player, String cmd) {
        JsonObject o = new JsonObject();
        o.addProperty("time", CollectSupport.iso(ts));
        o.addProperty("command", cmd);
        if (player != null) {
            o.addProperty("player", player);
        }
        return o;
    }

    private static JsonObject eventCopy(ZonedDateTime ts, String type, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("time", CollectSupport.iso(ts));
        o.addProperty("type", type);
        o.addProperty("detail", detail);
        return o;
    }

    private static String extractCommandPlayer(String line) {
        int idx = line.indexOf("issued server command");
        if (idx <= 0) {
            return null;
        }
        String head = line.substring(0, idx);
        int bracket = head.lastIndexOf(']');
        if (bracket >= 0 && bracket + 2 < head.length()) {
            String candidate = head.substring(bracket + 2).trim();
            if (!candidate.isEmpty() && !candidate.contains("/")) {
                return candidate.split("\\s+")[0];
            }
        }
        return null;
    }

    /** A leave event; it carries {@code end_reason} only when a "lost connection" line named one. */
    private static void leaveEvent(ParseState state, ZonedDateTime ts, String player) {
        JsonObject ev = addEvent(state, ts, "player_leave", player);
        String reason = state.lostReasons.remove(player.toLowerCase(java.util.Locale.ROOT));
        if (reason != null && ev.has(OpsCacheSchema.EVENT_TYPE)) {
            ev.addProperty("end_reason", reason);
        }
        state.recentJoinsLeaves.add(eventCopy(ts, "player_leave", player));
    }

    private static JsonObject addEvent(ParseState state, ZonedDateTime ts, String type, String detail) {
        String key = CollectSupport.iso(ts) + "|" + type + "|" + detail;
        if (!state.seen.add(key)) {
            return new JsonObject();
        }
        JsonObject ev = new JsonObject();
        ev.addProperty(OpsCacheSchema.EVENT_TIME, CollectSupport.iso(ts));
        ev.addProperty(OpsCacheSchema.EVENT_TYPE, type);
        ev.addProperty(OpsCacheSchema.EVENT_DETAIL, detail);
        ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_SCAN);
        state.events.add(ev);
        return ev;
    }

    public static JsonObject lagIncidentEvent(String incidentId, Instant when) {
        JsonObject ev = new JsonObject();
        ev.addProperty(OpsCacheSchema.EVENT_TIME, when.atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        ev.addProperty(OpsCacheSchema.EVENT_TYPE, "lag_incident");
        ev.addProperty(OpsCacheSchema.EVENT_DETAIL, "Lag spike captured");
        ev.addProperty(OpsCacheSchema.EVENT_INCIDENT_ID, incidentId);
        ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_SCAN);
        return ev;
    }

    static final class ParseState {
        final int tickLagThrottleMs;
        long lastTickLagAt;
        final long nowEpoch;
        final Set<String> seen = new HashSet<>();
        final Map<String, String> lostReasons = new HashMap<>();
        final List<JsonObject> events = new ArrayList<>();
        final List<JsonObject> recentCommands = new ArrayList<>();
        final List<JsonObject> recentJoinsLeaves = new ArrayList<>();
        final List<JsonObject> backgroundJobs = new ArrayList<>();
        final Set<String> backgroundJobKeys = new HashSet<>();
        final List<String> logTail = new ArrayList<>();
        final Set<String> installed;
        final ModLogAnalyzer modLogAnalyzer;
        final List<JsonObject> kubejsFailures = new ArrayList<>();
        final Set<String> kubejsKeys = new HashSet<>();
        final List<JsonObject> silentFails = new ArrayList<>();
        final Set<String> silentFailKeys = new HashSet<>();
        LogKnownIssues.Scan knownScan;
        final LogKnownIssues.Rows knownRows = new LogKnownIssues.Rows(silentFails, silentFailKeys);
        ZonedDateTime lastTs;
        /** The last message line that started a silent-fail row, while its record is still open, and its time. */
        String silentOpen;
        ZonedDateTime silentOpenTs;

        /** The rows, and a marker for each error the server stopped on. */
        List<JsonObject> silentRows() {
            List<JsonObject> all = new ArrayList<>(silentFails);
            all.addAll(knownRows.told());
            return List.copyOf(all);
        }
        final Map<String, JsonObject> silentFailRows = new HashMap<>();
        final List<JsonObject> joinRejections = new ArrayList<>();
        final Set<String> joinRejectionKeys = new HashSet<>();

        ParseState(int tickLagThrottleMs, long lastTickLagAt, long nowEpoch) {
            this(tickLagThrottleMs, lastTickLagAt, nowEpoch, Set.of());
        }

        /** With the installed mod ids of the server: a row names a mod only when it is installed. */
        ParseState(int tickLagThrottleMs, long lastTickLagAt, long nowEpoch, Set<String> installed) {
            this.installed = installed;
            this.modLogAnalyzer = new ModLogAnalyzer(installed);
            this.knownScan = LogKnownIssues.active().newScan(installed);
            this.tickLagThrottleMs = tickLagThrottleMs;
            this.lastTickLagAt = lastTickLagAt;
            this.nowEpoch = nowEpoch;
        }

        JsonObject buildContext() {
            JsonObject ctx = new JsonObject();
            JsonArray cmds = new JsonArray();
            int cmdStart = Math.max(0, recentCommands.size() - 5);
            for (int i = cmdStart; i < recentCommands.size(); i++) {
                cmds.add(recentCommands.get(i));
            }
            ctx.add("recent_commands", cmds);

            JsonArray jl = new JsonArray();
            for (JsonObject ev : recentJoinsLeaves) {
                if (ev.has("time")) {
                    Instant t = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(ev.get("time").getAsString());
                    if (t != null && t.getEpochSecond() >= nowEpoch - 120) {
                        jl.add(ev);
                    }
                }
            }
            ctx.add("recent_joins_leaves", jl);

            JsonArray jobs = new JsonArray();
            backgroundJobs.stream().distinct().limit(3).forEach(jobs::add);
            ctx.add("background_jobs", jobs);

            JsonArray tail = new JsonArray();
            logTail.forEach(tail::add);
            ctx.add("log_tail", tail);

            if (!kubejsFailures.isEmpty()) {
                JsonArray kube = new JsonArray();
                kubejsFailures.stream().limit(5).forEach(kube::add);
                ctx.add("kubejs_failures", kube);
            }
            return ctx;
        }
    }
}
