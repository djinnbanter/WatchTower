package dev.mcstatus.watchtower.core.panel;

import java.util.Locale;
import dev.mcstatus.watchtower.core.fs.ProcessResult;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Linux process and environment checks for panel daemons.
 */
public final class ProcessChecks {

    private ProcessChecks() {
    }

    /** Whether a panel daemon is running: yes, no, or not known (the check could not be made). */
    public enum Tri { YES, NO, UNKNOWN }

    /**
     * A row of "pgrep -af" that is a real daemon: not this process, and not a JVM, because the
     * Minecraft server command line often carries the panel name in a path.
     */
    private static boolean daemonRow(String row) {
        String line = row.strip();
        int sp = line.indexOf(' ');
        if (sp < 0) {
            return false;
        }
        String pid = line.substring(0, sp);
        String cmd = line.substring(sp + 1).strip();
        if (pid.equals(Long.toString(ProcessHandle.current().pid()))) {
            return false;
        }
        String first = cmd.split("\\s+", 2)[0];
        return !(first.equals("java") || first.endsWith("/java") || first.endsWith("\\java") || first.endsWith("java.exe"));
    }

    public static boolean systemdActive(String unit) {
        if (unit == null || unit.isBlank()) {
            return false;
        }
        return ProcessRunner.shared()
                .run(List.of("systemctl", "is-active", "--quiet", unit), Duration.ofSeconds(5), true).ok();
    }

    public static Tri panelProcess(String pgrepPattern, String systemdUnit) {
        if (systemdUnit != null && !systemdUnit.isBlank() && systemdActive(systemdUnit)) {
            return Tri.YES;
        }
        if (pgrepPattern == null || pgrepPattern.isBlank()) {
            return Tri.NO;
        }
        ProcessResult r = ProcessRunner.shared().run(List.of("pgrep", "-af", pgrepPattern), Duration.ofSeconds(5));
        // pgrep exits 0 on a match and 1 on none; 2 and 3 mean it could not run the check.
        if (r.unavailable() || r.timedOut() || r.exit() >= 2) {
            return Tri.UNKNOWN;
        }
        for (String row : r.stdout().split("\\R")) {
            if (!row.isBlank() && daemonRow(row)) {
                return Tri.YES;
            }
        }
        return Tri.NO;
    }

    public static boolean isDockerContainer() {
        if (Files.exists(Path.of("/.dockerenv"))) {
            return true;
        }
        try {
            String cgroup = Files.readString(Path.of("/proc/1/cgroup"));
            return cgroup.toLowerCase(Locale.ROOT).contains("docker");
        } catch (Exception e) {
            return false;
        }
    }
}
