package dev.mcstatus.watchtower.core.fs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProcessRunnerTest {

    private static final ThreadFactory DAEMONS = r -> {
        Thread t = new Thread(r, "test-process-output");
        t.setDaemon(true);
        return t;
    };

    private static List<String> probe(String mode) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path classes = Path.of(FakeProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return List.of(java, "-cp", classes.toString(), FakeProbe.class.getName(), mode);
    }

    private static ProcessRunner runner() {
        return new ProcessRunner(DAEMONS, ProcessRunner.systemLauncher());
    }

    @Test
    void exitAndOutput() throws Exception {
        ProcessResult r = runner().run(probe("exit"), Duration.ofSeconds(20), 1 << 20, Map.of(), false);
        assertEquals(3, r.exit());
        assertEquals("hello out", r.stdout().strip());
        assertEquals("hello err", r.stderr().strip());
        assertFalse(r.timedOut());
        assertFalse(r.truncated());
        assertFalse(r.unavailable());
        assertFalse(r.ok());
    }

    @Test
    void stderrRead() throws Exception {
        ProcessResult split = runner().run(probe("stderr"), Duration.ofSeconds(20), 1 << 20, Map.of(), false);
        assertEquals("", split.stdout());
        assertEquals("only err", split.stderr().strip());
        assertTrue(split.ok());
        ProcessResult merged = runner().run(probe("stderr"), Duration.ofSeconds(20), 1 << 20, Map.of(), true);
        assertEquals("only err", merged.stdout().strip());
        assertEquals("", merged.stderr());
    }

    @Test
    void mergeFlagReachesTheLauncher() throws Exception {
        List<Boolean> seen = new ArrayList<>();
        Launcher spy = (cmd, env, merge) -> {
            seen.add(merge);
            return ProcessRunner.systemLauncher().start(cmd, env, merge);
        };
        ProcessRunner r = new ProcessRunner(DAEMONS, spy);
        r.run(probe("stderr"), Duration.ofSeconds(20), 1 << 20, Map.of(), true);
        r.run(probe("stderr"), Duration.ofSeconds(20), 1 << 20, Map.of(), false);
        assertEquals(List.of(true, false), seen);
    }

    @Test
    void bigOutputTruncatedNoHang() throws Exception {
        long start = System.nanoTime();
        ProcessResult r = runner().run(probe("big"), Duration.ofSeconds(60), 1 << 20, Map.of(), false);
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 50, "no hang");
        assertFalse(r.timedOut());
        assertEquals(0, r.exit());
        assertTrue(r.stdoutTruncated());
        assertEquals(1 << 20, r.stdout().length());
        ProcessResult e = runner().run(probe("bigerr"), Duration.ofSeconds(60), 1 << 20, Map.of(), false);
        assertEquals(0, e.exit());
        assertTrue(e.stderrTruncated());
        assertFalse(e.stdoutTruncated());
    }

    @Test
    void timeoutKillsTree() throws Exception {
        // the second JVM needs time to start on a busy host; it prints its child pid first, then sleeps
        ProcessResult r = runner().run(probe("tree"), Duration.ofSeconds(15), 1 << 20, Map.of(), false);
        assertTrue(r.timedOut());
        assertFalse(r.ok());
        long childPid = Long.parseLong(r.stdout().strip());
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline && ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false)) {
            Thread.sleep(100);
        }
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false), "grandchild is dead");
    }

    /** A process that records how it is waited on. */
    private static final class SlowProcess extends Process {
        final AtomicInteger waits = new AtomicInteger();
        volatile boolean interruptedWhenWaited;

        @Override
        public java.io.OutputStream getOutputStream() {
            return java.io.OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) throws InterruptedException {
            waits.incrementAndGet();
            interruptedWhenWaited = Thread.currentThread().isInterrupted();
            if (interruptedWhenWaited) {
                throw new InterruptedException("flag was still set");
            }
            return true;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
        }
    }

    @Test
    void waitGoneWaitsOnTheProcessWithTheInterruptFlagClearedAndPutsItBack() {
        SlowProcess proc = new SlowProcess();
        Thread.currentThread().interrupt();
        try {
            ProcessRunner.waitGone(proc, List.of());
            assertEquals(1, proc.waits.get(), "the kill waits for the process");
            assertFalse(proc.interruptedWhenWaited, "the flag is cleared for the wait: waitFor would throw at once");
            assertTrue(Thread.currentThread().isInterrupted(), "and put back after");
        } finally {
            Thread.interrupted();
        }
    }

    // Guards the property (no live grandchild after run() returns). It does not prove waitGone: on Windows it also
    // passes with the wait removed, because run() already joins the reader threads. waitGoneWaitsOnTheProcess...
    // is the test that goes red without the wait.
    @Test
    void timeoutLeavesNoLiveGrandchild() throws Exception {
        ProcessResult r = runner().run(probe("tree"), Duration.ofSeconds(15), 1 << 20, Map.of(), false);
        assertTrue(r.timedOut());
        long childPid = Long.parseLong(r.stdout().strip());
        // no polling: run() must not return while the grandchild still holds its handles (R65 T19 TempDir flake)
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false),
                "grandchild is already dead when run() returns");
    }

    // Guards the property (no live grandchild after run() returns). It does not prove waitGone: on Windows it also
    // passes with the wait removed, because run() already joins the reader threads. waitGoneWaitsOnTheProcess...
    // is the test that goes red without the wait.
    @Test
    void interruptLeavesNoLiveTreeAndKeepsTheFlag() throws Exception {
        java.util.concurrent.atomic.AtomicReference<ProcessResult> result = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean flagKept = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.Set<Long> before = new java.util.HashSet<>();
        ProcessHandle.current().children().forEach(h -> before.add(h.pid()));
        Thread worker = new Thread(() -> {
            result.set(runner().run(probe0("tree"), Duration.ofSeconds(60), 1 << 20, Map.of(), false));
            flagKept.set(Thread.currentThread().isInterrupted());
        }, "wt-test-runner");
        worker.start();
        // wait for the probe JVM and its own child to exist
        List<ProcessHandle> tree = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline && tree.size() < 2) {
            tree.clear();
            ProcessHandle.current().children().filter(h -> !before.contains(h.pid())).forEach(h -> {
                tree.add(h);
                h.descendants().forEach(tree::add);
            });
            Thread.sleep(100);
        }
        assertTrue(tree.size() >= 2, "probe and its child are running");
        worker.interrupt();
        worker.join(30_000);
        assertFalse(worker.isAlive(), "run() came back after the interrupt");
        assertEquals(-1, result.get().exit());
        assertTrue(flagKept.get(), "the interrupt flag is still set after the wait");
        for (ProcessHandle h : tree) {
            assertFalse(h.isAlive(), "pid " + h.pid() + " is already dead when run() returns");
        }
    }

    private static List<String> probe0(String mode) {
        try {
            return probe(mode);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void envHasLcAllC() throws Exception {
        ProcessResult r = runner().run(probe("env"), Duration.ofSeconds(20), 1 << 20, Map.of("WT_X", "1"), false);
        assertEquals("LC_ALL=C;X=1", r.stdout().strip());
    }

    @Test
    void missingExecutableCached() {
        AtomicInteger starts = new AtomicInteger();
        Launcher missing = (cmd, env, merge) -> {
            starts.incrementAndGet();
            throw new IOException("Cannot run program \"wt-no-such-probe\"");
        };
        ProcessRunner r = new ProcessRunner(DAEMONS, missing);
        List<String> cmd = List.of("wt-no-such-probe", "-x");
        ProcessResult first = r.run(cmd, Duration.ofSeconds(5), 1024, Map.of(), false);
        ProcessResult second = r.run(cmd, Duration.ofSeconds(5), 1024, Map.of(), false);
        assertTrue(first.unavailable());
        assertTrue(second.unavailable());
        assertEquals(1, starts.get(), "second run does not try again");
        assertFalse(ProcessRunner.available("wt-no-such-probe-either"));
        assertFalse(ProcessRunner.available("wt-no-such-probe-either"));
    }

    @Test
    void refusedFactoryReturnsFailed() throws Exception {
        ThreadFactory stopped = r -> {
            throw new IllegalStateException("jobs stopped");
        };
        AtomicInteger starts = new AtomicInteger();
        Launcher counting = (cmd, env, merge) -> {
            starts.incrementAndGet();
            return ProcessRunner.systemLauncher().start(cmd, env, merge);
        };
        ProcessResult r = new ProcessRunner(stopped, counting)
                .run(probe("exit"), Duration.ofSeconds(5), 1024, Map.of(), false);
        assertEquals(-1, r.exit());
        assertFalse(r.ok());
        assertFalse(r.unavailable());
        assertEquals(0, starts.get(), "no child was started");
    }

    private static String exeOnPath() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /** I4: a transient start failure is not cached as "unavailable". */
    @Test
    void transientStartFailureIsNotCached() {
        AtomicInteger starts = new AtomicInteger();
        Launcher flaky = (cmd, env, merge) -> {
            starts.incrementAndGet();
            throw new IOException("Cannot run program \"x\": error=12, Cannot allocate memory");
        };
        ProcessRunner r = new ProcessRunner(DAEMONS, flaky);
        List<String> cmd = List.of(exeOnPath(), "-version");
        ProcessResult first = r.run(cmd, Duration.ofSeconds(5), 1024, Map.of(), false);
        ProcessResult second = r.run(cmd, Duration.ofSeconds(5), 1024, Map.of(), false);
        assertFalse(first.unavailable());
        assertFalse(second.unavailable());
        assertEquals(-1, first.exit());
        assertEquals(2, starts.get(), "tried again");
    }

    /** I5: D-61 says one log line per JVM, not one per runner. */
    @Test
    void unavailableLogsOncePerJvm() {
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(ProcessRunner.class.getName());
        List<String> lines = new ArrayList<>();
        java.util.logging.Handler h = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord rec) {
                lines.add(java.text.MessageFormat.format(rec.getMessage(), rec.getParameters()));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        try {
            String exe = "wt-once-per-jvm-probe";
            Launcher missing = (cmd, env, merge) -> {
                throw new IOException("Cannot run program \"" + exe + "\": error=2, No such file or directory");
            };
            for (int i = 0; i < 2; i++) {
                ProcessResult r = new ProcessRunner(DAEMONS, missing)
                        .run(List.of(exe), Duration.ofSeconds(5), 1024, Map.of(), false);
                assertTrue(r.unavailable());
            }
            // the real launcher path: a new runner each time (as static callers do)
            for (int i = 0; i < 2; i++) {
                assertTrue(ProcessRunner.withDefaults().run(List.of(exe + "-sys")).unavailable());
            }
            assertEquals(1, lines.stream().filter(l -> l.contains(exe) && !l.contains("-sys")).count(), lines.toString());
            assertEquals(1, lines.stream().filter(l -> l.contains(exe + "-sys")).count(), lines.toString());
        } finally {
            log.removeHandler(h);
        }
        assertTrue(ProcessRunner.shared() == ProcessRunner.shared(), "one shared runner");
    }

    @Test
    void useSharedNullGoesBackToTheDefault() {
        ProcessRunner mine = ProcessRunner.withDefaults();
        ProcessRunner.useShared(mine);
        try {
            assertTrue(ProcessRunner.shared() == mine, "the installed runner is the shared one");
        } finally {
            ProcessRunner.useShared(null);
        }
        ProcessRunner back = ProcessRunner.shared();
        assertTrue(back != mine && back != null, "after a stop the shared runner is the default again");
        assertTrue(back == ProcessRunner.shared(), "and it is one runner");
    }

    /** M-tail: callers of journalctl/dmesg want the end of a long output. */
    @Test
    void keepTailKeepsTheEnd() throws Exception {
        ProcessResult head = runner().run(probe("lines"), Duration.ofSeconds(30), 1000, Map.of(), false);
        assertTrue(head.stdoutTruncated());
        assertTrue(head.stdout().startsWith("line-1\n"));
        ProcessResult tail = runner().run(probe("lines"), Duration.ofSeconds(30), 1000, Map.of(), false, true);
        assertTrue(tail.stdoutTruncated());
        assertTrue(tail.stdout().length() <= 1000, "cap respected: " + tail.stdout().length());
        assertTrue(tail.stdout().length() > 900, "cap used: " + tail.stdout().length());
        assertTrue(tail.stdout().endsWith("line-100000\n"), "has the last line");
        assertFalse(tail.stdout().contains("line-1\n"), "lost the first line");
    }

    /** M2: a probe that reads stdin must see end of input, not hang to the timeout. */
    @Test
    void childStdinIsClosed() throws Exception {
        ProcessResult r = runner().run(probe("stdin"), Duration.ofSeconds(20), 1 << 20, Map.of(), false);
        assertFalse(r.timedOut(), "stdin was closed");
        assertEquals("eof", r.stdout().strip());
    }

    /** M4: a null timeout means the default; run never throws. */
    @Test
    void nullTimeoutUsesTheDefault() throws Exception {
        ProcessResult r = runner().run(probe("exit"), (Duration) null);
        assertEquals(3, r.exit());
        assertFalse(r.timedOut());
        assertEquals("hello out", r.stdout().strip());
    }

    /** M3: if a reader thread cannot start, the child's streams are closed, not left for the GC. */
    @Test
    void streamsClosedWhenReaderThreadFailsToStart() throws Exception {
        List<String> closed = new java.util.concurrent.CopyOnWriteArrayList<>();
        Launcher tracking = (cmd, env, merge) -> {
            Process real = ProcessRunner.systemLauncher().start(cmd, env, merge);
            return new TrackingProcess(real, closed);
        };
        ThreadFactory failing = r -> new Thread(r) {
            @Override
            public synchronized void start() {
                throw new IllegalStateException("no more threads");
            }
        };
        ProcessResult r = new ProcessRunner(failing, tracking)
                .run(probe("sleep"), Duration.ofSeconds(20), 1024, Map.of(), false);
        assertEquals(-1, r.exit());
        assertTrue(closed.contains("out"), "stdout closed: " + closed);
        assertTrue(closed.contains("err"), "stderr closed: " + closed);
    }

    private static final class TrackingProcess extends Process {
        private final Process p;
        private final java.io.InputStream out;
        private final java.io.InputStream err;

        TrackingProcess(Process p, List<String> closed) {
            this.p = p;
            this.out = track(p.getInputStream(), "out", closed);
            this.err = track(p.getErrorStream(), "err", closed);
        }

        private static java.io.InputStream track(java.io.InputStream in, String name, List<String> closed) {
            return new java.io.FilterInputStream(in) {
                @Override
                public void close() throws IOException {
                    closed.add(name);
                    super.close();
                }
            };
        }

        @Override
        public java.io.OutputStream getOutputStream() {
            return p.getOutputStream();
        }

        @Override
        public java.io.InputStream getInputStream() {
            return out;
        }

        @Override
        public java.io.InputStream getErrorStream() {
            return err;
        }

        @Override
        public int waitFor() throws InterruptedException {
            return p.waitFor();
        }

        @Override
        public boolean waitFor(long t, java.util.concurrent.TimeUnit u) throws InterruptedException {
            return p.waitFor(t, u);
        }

        @Override
        public int exitValue() {
            return p.exitValue();
        }

        @Override
        public void destroy() {
            p.destroy();
        }

        @Override
        public Process destroyForcibly() {
            p.destroyForcibly();
            return this;
        }

        @Override
        public ProcessHandle toHandle() {
            return p.toHandle();
        }
    }

    /** R50 final review M2: reader threads made for a run that never started are ended, so Jobs can drop them. */
    @Test
    void failedStartLeavesNoUnstartedReaderThreads() throws Exception {
        List<Thread> made = new ArrayList<>();
        ThreadFactory recording = r -> {
            Thread t = new Thread(r, "recorded-reader");
            t.setDaemon(true);
            made.add(t);
            return t;
        };
        Launcher tooManyFiles = (cmd, env, merge) -> {
            throw new IOException("Cannot run program \"x\": error=24, Too many open files");
        };
        Launcher missing = (cmd, env, merge) -> {
            throw new IOException("Cannot run program \"y\": error=2, No such file or directory");
        };
        ProcessResult transientFail = new ProcessRunner(recording, tooManyFiles)
                .run(List.of("x"), Duration.ofSeconds(5), 1024, Map.of(), false);
        ProcessResult notThere = new ProcessRunner(recording, missing)
                .run(List.of("y"), Duration.ofSeconds(5), 1024, Map.of(), false);
        assertFalse(transientFail.ok());
        assertTrue(notThere.unavailable());
        assertEquals(4, made.size(), "two readers per run");
        for (Thread t : made) {
            t.join(5000);
            assertEquals(Thread.State.TERMINATED, t.getState(), "a reader that never ran must not stay NEW");
        }
    }
}
