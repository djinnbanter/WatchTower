package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Upserts key=value lines in watchtower/watchtower.conf while preserving comments.
 */
public final class WatchtowerConfWriter {

    private WatchtowerConfWriter() {
    }

    public static int loadReportIntervalMinutes(Path conf) throws IOException {
        ReportSchedule schedule = loadReportSchedule(conf);
        if (schedule.mode() == ReportSchedule.ScheduleMode.INTERVAL) {
            return schedule.intervalMinutes();
        }
        if (schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            return 720;
        }
        return 0;
    }

    public static ReportSchedule loadReportSchedule(Path conf) throws IOException {
        return ReportSchedule.fromMap(WatchtowerConfStore.forConfFile(conf).currentFresh().present());
    }

    public static void persistReportIntervalMinutes(ServerContext server, int minutes) throws IOException {
        ReportSchedule schedule = minutes <= 0 ? ReportSchedule.off() : ReportSchedule.interval(minutes);
        persistReportSchedule(server, schedule);
    }

    public static void persistReportSchedule(ServerContext server, ReportSchedule schedule) throws IOException {
        WatchtowerConfStore.forConfFile(WatchtowerPaths.confPath(server))
                .update(text -> applyReportSchedule(text, schedule));
        applyReportScheduleToRuntime(schedule);
    }

    /** Returns {@code text} with the schedule keys set. Pure: the caller reads once and writes once. */
    public static String applyReportSchedule(String text, ReportSchedule schedule) {
        if (schedule.mode() == ReportSchedule.ScheduleMode.OFF) {
            text = upsertLine(text, ReportSchedule.KEY_MODE, "off");
            text = upsertLine(text, ReportSchedule.KEY_INTERVAL_MINUTES, "0");
        } else if (schedule.mode() == ReportSchedule.ScheduleMode.INTERVAL) {
            text = upsertLine(text, ReportSchedule.KEY_MODE, ReportSchedule.MODE_INTERVAL);
            text = upsertLine(text, ReportSchedule.KEY_INTERVAL_MINUTES, String.valueOf(schedule.intervalMinutes()));
        } else {
            text = upsertLine(text, ReportSchedule.KEY_MODE, ReportSchedule.MODE_WALL_CLOCK);
            text = upsertLine(text, ReportSchedule.KEY_WALL_CLOCK_HOURS,
                    ReportSchedule.wallClockHoursToString(schedule.wallClockHours()));
            text = upsertLine(text, ReportSchedule.KEY_INTERVAL_MINUTES, "720");
        }
        return text;
    }

    /** Tells the running scheduler about a schedule that is already in the conf. */
    public static void applyReportScheduleToRuntime(ReportSchedule schedule) {
        WatchtowerScheduler scheduler = ModRuntime.scheduler();
        if (scheduler != null) {
            scheduler.setReportSchedule(schedule);
        }
    }

    static void upsertKey(Path conf, String key, String value) throws IOException {
        WatchtowerConfStore.forConfFile(conf).update(text -> upsertLine(text, key, value));
    }

    /** Held by every read-modify-write of {@code watchtower.conf} that runs on the dashboard threads. */
    static final Object CONF_LOCK = new Object();

    /** A step that can fail; used only by tests to cut a save short. */
    interface IoAction {
        void run() throws IOException;
    }

    static volatile IoAction afterTempWrittenForTest;

