package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.collect.log.HostEventScanner;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Makes a {@code dr} run in a test see the same thing a Linux host shows: a journal with a reboot line and an ssh
 * session close, and a {@code /proc/uptime}. The parity tests compare {@code dr} with a recorded DR snapshot that
 * has no host in it, so a test must not read the machine it runs on. {@link #install()} puts the journal in place
 * and {@link #isolate()} switches the host reads off; both are undone by {@link #restore()}.
 */
final class HostLeakFixture {

    private static ProcessRunner before;

    private HostLeakFixture() {
    }

    /** A journal that carries host events, as a freshly booted Linux box does. */
    static void install() {
        before = ProcessRunner.shared();
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxx"));
        String journal = now + " host systemd-logind[1]: System will reboot now\n"
                + now + " host sshd[22]: pam_unix(sshd:session): session closed for user wt\n";
        ProcessRunner.useShared(new ProcessRunner(null, (cmd, env, merge) -> new Canned("journalctl".equals(cmd.get(0)) ? journal : "")));
    }

    /** Turns the host reads off, as every parity test does. */
    static void isolate() {
        HostEventScanner.setHostReadsEnabledForTests(false);
    }

    static void restore() {
        HostEventScanner.setHostReadsEnabledForTests(true);
        if (before != null) {
            ProcessRunner.useShared(before);
            before = null;
        }
    }

    private static final class Canned extends Process {
        private final byte[] out;

        Canned(String text) {
            this.out = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        @Override public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(out);
        }

        @Override public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override public int waitFor() {
            return 0;
        }

        @Override public int exitValue() {
            return 0;
        }

        @Override public void destroy() {
        }
    }
}
