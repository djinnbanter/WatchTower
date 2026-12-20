package dev.mcstatus.watchtower.core.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.fs.Launcher;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProcessChecksTest {

    /** A finished child with fixed output. */
    static final class Done extends Process {
        private final int exit;
        private final String out;

        Done(int exit, String out) {
            this.exit = exit;
            this.out = out;
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(out.getBytes(StandardCharsets.UTF_8)); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exit; }
        @Override public int exitValue() { return exit; }
        @Override public void destroy() { }
    }

    static Launcher answers(int exit, String out) {
        return (List<String> cmd, Map<String, String> env, boolean merge) -> new Done(exit, out);
    }

    static Launcher missing() {
        return (cmd, env, merge) -> {
            throw new IOException("Cannot run program \"pgrep\": error=2, No such file or directory");
        };
    }

    static ProcessChecks.Tri check(Launcher l, String pattern) {
        ProcessRunner before = ProcessRunner.shared();
        try {
            ProcessRunner.useShared(new ProcessRunner(null, l));
            return ProcessChecks.panelProcess(pattern, null);
        } finally {
            ProcessRunner.useShared(before);
        }
    }

    @Test
    void skipsJvmRows() {
        assertEquals(ProcessChecks.Tri.NO,
                check(answers(0, "4242 java -jar server.jar --mods /home/mineos/mods\n"), "mineos"));
        assertEquals(ProcessChecks.Tri.NO,
                check(answers(0, "4243 /usr/lib/jvm/21/bin/java -jar x.jar mineos\n"), "mineos"));
    }

    @Test
    void skipsOwnPid() {
        long me = ProcessHandle.current().pid();
        assertEquals(ProcessChecks.Tri.NO, check(answers(0, me + " python main.py\n"), "python.*main.py"));
    }

    @Test
    void realDaemonRowIsYes() {
        assertEquals(ProcessChecks.Tri.YES,
                check(answers(0, "777 /usr/bin/python3 main.py\n"), "python.*main.py"));
    }

    @Test
    void missingPgrepIsUnknown() {
        assertEquals(ProcessChecks.Tri.UNKNOWN, check(missing(), "crafty"));
    }

    @Test
    void noMatchIsNo() {
        assertEquals(ProcessChecks.Tri.NO, check(answers(1, ""), "crafty"));
    }

    @Test
    void pgrepErrorExitIsUnknown() {
        assertEquals(ProcessChecks.Tri.UNKNOWN, check(answers(2, ""), "crafty"));
        assertEquals(ProcessChecks.Tri.UNKNOWN, check(answers(3, ""), "crafty"));
    }

    /** A child that never finishes within the wait. */
    static final class Hung extends Process {
        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return -1; }
        @Override public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) { return false; }
        @Override public int exitValue() { throw new IllegalThreadStateException("still running"); }
        @Override public void destroy() { }
    }

    static ProcessChecks.Tri checkWithUnit(Launcher l, String pattern, String unit) {
        ProcessRunner before = ProcessRunner.shared();
        try {
            ProcessRunner.useShared(new ProcessRunner(null, l));
            return ProcessChecks.panelProcess(pattern, unit);
        } finally {
            ProcessRunner.useShared(before);
        }
    }

    @Test
    void timeoutIsUnknown() {
        assertEquals(ProcessChecks.Tri.UNKNOWN, check((cmd, env, merge) -> new Hung(), "crafty"));
    }

    @Test
    void activeSystemdUnitIsYesWithoutPgrep() {
        Launcher l = (cmd, env, merge) -> {
            if (cmd.get(0).equals("systemctl")) {
                return new Done(0, "");
            }
            throw new AssertionError("pgrep must not run when the unit is active");
        };
        assertEquals(ProcessChecks.Tri.YES, checkWithUnit(l, "crafty", "crafty.service"));
    }

    @Test
    void inactiveSystemdUnitFallsBackToPgrep() {
        Launcher l = (cmd, env, merge) -> cmd.get(0).equals("systemctl")
                ? new Done(3, "")
                : new Done(0, "777 /usr/bin/python3 main.py\n");
        assertEquals(ProcessChecks.Tri.YES, checkWithUnit(l, "python.*main.py", "crafty.service"));
        Launcher none = (cmd, env, merge) -> cmd.get(0).equals("systemctl") ? new Done(3, "") : new Done(1, "");
        assertEquals(ProcessChecks.Tri.NO, checkWithUnit(none, "crafty", "crafty.service"));
    }
}