    /**
     * Writes the new text beside the conf and moves it into place, so a failure leaves the old file whole and
     * the temporary file removed.
     */
    static void writeAtomic(Path conf, String text) throws IOException {
        boolean posix = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        java.util.Set<java.nio.file.attribute.PosixFilePermission> wanted = posix && Files.isRegularFile(conf)
                ? Files.getPosixFilePermissions(conf)
                : null;
        // The temp is created owner-only (the conf can hold a webhook token); SafeFiles cleans it up on failure.
        SafeFiles.writeStream(conf, out -> {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            IoAction hook = afterTempWrittenForTest;
            if (hook != null) {
                hook.run();
            }
        }, Durability.SYNC, true);
        // The new file keeps the old conf's permissions where it had others (POSIX only).
        if (wanted != null && !wanted.equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))) {
            Files.setPosixFilePermissions(conf, wanted);
        }
    }

    /** Sentence the dashboard answers with (400) when a value or key is refused. */
    public static final String LINE_BREAK_REFUSAL = "That value cannot contain a line break.";

    /** Thrown for a value with a line break; the routes answer 400 with {@link #LINE_BREAK_REFUSAL}. */
    public static final class ConfValueRefused extends IllegalArgumentException {
        public ConfValueRefused(String message) {
            super(message);
        }
    }

    /** True when {@code e} came from {@link #upsertLine} refusing a value or key; the routes answer 400 for it. */
    public static boolean isLineBreakRefusal(IllegalArgumentException e) {
        return e instanceof ConfValueRefused;
    }

    private static final Pattern SAFE_KEY = Pattern.compile("[A-Z0-9_]+");
    private static final Pattern LINE_WITH_TERMINATOR = Pattern.compile("[^\\r\\n]*(?:\\r\\n|\\n|\\r|$)");

    public static String upsertLine(String text, String key, String value) {
        return upsertLine(text, key, value, java.time.Clock.systemDefaultZone());
    }

    /**
     * Sets {@code key=value}, touching only that key's lines. The first line for the key is replaced in place,
     * later lines for the same key become a {@code # replaced by WatchTower <date>:} comment, and every other
     * line keeps its bytes and its own line ending. A missing key is appended using the file's line ending.
     *
     * @throws ConfValueRefused when the value has a line break
     * @throws IllegalArgumentException when the key is not {@code [A-Z0-9_]+} or the value is null
     */
    public static String upsertLine(String text, String key, String value, java.time.Clock clock) {
        if (key == null || !SAFE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("key is not a conf key");
        }
        if (value == null) {
            throw new IllegalArgumentException("value is null");
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new ConfValueRefused("value has a line break");
        }
        String source = text == null ? "" : text;
        String line = key + "=" + value;
        Pattern keyLine = Pattern.compile("^[ \\t]*" + Pattern.quote(key) + "[ \\t]*=.*$", Pattern.DOTALL);
        StringBuilder out = new StringBuilder(source.length() + line.length() + 2);
        boolean found = false;
        Matcher lines = LINE_WITH_TERMINATOR.matcher(source);
        while (lines.find()) {
            String raw = lines.group();
            if (raw.isEmpty()) {
                break;
            }
            int end = raw.length();
            while (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) {
                end--;
            }
            String content = raw.substring(0, end);
            String terminator = raw.substring(end);
            if (keyLine.matcher(content).matches()) {
                if (!found) {
                    found = true;
                    out.append(line);
                } else {
                    out.append("# replaced by WatchTower ").append(java.time.LocalDate.now(clock)).append(": ")
                            .append(content);
                }
                out.append(terminator);
            } else {
                out.append(raw);
            }
        }
        if (found) {
            return out.toString();
        }
        String eol = source.contains("\r\n") ? "\r\n" : source.contains("\n") ? "\n" : System.lineSeparator();
        if (source.isEmpty()) {
            return line + eol;
        }
        boolean endsWithBreak = source.endsWith("\n") || source.endsWith("\r");
        return source + (endsWithBreak ? "" : eol) + line + eol;
    }

    public static String mergeBackupDirs(String existingCsv, List<String> newDirs) {
        Set<String> merged = new LinkedHashSet<>();
        if (existingCsv != null && !existingCsv.isBlank()) {
            for (String part : existingCsv.split(",")) {
                String trimmed = part.strip();
                if (!trimmed.isEmpty()) {
                    merged.add(trimmed);
                }
            }
        }
        if (newDirs != null) {
            for (String d : newDirs) {
                if (d != null && !d.isBlank()) {
                    merged.add(d.strip());
                }
            }
        }
        return String.join(",", new ArrayList<>(merged));
    }
}
