package dev.mcstatus.watchtower.core.fs;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.function.LongUnaryOperator;

/**
 * Host probes (pgrep, du, df, sar) in two halves: pure parsers over the program's text, so tests feed canned
 * output, and thin methods that run the program through a {@link ProcessRunner}. Parsing keeps what the old
 * per-caller code did.
 */
public final class HostProbes {

    private static final Duration PGREP_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DF_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration DU_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration SAR_TIMEOUT = Duration.ofSeconds(30);

    private final ProcessRunner runner;

    public HostProbes(ProcessRunner runner) {
        this.runner = runner;
    }

    /** {@code df -P} figures for one folder. */
    public record Df(int usePct, double freeGb, double totalGb) {
    }

    /** PID matching {@code pattern}: this JVM or a child of it if listed, else the first match; null when none. */
    public Integer javaPid(String pattern) {
        ProcessResult r = runner.run(List.of("pgrep", "-f", pattern), PGREP_TIMEOUT);
        return r.ok() ? findJavaPid(r.stdout()) : null;
    }

    /** As {@link #df(String, boolean)} without the exit check: the old collectors parsed whatever printed. */
    public Df df(String dir) {
        return df(dir, false);
    }

    /**
     * @param requireExit0 true: a non-zero exit gives null. false: parse the output anyway (never after a time-out
     *                     or when the program is missing).
     */
    public Df df(String dir, boolean requireExit0) {
        String target = dir == null || dir.isBlank() ? "/" : dir;
        ProcessResult r = runner.run(List.of("df", "-P", target), DF_TIMEOUT, true);
        return usable(r, requireExit0) ? parseDf(r.stdout()) : null;
    }

    /** As {@link #duBytes(String, Duration, boolean)} with the strict exit check. */
    public Long duBytes(String path, Duration timeout) {
        return duBytes(path, timeout, true);
    }

    /**
     * Bytes under {@code path} from {@code du -sb}. {@code du} exits 1 when a file vanishes mid-scan or a subfolder is
     * unreadable, yet still prints the total: pass {@code requireExit0=false} to use that total.
     */
    public Long duBytes(String path, Duration timeout, boolean requireExit0) {
        ProcessResult r = runner.run(List.of("du", "-sb", path), timeout == null ? DU_TIMEOUT : timeout, true);
        return usable(r, requireExit0) ? parseDuBytes(r.stdout()) : null;
    }

    private static boolean usable(ProcessResult r, boolean requireExit0) {
        return requireExit0 ? r.ok() : !r.unavailable() && !r.timedOut();
    }

    /** Average CPU busy percent from {@code sar -u} since {@code since} (HH:mm:ss), or null. */
    public Double sarCpuBusySince(String since) {
        ProcessResult r = runner.run(sarCommand(since), SAR_TIMEOUT, true);
        return r.unavailable() ? null : sarCpuBusy(r.stdout());
    }

    /**
     * The sar command line. No {@code -e}: sysstat 12.6.1 (Ubuntu 24.04) rejects {@code -e now} with its usage text
     * and exit 1, and without {@code -e} sar already reads from {@code since} to the newest sample.
     */
    static List<String> sarCommand(String since) {
        return List.of("sar", "-u", "-s", since);
    }

