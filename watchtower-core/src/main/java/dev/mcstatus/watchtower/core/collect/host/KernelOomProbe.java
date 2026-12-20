package dev.mcstatus.watchtower.core.collect.host;

import dev.mcstatus.watchtower.core.collect.LogPatterns;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.util.LogReader;
import dev.mcstatus.watchtower.core.util.Times;
import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.fs.ProcessResult;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Probes kernel / host logs for OOM-killer evidence (journalctl -k, kern.log, dmesg).
 * Used by external-kill post-mortem detection — does not require a Minecraft crash report.
 */
public final class KernelOomProbe {

    private static final int TIMEOUT_SEC = 5;
    private static final int MAX_EVIDENCE = 20;

    private KernelOomProbe() {
    }

    /**
     * @param readable whether any kernel/host log source returned lines (even without OOM matches)
     * @param evidence matching {@link LogPatterns#KERNEL_OOM} lines
     */
    public record Result(boolean readable, JsonArray evidence) {
        public static Result empty() {
            return new Result(false, new JsonArray());
        }
    }

    /**
     * Probe kernel logs since {@code sinceIso} (ISO-8601 or journalctl --since string).
     * All failures are swallowed — returns {@link Result#empty()} when nothing is readable.
     */
    public static Result probe(String sinceIso) {
        return probe(sinceIso, null);
    }

    /**
     * @param bootAtIso the session's {@code boot_at}; lines before it belong to an earlier boot
     */
    public static Result probe(String sinceIso, String bootAtIso) {
        return probe(sinceIso, bootAtIso, SYSTEM, Times.displayZone(), Instant.now());
    }

    /** Where the lines come from; tests replace it. */
    interface Sources {
        List<String> journal(String since);

        List<String> hostLogs();

        List<String> dmesg();
    }

    private static final Sources SYSTEM = new Sources() {
        public List<String> journal(String since) {
            return runJournalctl(List.of("journalctl", "-k", "--since", since, "-o", "short-iso", "--no-pager"));
        }

        public List<String> hostLogs() {
            return readHostLogFallbacks();
        }

        public List<String> dmesg() {
            return runDmesg();
        }
    };

