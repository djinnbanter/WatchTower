package dev.mcstatus.watchtower.core.fs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one place WatchTower starts an outside program (R50 3.2). Output of both streams is drained at the same
 * time by reader threads, so a chatty child never stalls on a full pipe; a stream longer than the cap is cut and
 * the rest is read and thrown away. A time-out kills the child and everything it started. A program that is not
 * there (or not for this OS) is reported unavailable once, with one log line, and not tried again until restart.
 */
public final class ProcessRunner {

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    public static final int DEFAULT_MAX_BYTES = 1 << 20;

    private static final Logger LOG = Logger.getLogger(ProcessRunner.class.getName());
    private static final Launcher SYSTEM = ProcessRunner::startWithProcessBuilder;
    private static final Map<String, Boolean> ON_PATH = new ConcurrentHashMap<>();
    private static final Duration READER_GRACE = Duration.ofSeconds(2);

    /** How long a kill waits for the process and its children to be gone. */
    private static final Duration GONE_WAIT = Duration.ofSeconds(5);
    /** Programs already reported unavailable, so the log line appears once per JVM whatever runner asked. */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    private static volatile ProcessRunner shared;

    private final ThreadFactory threads;
    private final Launcher launcher;
    private final Set<String> unavailable = ConcurrentHashMap.newKeySet();

    public ProcessRunner(ThreadFactory threads, Launcher launcher) {
        this.threads = threads == null ? defaultThreads() : threads;
        this.launcher = launcher == null ? SYSTEM : launcher;
    }

    /** A runner for callers that have no {@code Jobs}: daemon reader threads, real processes. */
    public static ProcessRunner withDefaults() {
        return new ProcessRunner(defaultThreads(), SYSTEM);
    }

    /** One runner for static callers (collectors, probes) so "unavailable" is remembered once per JVM. */
    public static ProcessRunner shared() {
        ProcessRunner r = shared;
        if (r == null) {
            synchronized (ProcessRunner.class) {
                r = shared;
                if (r == null) {
                    r = withDefaults();
                    shared = r;
                }
            }
        }
        return r;
    }

    /** The server swaps in a runner on Jobs threads at start (R50 D14); every static caller then uses it. */
    public static void useShared(ProcessRunner runner) {
        synchronized (ProcessRunner.class) {
            shared = runner;
        }
    }

    /** Real processes through {@link ProcessBuilder}. */
    public static Launcher systemLauncher() {
        return SYSTEM;
    }

    /** Default thread factory for callers without Jobs (CLI, static collectors): daemon threads. */
    static ThreadFactory defaultThreads() {
        return r -> {
            Thread t = new Thread(r, "watchtower-process-output");
            t.setDaemon(true);
            return t;
        };
    }

    public ProcessResult run(List<String> cmd) {
        return run(cmd, DEFAULT_TIMEOUT, DEFAULT_MAX_BYTES, Map.of(), false);
    }

    public ProcessResult run(List<String> cmd, Duration timeout) {
        return run(cmd, timeout, DEFAULT_MAX_BYTES, Map.of(), false);
    }

    public ProcessResult run(List<String> cmd, Duration timeout, boolean mergeErrors) {
        return run(cmd, timeout, DEFAULT_MAX_BYTES, Map.of(), mergeErrors);
    }

    /**
     * Runs {@code cmd}. Never throws: a refusal, a start failure or an interrupt comes back as a result.
     *
     * @param env extra variables; {@code LC_ALL=C} is always added unless this map sets its own
     */
    public ProcessResult run(List<String> cmd, Duration timeout, int maxBytes, Map<String, String> env,
                             boolean mergeErrors) {
        return run(cmd, timeout, maxBytes, env, mergeErrors, false);
    }