    /**
     * Average CPU busy percent (100 minus the mean idle) from {@code sar -u} text. The idle column is found from
     * the header, so a 12-hour clock (extra AM/PM column) or a translated header still works; a decimal comma is
     * accepted. Without a recognisable header, falls back to column 8 as before. Null when no data line parses.
     */
    public static Double sarCpuBusy(String out) {
        if (out == null) {
            return null;
        }
        int idleIdx = -1;
        int headerLen = -1;
        List<Double> idle = new java.util.ArrayList<>();
        for (String line : out.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || startsWithAny(trimmed, "Linux", "Average", "Durchschnitt", "Mittel", "Moyenne")) {
                continue;
            }
            String[] parts = trimmed.split("\\s+");
            int h = headerIndex(parts);
            if (h >= 0) {
                idleIdx = h;
                headerLen = parts.length;
                continue;
            }
            if (trimmed.startsWith("%") || trimmed.contains("CPU")) {
                continue;
            }
            int col = idleIdx >= 0 ? idleIdx : 7;
            if (idleIdx >= 0 ? parts.length != headerLen : parts.length < 8) {
                continue;
            }
            try {
                idle.add(Double.parseDouble(parts[col].replace(',', '.')));
            } catch (NumberFormatException ignored) {
                // skip line
            }
        }
        if (idle.isEmpty()) {
            return null;
        }
        double avg = idle.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        return Math.round((100.0 - avg) * 10.0) / 10.0;
    }

    private static int headerIndex(String[] parts) {
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].toLowerCase(Locale.ROOT);
            if (p.equals("%idle") || p.equals("%inaktiv") || p.equals("%leerlauf") || p.equals("%inactif")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean startsWithAny(String s, String... prefixes) {
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** {@code df -P} text: a header line, then one data line (1024-blocks, used, available, capacity). */
    public static Df parseDf(String out) {
        if (out == null) {
            return null;
        }
        String[] lines = out.split("\\R");
        if (lines.length < 2) {
            return null;
        }
        String[] cols = lines[1].trim().split("\\s+");
        if (cols.length < 5) {
            return null;
        }
        try {
            long totalKb = Long.parseLong(cols[1]);
            long availKb = Long.parseLong(cols[3]);
            int usePct = Integer.parseInt(cols[4].replace("%", ""));
            double freeGb = Math.round(availKb / 1024.0 / 1024.0 * 100.0) / 100.0;
            double totalGb = Math.round(totalKb / 1024.0 / 1024.0 * 100.0) / 100.0;
            return new Df(usePct, freeGb, totalGb);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final java.util.regex.Pattern DU_LINE = java.util.regex.Pattern.compile("^(\\d+)(?:\\s.*)?$");

    /**
     * {@code du -sb} text: the number on the last line that starts with one (the total comes last; warnings such as
     * {@code du: cannot access} may come before it when stderr is merged). Null when there is none.
     */
    public static Long parseDuBytes(String out) {
        if (out == null || out.isBlank()) {
            return null;
        }
        Long found = null;
        for (String line : out.split("\\R")) {
            java.util.regex.Matcher m = DU_LINE.matcher(line.strip());
            if (m.matches()) {
                try {
                    found = Long.parseLong(m.group(1));
                } catch (NumberFormatException ignored) {
                    // too long for a long: not a size
                }
            }
        }
        return found;
    }

    /** First PID in {@code pgrep} output that is this JVM or a child of it, using the real process table. */
    public static Integer findJavaPid(String pgrepOut) {
        return findJavaPid(pgrepOut, ProcessHandle.current().pid(), pid -> ProcessHandle.of(pid)
                .flatMap(ProcessHandle::parent).map(ProcessHandle::pid).orElse(-1L));
    }

    /**
     * The PID in {@code pgrep} output that is {@code selfPid} or a direct child of it; when none is, the first
     * parseable PID (D18: what the old collector did, so the CLI, which is never the server JVM, still gets one).
     * Null when no PID parses.
     */
    public static Integer findJavaPid(String pgrepOut, long selfPid, LongUnaryOperator parentOf) {
        if (pgrepOut == null) {
            return null;
        }
        Integer first = null;
        for (String token : pgrepOut.strip().split("\\s+")) {
            long pid;
            try {
                pid = Long.parseLong(token);
            } catch (NumberFormatException e) {
                continue;
            }
            if (pid == selfPid || parentOf.applyAsLong(pid) == selfPid) {
                return (int) pid;
            }
            if (first == null) {
                first = (int) pid;
            }
        }
        return first;
    }
}