    private static final Pattern ISO_TIME = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:[.,]\\d+)?(Z|[+-]\\d{2}:?\\d{2})?");
    private static final Pattern SYSLOG_TIME = Pattern.compile(
            "^([A-Z][a-z]{2})\\s+(\\d{1,2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\b");
    private static final Pattern DMESG_TIME = Pattern.compile(
            "^\\[\\w{3}\\s+([A-Z][a-z]{2})\\s+(\\d{1,2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\s+(\\d{4})\\]");
    private static final List<String> MONTHS = List.of(
            "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

    /**
     * Time a kernel/host log line was written, or null when the line carries none we can read.
     * Handles journalctl short-iso, rsyslog ISO, classic syslog ("Nov 16 10:00:00", year guessed from
     * {@code now}) and {@code dmesg -T}.
     */
    static Instant lineTime(String line, ZoneId zone, Instant now) {
        if (line == null) {
            return null;
        }
        try {
            Matcher m = ISO_TIME.matcher(line);
            if (m.find()) {
                LocalDateTime ldt = LocalDateTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)),
                        Integer.parseInt(m.group(6)));
                String off = m.group(7);
                if (off == null) {
                    return ldt.atZone(zone).toInstant();
                }
                if (off.equals("Z")) {
                    return ldt.toInstant(ZoneOffset.UTC);
                }
                String fixed = off.length() == 5 ? off.substring(0, 3) + ":" + off.substring(3) : off;
                return ldt.toInstant(ZoneOffset.of(fixed));
            }
            m = DMESG_TIME.matcher(line);
            if (m.find()) {
                int mon = MONTHS.indexOf(m.group(1).toLowerCase(Locale.ROOT)) + 1;
                if (mon == 0) {
                    return null;
                }
                return LocalDateTime.of(Integer.parseInt(m.group(6)), mon, Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)))
                        .atZone(zone).toInstant();
            }
            m = SYSLOG_TIME.matcher(line);
            if (m.find()) {
                int mon = MONTHS.indexOf(m.group(1).toLowerCase(Locale.ROOT)) + 1;
                if (mon == 0) {
                    return null;
                }
                int year = now.atZone(zone).getYear();
                Instant t = LocalDateTime.of(year, mon, Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)))
                        .atZone(zone).toInstant();
                // Classic syslog has no year: a line more than a day ahead of now is from last year.
                if (t.isAfter(now.plus(1, ChronoUnit.DAYS))) {
                    t = t.atZone(zone).minusYears(1).toInstant();
                }
                return t;
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private static Instant parseIsoOrNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s.strip());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The one boot cut: true when {@code line} is dated and was written before {@code boot}. A line at the boot
     * second is this boot's. No boot time, or a line with no readable time, is not proven old, so false. The
     * external-kill probe and the report's OOM row both ask this, so they cannot disagree.
     */
    public static boolean isBeforeBoot(String line, Instant boot) {
        return isBeforeBoot(line, boot, Times.displayZone(), Instant.now());
    }

    static boolean isBeforeBoot(String line, Instant boot, ZoneId zone, Instant now) {
        return predates(lineTime(line, zone, now), boot);
    }

    private static boolean predates(Instant at, Instant cut) {
        return at != null && cut != null && at.isBefore(cut);
    }

    static Result probe(String sinceIso, String bootAtIso, Sources src, ZoneId zone, Instant now) {
        String since = sinceIso != null && !sinceIso.isBlank() ? sinceIso : "1 hour ago";
        List<String> lines = src.journal(since);
        String source = "journalctl-k";

        if (lines.isEmpty()) {
            lines = src.hostLogs();
            source = "host-log";
        }
        if (lines.isEmpty()) {
            lines = src.dmesg();
            source = "dmesg";
        }
        if (lines.isEmpty()) {
            return Result.empty();
        }

        // Nothing older than this counts: the later of "since" and the session's boot. Inclusive, so a
        // line written in the boot second is this boot's.
        Instant cut = parseIsoOrNull(sinceIso);
        Instant boot = parseIsoOrNull(bootAtIso);
        if (boot != null && (cut == null || boot.isAfter(cut))) {
            cut = boot;
        }
        boolean journal = "journalctl-k".equals(source);

        JsonArray evidence = new JsonArray();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (cut != null) {
                Instant at = lineTime(line, zone, now);
                // journalctl already honoured --since, so one with no readable time stays; the host logs and
                // dmesg do not filter, so a line we cannot date is not proof.
                if (at == null ? !journal : predates(at, cut)) {
                    continue;
                }
            }
            String low = line.toLowerCase(Locale.ROOT);
            if (low.contains("containerd")) {
                continue;
            }
            if (!LogPatterns.KERNEL_OOM.matcher(line).find()) {
                continue;
            }
            String tsPart = line.length() > 25 ? line.substring(0, 25) : line;
            JsonObject ev = CollectSupport.evidence(source, null, truncate(line, 300), tsPart);
            evidence.add(ev);
            if (evidence.size() >= MAX_EVIDENCE) {
                break;
            }
        }
        return new Result(true, evidence);
    }

    private static List<String> runJournalctl(List<String> cmd) {
        return runProcess(cmd);
    }

    private static List<String> runDmesg() {
        return runProcess(List.of("dmesg", "-T"));
    }

    private static List<String> runProcess(List<String> cmd) {
        return runProcess(cmd, ProcessRunner.shared());
    }

    /** Pinned by a test: stderr stays out of the lines we parse. */
    static final boolean MERGE_ERRORS = false;

    private static final int MAX_BYTES = 4 << 20;

    public static List<String> runProcess(List<String> cmd, ProcessRunner runner) {
        ProcessResult r = runner.run(cmd, Duration.ofSeconds(TIMEOUT_SEC), MAX_BYTES, Map.of(), MERGE_ERRORS, true);
        if (r.unavailable() || r.timedOut() || r.exit() == -1) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String line : r.stdout().split("\\R")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static List<String> readHostLogFallbacks() {
        List<String> lines = new ArrayList<>();
        for (String path : List.of("/var/log/kern.log", "/var/log/syslog")) {
            Path p = Path.of(path);
            if (!Files.isRegularFile(p)) {
                continue;
            }
            try {
                lines.addAll(readTail(p, 500));
            } catch (IOException ignored) {
                // skip
            }
        }
        return lines;
    }

    /** Only this many bytes at the end of a kernel log are read. */
    static final int TAIL_BYTES = 256 * 1024;

    static List<String> readTail(Path p, int max) throws IOException {
        List<String> all = readTailLines(p);
        int start = Math.max(0, all.size() - max);
        return new ArrayList<>(all.subList(start, all.size()));
    }

    /**
     * Lines of the last {@link #TAIL_BYTES} of a plain file, with the cut first line dropped. A gzip file
     * cannot be seeked, so it is read whole as before.
     */
    private static List<String> readTailLines(Path p) throws IOException {
        long size = Files.size(p);
        if (size <= TAIL_BYTES || p.getFileName().toString().endsWith(".gz")) {
            return LogReader.readAllLines(p, null);
        }
        // One byte before the window tells whether the cut landed on a line start.
        long from = size - TAIL_BYTES - 1;
        byte[] buf = new byte[TAIL_BYTES + 1];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(p.toFile(), "r")) {
            raf.seek(from);
            raf.readFully(buf);
        }
        boolean onLineStart = buf[0] == (byte) 10;
        List<String> out = new ArrayList<>();
        int bad;
        try (LogReader r = LogReader.open(new java.io.ByteArrayInputStream(buf, 1, TAIL_BYTES))) {
            String line;
            while ((line = r.readLine()) != null) {
                out.add(line);
            }
            bad = r.badBytes();
        }
        if (!onLineStart && !out.isEmpty()) {
            out.remove(0);
        }
        LogReader.warn(null, p, bad);
        return out;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() > max ? s.substring(0, max) : s;
    }
}