    /**
     * As above. {@code keepTail}: when a stream is longer than {@code maxBytes}, keep the last {@code maxBytes}
     * instead of the first (for journalctl and dmesg, where the newest lines come last). A null timeout means
     * {@link #DEFAULT_TIMEOUT}.
     *
     * <p>After a timeout or an interrupt this can block up to 5 s longer (GONE_WAIT) while the killed
     * process tree goes away. Never call it from a tick or request thread; use the jobs kit.
     */
    public ProcessResult run(List<String> cmd, Duration timeout, int maxBytes, Map<String, String> env,
                             boolean mergeErrors, boolean keepTail) {
        if (timeout == null) {
            timeout = DEFAULT_TIMEOUT;
        }
        if (cmd == null || cmd.isEmpty()) {
            return ProcessResult.failed("no command");
        }
        String exe = cmd.get(0);
        if (unavailable.contains(exe)) {
            return ProcessResult.unavailableResult(exe + " is not available");
        }
        if (launcher == SYSTEM && !available(exe)) {
            markUnavailable(exe, "not found on PATH");
            return ProcessResult.unavailableResult(exe + " is not available");
        }
        Map<String, String> childEnv = new java.util.LinkedHashMap<>();
        childEnv.put("LC_ALL", "C");
        if (env != null) {
            childEnv.putAll(env);
        }
        int cap = Math.max(0, maxBytes);
        Drain out = new Drain(cap, keepTail);
        Drain err = new Drain(cap, keepTail);
        Thread outThread;
        Thread errThread;
        try {
            outThread = threads.newThread(out);
            errThread = mergeErrors ? null : threads.newThread(err);
            if (outThread == null || (!mergeErrors && errThread == null)) {
                return ProcessResult.failed("no thread for output");
            }
        } catch (RuntimeException refused) {
            return ProcessResult.failed("refused: " + refused.getMessage());
        }
        Process proc;
        try {
            proc = launcher.start(List.copyOf(cmd), Map.copyOf(childEnv), mergeErrors);
        } catch (IOException | RuntimeException e) {
            retireReaders(out, err, outThread, errThread);
            if (notThere(exe, e)) {
                markUnavailable(exe, e.getMessage());
                return ProcessResult.unavailableResult(String.valueOf(e.getMessage()));
            }
            // a hiccup (no memory, too many open files): report it, but try again next time
            return ProcessResult.failed("could not start " + exe + ": " + e.getMessage());
        }
        try {
            proc.getOutputStream().close();
        } catch (IOException ignored) {
            // the child may already be gone
        }
        out.source = proc.getInputStream();
        err.source = mergeErrors ? InputStream.nullInputStream() : proc.getErrorStream();
        boolean timedOut = false;
        int exit = -1;
        try {
            outThread.start();
            if (errThread != null) {
                errThread.start();
            }
            if (proc.waitFor(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS)) {
                exit = proc.exitValue();
            } else {
                timedOut = true;
                waitGone(proc, killTree(proc));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            waitGone(proc, killTree(proc));
            return finish(proc, out, err, outThread, errThread, -1, false, "interrupted", false);
        } catch (RuntimeException e) {
            killTree(proc);
            return finish(proc, out, err, outThread, errThread, -1, false, "refused: " + e.getMessage(), true);
        }
        return finish(proc, out, err, outThread, errThread, exit, timedOut, null, false);
    }

    /**
     * The process never started, so its reader threads would stay unstarted for ever, and a Jobs list only drops
     * threads that have ended. Run them against an empty stream: each ends at once.
     */
    private static void retireReaders(Drain out, Drain err, Thread outThread, Thread errThread) {
        out.source = InputStream.nullInputStream();
        err.source = InputStream.nullInputStream();
        for (Thread t : new Thread[] {outThread, errThread}) {
            if (t == null) {
                continue;
            }
            try {
                t.start();
                t.join(READER_GRACE.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException refused) {
                // a factory that will not start threads has nothing left to prune
            }
        }
    }

    /** True when the start failure means the program is missing or not runnable, not a passing resource error. */
    private boolean notThere(String exe, Exception e) {
        if (launcher == SYSTEM && !available(exe)) {
            return true;
        }
        String m = e.getMessage() == null ? "" : e.getMessage();
        return !available(exe) || m.contains("error=2,") || m.contains("error=13,") || m.contains("No such file")
                || m.contains("cannot find") || m.contains("Permission denied");
    }

    private static ProcessResult finish(Process proc, Drain out, Drain err, Thread outThread, Thread errThread,
                                        int exit, boolean timedOut, String note, boolean closeStreams) {
        joinQuietly(outThread);
        joinQuietly(errThread);
        if (closeStreams || (outThread != null && outThread.isAlive()) || (errThread != null && errThread.isAlive())) {
            // A grandchild still holds the pipe: close our ends so the readers stop.
            closeQuietly(proc.getInputStream());
            closeQuietly(proc.getErrorStream());
        }
        String stderr = err.text();
        if (note != null && stderr.isEmpty()) {
            stderr = note;
        }
        return new ProcessResult(exit, out.text(), stderr, out.truncated, err.truncated, timedOut, false);
    }

    private static void joinQuietly(Thread t) {
        if (t == null) {
            return;
        }
        try {
            t.join(READER_GRACE.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    /**
     * After a kill, wait (bounded) until the process and the children it had are really gone. A job that returns
     * while its du or df is still dying leaves a directory handle open, and on Windows the folder then cannot be
     * deleted or renamed. The interrupt flag is cleared for the wait (waitFor throws at once when it is set) and
     * put back after.
     */
    static void waitGone(Process proc, List<ProcessHandle> kids) {
        boolean interrupted = Thread.interrupted();
        try {
            long deadline = System.nanoTime() + GONE_WAIT.toNanos();
            for (ProcessHandle kid : kids) {
                try {
                    kid.onExit().get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
                    // gone, or still dying after the bound
                }
            }
            proc.waitFor(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } catch (RuntimeException ignored) {
            // best effort
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static List<ProcessHandle> killTree(Process proc) {
        List<ProcessHandle> kids = new ArrayList<>();
        try {
            // toHandle throws UnsupportedOperationException on a Process that is not backed by a real one
            proc.toHandle().descendants().forEach(kids::add);
        } catch (RuntimeException ignored) {
            // best effort
        }
        for (ProcessHandle kid : kids) {
            kid.destroyForcibly();
        }
        proc.destroyForcibly();
        return kids;
    }

    private void markUnavailable(String exe, String why) {
        unavailable.add(exe);
        if (LOGGED.add(exe)) {
            LOG.log(Level.INFO, "WatchTower: {0} is not available here ({1}); it will not be tried again until restart.",
                    new Object[] {exe, why});
        }
    }

    /** True when {@code executable} is on PATH (or is a usable path). Checked once per JVM per name. */
    public static boolean available(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }
        return ON_PATH.computeIfAbsent(executable, ProcessRunner::findOnPath);
    }

    private static boolean findOnPath(String exe) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> names = new ArrayList<>();
        names.add(exe);
        if (windows) {
            String pathext = System.getenv("PATHEXT");
            for (String ext : (pathext == null ? ".COM;.EXE;.BAT;.CMD" : pathext).split(";")) {
                if (!ext.isBlank()) {
                    names.add(exe + ext.toLowerCase(Locale.ROOT));
                    names.add(exe + ext.toUpperCase(Locale.ROOT));
                }
            }
        }
        try {
            if (exe.contains("/") || exe.contains("\\")) {
                return names.stream().anyMatch(n -> Files.isRegularFile(Path.of(n)));
            }
            String path = System.getenv("PATH");
            if (path == null) {
                return false;
            }
            for (String dir : path.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) {
                    continue;
                }
                for (String n : names) {
                    Path p = Path.of(dir, n);
                    if (Files.isRegularFile(p) && (windows || Files.isExecutable(p))) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // bad PATH entry
        }
        return false;
    }

    private static Process startWithProcessBuilder(List<String> command, Map<String, String> env,
                                                   boolean mergeErrors) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(mergeErrors);
        pb.environment().putAll(env);
        return pb.start();
    }

    /**
     * Reads one stream to its end. Keeps up to {@code cap} bytes (the first ones, or the last ones with
     * {@code keepTail}) and throws the rest away.
     */
    private static final class Drain implements Runnable {
        private final int cap;
        private final boolean keepTail;
        private final Object lock = new Object();
        private ByteArrayOutputStream kept = new ByteArrayOutputStream();
        volatile InputStream source;
        volatile boolean truncated;

        Drain(int cap, boolean keepTail) {
            this.cap = cap;
            this.keepTail = keepTail;
        }

        @Override
        public void run() {
            byte[] buf = new byte[8192];
            try (InputStream in = source) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    synchronized (lock) {
                        if (keepTail) {
                            kept.write(buf, 0, n);
                            if (kept.size() > 2L * cap + 8192) {
                                compact();
                            }
                            continue;
                        }
                        int room = cap - kept.size();
                        if (n <= room) {
                            kept.write(buf, 0, n);
                        } else {
                            if (room > 0) {
                                kept.write(buf, 0, room);
                            }
                            truncated = true;
                        }
                    }
                }
            } catch (IOException ignored) {
                // pipe closed by the kill
            }
        }

        /** Drops everything but the last {@code cap} bytes. Caller holds the lock. */
        private void compact() {
            byte[] all = kept.toByteArray();
            if (all.length > cap) {
                truncated = true;
                kept = new ByteArrayOutputStream();
                kept.write(all, all.length - cap, cap);
            }
        }

        String text() {
            synchronized (lock) {
                if (keepTail) {
                    compact();
                }
                return kept.toString(StandardCharsets.UTF_8);
            }
        }
    }
}
