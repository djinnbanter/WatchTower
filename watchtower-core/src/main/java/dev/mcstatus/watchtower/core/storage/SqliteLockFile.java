package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Exclusive lock on a file so only one WatchTower process opens the database.
 *
 * <p>On Linux the OS lock belongs to the process, so any code in the JVM that opens and closes the
 * lock file drops it. The holder therefore also rewrites a heartbeat line through its own channel,
 * and a starting process that sees a live beat refuses even when the OS lock looks free.
 */
public final class SqliteLockFile implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(SqliteLockFile.class.getName());

    /** Lock one byte past the heartbeat line so other handles can still read the line on Windows. */
    private static final long LOCK_POSITION = 1024L;
    private static final int MAX_LINE_BYTES = 256;

    public record Timing(long beatEveryMs, long staleAfterMs, long waitMaxMs, long pollMs) {
        public static final Timing DEFAULT = new Timing(5_000, 20_000, 12_000, 1_000);
    }

    /** The one line in the lock file. */
    record Line(long pid, String boot, long beat) {

        static Line parse(String text) {
            if (text == null) {
                return null;
            }
            String[] parts = text.trim().split("\\s+");
            if (parts.length != 3) {
                return null;
            }
            try {
                if (!parts[0].startsWith("pid=") || !parts[1].startsWith("boot=") || !parts[2].startsWith("beat=")) {
                    return null;
                }
                return new Line(Long.parseLong(parts[0].substring(4)), parts[1].substring(5),
                        Long.parseLong(parts[2].substring(5)));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        String format() {
            return "pid=" + pid + " boot=" + boot + " beat=" + beat;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final FileChannel channel;
    private final FileLock lock;
    private final String boot;
    private final ScheduledExecutorService beater;
    private boolean beatFailureLogged;

    /** Holder PID when the lock file has none we can read. */
    public static final long UNKNOWN_PID = -1L;

    /**
     * Outcome of {@link #acquire}. {@code lock} is the held lock, or null when another holder has it.
     * {@code holderPid} then names that holder, or is {@link #UNKNOWN_PID} when the line was unreadable.
     * {@code error} is set instead when the lock file itself could not be opened for a reason other than
     * another process holding it (permissions, a full disk, a read-only folder).
     */
    public record Attempt(SqliteLockFile lock, long holderPid, String error) {
        public Attempt(SqliteLockFile lock, long holderPid) {
            this(lock, holderPid, null);
        }

        public boolean acquired() {
            return lock != null;
        }

        static Attempt held(long pid) {
            return new Attempt(null, pid > 0 ? pid : UNKNOWN_PID, null);
        }

        /**
         * The reason goes into an admin sentence that can reach a support pack. A file-system exception's message
         * starts with the full path of the lock file, so only its reason (or its class name) is kept.
         */
        /** Plain words for the common file-system failures; else the exception's own reason, which has no path. */
        private static String plainReason(java.nio.file.FileSystemException e) {
            if (e instanceof java.nio.file.AccessDeniedException) {
                return "permission denied";
            }
            if (e instanceof java.nio.file.NoSuchFileException) {
                return "the folder is missing";
            }
            if (e instanceof java.nio.file.FileAlreadyExistsException) {
                return "a file is already there";
            }
            if (e instanceof java.nio.file.NotDirectoryException) {
                return "a folder in the path is a file";
            }
            if (e instanceof java.nio.file.DirectoryNotEmptyException) {
                return "the folder is not empty";
            }
            return e.getReason();
        }

        static Attempt failed(IOException e) {
            String message = e instanceof java.nio.file.FileSystemException fse ? plainReason(fse) : e.getMessage();
            String why = message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
            return new Attempt(null, UNKNOWN_PID, why);
        }
    }

    /** Windows reports a lock or sharing clash as an IOException; those mean "held", not a broken file. */
    static boolean isHeldByOther(IOException e) {
        String m = e instanceof java.nio.file.FileSystemException f && f.getReason() != null ? f.getReason()
                : e.getMessage();
        if (m == null) {
            return false;
        }
        String t = m.toLowerCase(java.util.Locale.ROOT);
        return t.contains("being used by another process") || t.contains("locked a portion of the file");
    }

    private SqliteLockFile(FileChannel channel, FileLock lock, String boot, Timing timing, ThreadFactory threads) {
        this.channel = channel;
        this.lock = lock;
        this.boot = boot;
        ThreadFactory made = threads != null ? r -> {
            Thread t = threads.newThread(r);
            t.setName("watchtower-storage-lock");
            return t;
        } : r -> {
            Thread t = new Thread(r, "watchtower-storage-lock");
            t.setDaemon(true);
            return t;
        };
        this.beater = Executors.newSingleThreadScheduledExecutor(made);
        writeLine(System.currentTimeMillis());
        beater.scheduleWithFixedDelay(() -> writeLine(System.currentTimeMillis()),
                timing.beatEveryMs(), timing.beatEveryMs(), TimeUnit.MILLISECONDS);
    }

    /** Returns the held lock, or null when another holder has it or the file cannot be opened. */
    public static SqliteLockFile tryAcquire(Path lockPath) {
        return tryAcquire(lockPath, Timing.DEFAULT);
    }

    /** Time source for the acquire-time staleness check and wait loop. */
    interface Clock {
        long nowMs();
    }

    /** Sleep used between polls while waiting on a fresh foreign beat. */
    interface Pause {
        void sleepMs(long ms) throws InterruptedException;
    }

    static SqliteLockFile tryAcquire(Path lockPath, Timing timing) {
        return tryAcquire(lockPath, timing, System::currentTimeMillis, Thread::sleep);
    }

    static SqliteLockFile tryAcquire(Path lockPath, Timing timing, Clock clock, Pause pause) {
        return acquire(lockPath, timing, clock, pause, null).lock();
    }

    /** Like {@link #tryAcquire(Path)}, and a refusal names the holder's PID (D-70). */
    public static Attempt acquire(Path lockPath, ThreadFactory threads) {
        return acquire(lockPath, Timing.DEFAULT, System::currentTimeMillis, Thread::sleep, threads);
    }

    /**
     * A lock the OS says is held refuses at once with the holder's PID. The wait stays only for a fresh heartbeat
     * with a free OS lock (the Linux case). {@code threads} makes the heartbeat thread; null uses a named daemon.
     */
    static Attempt acquire(Path lockPath, Timing timing, Clock clock, Pause pause, ThreadFactory threads) {
        FileChannel ch = null;
        FileLock l = null;
        try {
            Path parent = lockPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            ch = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            l = ch.tryLock(LOCK_POSITION, 1, false);
            if (l == null) {
                return heldBy(ch);
            }
            Line seen = readLine(ch);
            long now = clock.nowMs();
            if (seen != null && seen.beat() != 0 && now - seen.beat() <= timing.staleAfterMs()) {
                // A fresh beat from a live process other than this one is a running WatchTower: no need to wait.
                if (isLiveOtherProcess(seen.pid())) {
                    Attempt refused = Attempt.held(seen.pid());
                    release(l);
                    ch.close();
                    return refused;
                }
                // A beat this fresh may belong to a live process whose OS lock was dropped.
                if (anotherHolderIsBeating(ch, l, seen, timing, clock, pause)) {
                    Attempt refused = Attempt.held(seen.pid());
                    ch.close();
                    return refused;
                }
                // The wait released the OS lock; take it back before writing.
                l = ch.tryLock(LOCK_POSITION, 1, false);
                if (l == null) {
                    return heldBy(ch);
                }
            }
            return new Attempt(new SqliteLockFile(ch, l, newBoot(), timing, threads), UNKNOWN_PID);
        } catch (OverlappingFileLockException e) {
            // another channel in this JVM holds it; ch is open, so its line can still be read
            return heldBy(ch);
        } catch (IOException e) {
            release(l);
            return classifyOpenFailure(e, lockPath, ch);
        }
    }

    /** True when {@code pid} names a running process that is not this JVM. */
    private static boolean isLiveOtherProcess(long pid) {
        if (pid <= 0 || pid == ProcessHandle.current().pid()) {
            return false;
        }
        try {
            return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Decides whether an IOException from opening or locking the lock file means "held" or "broken file" (m1).
     * Held when the message looks like a Windows lock clash, or when the lock file names a live process other
     * than this one with a fresh heartbeat. The message match alone only works for English Windows text.
     */
    static Attempt classifyOpenFailure(IOException e, Path lockPath) {
        return classifyOpenFailure(e, lockPath, null);
    }

    private static Attempt classifyOpenFailure(IOException e, Path lockPath, FileChannel ch) {
        if (isHeldByOther(e)) {
            return heldBy(ch);
        }
        long pid = UNKNOWN_PID;
        try (FileChannel reader = FileChannel.open(lockPath, StandardOpenOption.READ)) {
            Line line = readLine(reader);
            // a stale line plus a reused PID is not a holder; only a fresh beat names one
            if (line != null && line.beat() != 0
                    && System.currentTimeMillis() - line.beat() <= Timing.DEFAULT.staleAfterMs()
                    && isLiveOtherProcess(line.pid())) {
                pid = line.pid();
            }
        } catch (IOException | RuntimeException ignored) {
            // no readable line: not proof of a holder
        }
        if (pid != UNKNOWN_PID) {
            closeQuietly(ch);
            return Attempt.held(pid);
        }
        closeQuietly(ch);
        return Attempt.failed(e);
    }

    /** Reads the holder's PID off the open channel, then closes it. A bad or missing line gives unknown. */
    private static Attempt heldBy(FileChannel ch) {
        long pid = UNKNOWN_PID;
        try {
            if (ch != null && ch.isOpen()) {
                Line line = readLine(ch);
                // beat 0 is a closed or crashed holder's leftover; its PID may belong to someone else now
                if (line != null && line.beat() != 0) {
                    pid = line.pid();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // the PID is only for the message
        }
        closeQuietly(ch);
        return Attempt.held(pid);
    }

    /**
     * Polls the line. The OS lock is dropped while waiting so a writer on Windows is not blocked by us.
     * Returns true when the beat changed, false when it stayed put for the whole wait.
     */
    private static boolean anotherHolderIsBeating(FileChannel ch, FileLock l, Line first, Timing timing,
            Clock clock, Pause pause)
            throws IOException {
        l.release();
        long deadline = clock.nowMs() + timing.waitMaxMs();
        while (clock.nowMs() < deadline) {
            try {
                pause.sleepMs(timing.pollMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return true;
            }
            Line now = readLine(ch);
            // An unparseable read is a writer caught mid-rewrite; it proves nothing either way.
            if (now != null && now.beat() != first.beat()) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the lock file holds a heartbeat from the last few seconds. Reads only: it never opens
     * the file for write, never locks, and never creates it. A missing file or a bad line is false.
     */
    public static boolean looksHeld(Path lockPath, long nowMs) {
        try (FileChannel ch = FileChannel.open(lockPath, StandardOpenOption.READ)) {
            Line seen = readLine(ch);
            return seen != null && seen.beat() != 0 && nowMs - seen.beat() <= Timing.DEFAULT.staleAfterMs();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static Line readLine(FileChannel ch) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(MAX_LINE_BYTES);
        int n = ch.read(buf, 0);
        if (n <= 0) {
            return null;
        }
        return Line.parse(new String(buf.array(), 0, n, StandardCharsets.UTF_8));
    }

    private static String newBoot() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(16);
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    String boot() {
        return boot;
    }

    private synchronized void writeLine(long beat) {
        try {
            byte[] bytes = new Line(ProcessHandle.current().pid(), boot, beat).format()
                    .getBytes(StandardCharsets.UTF_8);
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            int at = 0;
            while (buf.hasRemaining()) {
                at += channel.write(buf, at);
            }
            channel.truncate(bytes.length);
            channel.force(false);
        } catch (IOException | RuntimeException e) {
            if (!beatFailureLogged) {
                beatFailureLogged = true;
                LOG.log(Level.WARNING, "WatchTower could not update its storage lock heartbeat: " + e);
            }
        }
    }

    /** Releases the lock and closes the channel. The file stays on disk. Never throws. */
    @Override
    public void close() {
        beater.shutdownNow();
        try {
            beater.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (channel.isOpen()) {
            writeLine(0);
        }
        release(lock);
        closeQuietly(channel);
    }

    private static void release(FileLock l) {
        if (l == null) {
            return;
        }
        try {
            if (l.isValid()) {
                l.release();
            }
        } catch (IOException | RuntimeException ignored) {
            // closing the channel drops the lock anyway
        }
    }

    private static void closeQuietly(FileChannel ch) {
        if (ch == null) {
            return;
        }
        try {
            ch.close();
        } catch (IOException | RuntimeException ignored) {
            // nothing more to do
        }
    }
}
