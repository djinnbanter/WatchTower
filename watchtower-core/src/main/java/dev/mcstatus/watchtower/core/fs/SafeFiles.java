package dev.mcstatus.watchtower.core.fs;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import dev.mcstatus.watchtower.core.util.TestBuild;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one way WatchTower writes a file. A reader sees the old file or the new one, never half of either.
 *
 * <p>Each write goes to {@code .<name>.<pid>-<random>.tmp} in the target's folder, is fsynced (unless
 * {@link Durability#NO_SYNC}), then moved over the target: atomically where the filesystem can, with
 * {@code REPLACE_EXISTING} where it cannot (some network shares). The parent folder is fsynced after the move where
 * the OS allows it. A write also deletes SafeFiles temps (any target) older than one hour in the same folder,
 * which a crash left behind; the folder is listed at most once every ten minutes.
 *
 * <p>With {@code -Dwatchtower.testBuild=true -Dwatchtower.fault.killDuringWrite=<file name>} the JVM halts, with one
 * WARN line naming the file, after the temp for that file is written and before the move, so the close boot can
 * prove the old file survives. The value {@code true} aims at the first file written, whatever its name. Temp names
 * are about 30 bytes longer than the target's; a target name over about 225 bytes cannot be written on ext4.
 */
public final class SafeFiles {

    /** Pretty printing, no serializeNulls: the same format {@code JsonOpsStore} writes today. */
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().create();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration STALE_TEMP = Duration.ofHours(1);
    private static final int MOVE_RETRIES = 5;
    private static final AtomicInteger FORCE_CALLS = new AtomicInteger();
    private static final Logger LOG = Logger.getLogger(SafeFiles.class.getName());
    private static final Set<PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");
    /**
     * One gate per lock file, taken before any channel is opened. On Linux the JVM's locks are fcntl locks: closing
     * a second channel on the same file would drop the first holder's lock, so a thread that does not own the gate
     * never opens one.
     */
    private static final ConcurrentHashMap<Path, Semaphore> IN_JVM = new ConcurrentHashMap<>();
    private static final AtomicBoolean LOCKLESS_LOGGED = new AtomicBoolean();
    /** A folder is swept for stale temps at most this often; listing a big folder on every write cost too much. */
    private static final long SWEEP_EVERY_MILLIS = Duration.ofMinutes(10).toMillis();
    /** The name of one of our own temps: dot, target name, pid, dash, 12 hex digits, ".tmp". */
    private static final Pattern TEMP_SHAPE = Pattern.compile(
            "^\\..+\\.\\d+-[0-9a-f]{12}\\.tmp$");
    private static final ConcurrentHashMap<Path, Long> LAST_SWEEP = new ConcurrentHashMap<>();
    private static volatile LongSupplier sweepClock = System::currentTimeMillis;

    /** What a targeted kill does; the seam lets a test watch the moment without halting its own JVM. */
    static volatile Runnable killer = () -> Runtime.getRuntime().halt(137);

    /** Tries the OS lock on a channel; the seam the lock-less filesystem test replaces. */
    @FunctionalInterface
    interface TryLocker {
        FileLock tryLock(FileChannel channel) throws IOException;
    }

    /** Moves one path; the seam the no-atomic-move test replaces. */
    @FunctionalInterface
    interface FileMover {
        void move(Path from, Path to, CopyOption... options) throws IOException;
    }

    /** A held cross-process lock; closing it frees the lock. The lock file stays on disk. */
    public static final class Lock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private final Semaphore gate;

        /** {@code channel} and {@code lock} are null when the filesystem cannot lock: only the in-JVM gate holds. */
        private Lock(FileChannel channel, FileLock lock, Semaphore gate) {
            this.channel = channel;
            this.lock = lock;
            this.gate = gate;
        }

        @Override
        public void close() throws IOException {
            try {
                try {
                    if (lock != null) {
                        lock.release();
                    }
                } finally {
                    if (channel != null) {
                        channel.close();
                    }
                }
            } finally {
                gate.release();
            }
        }
    }

    private SafeFiles() {
    }

    /** How many times a file or folder was fsynced by this class; for tests of {@link Durability#NO_SYNC}. */
    static int forceCalls() {
        return FORCE_CALLS.get();
    }

    public static void write(Path target, byte[] bytes) throws IOException {
        write(target, bytes, Durability.SYNC);
    }

    public static void write(Path target, byte[] bytes, Durability durability) throws IOException {
        writeStream(target, out -> out.write(bytes), durability);
    }

    /** {@code ownerOnly}: see {@link #writeStream(Path, IoConsumer, Durability, boolean)}. */
    public static void write(Path target, byte[] bytes, Durability durability, boolean ownerOnly)
            throws IOException {
        writeStream(target, out -> out.write(bytes), durability, ownerOnly);
    }

    /** UTF-8. */
    public static void writeString(Path target, String text) throws IOException {
        writeString(target, text, Durability.SYNC);
    }

    public static void writeString(Path target, String text, Durability durability) throws IOException {
        write(target, text.getBytes(StandardCharsets.UTF_8), durability);
    }

    public static void writeString(Path target, String text, Durability durability, boolean ownerOnly)
            throws IOException {
        write(target, text.getBytes(StandardCharsets.UTF_8), durability, ownerOnly);
    }

    /** Pretty JSON, UTF-8, one trailing newline. */
    public static void writeJson(Path target, JsonElement json) throws IOException {
        writeJson(target, json, Durability.SYNC);
    }

    public static void writeJson(Path target, JsonElement json, Durability durability) throws IOException {
        writeString(target, PRETTY.toJson(json) + "\n", durability);
    }

    /**
     * Runs {@code body} against a temp file, then moves it over the target. If the body throws, the temp is
     * deleted and the target is untouched. The body may close the stream it is given (a zip stream does).
     */
    public static void writeStream(Path target, IoConsumer<OutputStream> body) throws IOException {
        writeStream(target, body, Durability.SYNC);
    }

    public static void writeStream(Path target, IoConsumer<OutputStream> body, Durability durability)
            throws IOException {
        writeStream(target, body, durability, false);
    }

    /**
     * As above. With {@code ownerOnly} the temp file is created with mode 0600 before anything is written, and the
     * move keeps it, so a key or login file is never readable by others, not even for a moment. Filesystems
     * without POSIX permissions (Windows) ignore the flag; callers there restrict the file the way they do today.
     */
    public static void writeStream(Path target, IoConsumer<OutputStream> body, Durability durability,
                                   boolean ownerOnly) throws IOException {
        writeStream(target, body, durability, ownerOnly, null);
    }

    /**
     * As above, for a file that already exists and has a mode worth keeping (a group-writable mod config). The temp
     * is created owner-only, so nothing is readable by others while it is being written, and takes {@code mode} just
     * before the move. A null {@code mode}, or a filesystem without POSIX permissions, changes nothing.
     */
    public static void writeStreamKeepingMode(Path target, IoConsumer<OutputStream> body, Durability durability,
                                              Set<PosixFilePermission> mode) throws IOException {
        writeStream(target, body, durability, false, mode);
    }

    private static void writeStream(Path target, IoConsumer<OutputStream> body, Durability durability,
                                    boolean ownerOnly, Set<PosixFilePermission> mode) throws IOException {
        Path abs = target.toAbsolutePath();
        Path dir = abs.getParent();
        String name = abs.getFileName().toString();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IOException("cannot write in folder " + dir + ": " + e.getMessage(), e);
        }
        cleanStaleTemps(dir);
        Path tmp = dir.resolve("." + name + "." + ProcessHandle.current().pid() + "-"
                + HexFormat.of().formatHex(randomBytes(6)) + ".tmp");
        FileChannel channel;
        try {
            FileAttribute<?>[] attrs = (ownerOnly || mode != null) && dir.getFileSystem().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(OWNER_ONLY)}
                    : new FileAttribute<?>[0];
            channel = FileChannel.open(tmp, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), attrs);
        } catch (IOException e) {
            throw new IOException("cannot write in folder " + dir + ": " + e.getMessage(), e);
        }
        boolean moved = false;
        try {
            try (channel) {
                OutputStream raw = new NonClosingStream(
                        new java.io.BufferedOutputStream(Channels.newOutputStream(channel), 64 * 1024));
                body.accept(raw);
                raw.flush();
                if (durability == Durability.SYNC) {
                    channel.force(true);
                    FORCE_CALLS.incrementAndGet();
                }
            }
            if (mode != null && dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(tmp, mode);
                keepGroup(abs, tmp);
            }
            if (killsWrite(name)) {
                LOG.log(Level.WARNING, "WatchTower test build: killDuringWrite is halting the JVM now, after writing "
                        + "the temp for {0} and before moving it into place.", name);
                // halt skips log4j's flush; the console line is what the boot check can rely on
                System.err.println("WARNING WatchTower test build: killDuringWrite is halting the JVM now, after writing "
                        + "the temp for " + name + " and before moving it into place.");
                System.err.flush();
                killer.run();
            }
            move(tmp, abs, durability, Files::move);
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // the next write for this target removes it once it is an hour old
                }
            }
        }
    }

    /** Copies {@code from} to {@code to} through a temp file; the target is whole or untouched. */
    public static void copy(Path from, Path to) throws IOException {
        copy(from, to, Durability.SYNC);
    }

    public static void copy(Path from, Path to, Durability durability) throws IOException {
        writeStream(to, out -> Files.copy(from, out), durability);
    }

    /**
     * Appends {@code text} exactly as given (no newline is added) and forces it to disk. For logs that grow in
     * place, such as the audit log. Creates the file and its folder when missing.
     */
    public static void append(Path target, String text) throws IOException {
        Path abs = target.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        try (FileChannel ch = FileChannel.open(abs, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            ByteBuffer buf = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
            ch.force(true);
            FORCE_CALLS.incrementAndGet();
        }
    }

    /**
     * Moves a file or a folder. Atomic rename where the filesystem allows it, otherwise
     * {@code REPLACE_EXISTING}. Afterwards the parent folder is fsynced where the OS allows (not Windows).
     */
    public static void move(Path from, Path to) throws IOException {
        move(from, to, Durability.SYNC);
    }

    /**
     * Renames {@code from} to {@code to} and refuses, with {@link java.nio.file.FileAlreadyExistsException}, when
     * {@code to} exists. For callers that checked first and must not replace a file that appeared since.
     */
    public static void moveNoReplace(Path from, Path to) throws IOException {
        Path abs = to.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        Files.move(from, abs);
        syncFolder(abs.getParent());
    }

    public static void move(Path from, Path to, Durability durability) throws IOException {
        move(from, to, durability, Files::move);
    }

    static void move(Path from, Path to, Durability durability, FileMover mover) throws IOException {
        Path abs = to.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    mover.move(from, abs, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    mover.move(from, abs, StandardCopyOption.REPLACE_EXISTING);
                }
                break;
            } catch (AccessDeniedException e) {
                // Windows: a reader or virus scanner holds the target for a moment.
                if (attempt >= MOVE_RETRIES) {
                    throw e;
                }
                pause(40L * attempt);
            }
        }
        if (durability == Durability.SYNC) {
            syncFolder(abs.getParent());
        }
    }

    /**
     * Takes a cross-process lock for {@code target}, kept in {@code .<name>.lock} beside it. Waits up to
     * {@code wait}, then throws. Hold it around a read-change-write that the server and the CLI may both do.
     * Threads of this JVM queue on an in-JVM gate first. On a filesystem that cannot lock files (some network
     * shares) the lock degrades to that gate, with one log line, instead of throwing.
     */
    public static Lock lock(Path target, Duration wait) throws IOException {
        return lock(target, wait, channel -> channel.tryLock());
    }

    static Lock lock(Path target, Duration wait, TryLocker locker) throws IOException {
        Path abs = target.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        Path lockFile = abs.resolveSibling("." + abs.getFileName() + ".lock");
        long deadline = System.nanoTime() + wait.toNanos();
        Semaphore gate = IN_JVM.computeIfAbsent(lockFile.normalize(), k -> new Semaphore(1));
        try {
            if (!gate.tryAcquire(wait.toNanos(), TimeUnit.NANOSECONDS)) {
                throw timedOut(abs, lockFile, wait);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while waiting for the lock on " + abs.getFileName());
        }
        boolean handedOver = false;
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            while (true) {
                try {
                    FileLock lock = locker.tryLock(channel);
                    if (lock != null) {
                        handedOver = true;
                        return new Lock(channel, lock, gate);
                    }
                } catch (OverlappingFileLockException heldByThisJvm) {
                    // an alias of this path holds it here; wait like any other holder
                } catch (IOException noLockSupport) {
                    if (LOCKLESS_LOGGED.compareAndSet(false, true)) {
                        LOG.log(Level.WARNING, "WatchTower: this filesystem cannot lock files ({0}); locks on "
                                + "shared files only hold between threads of this process.", noLockSupport.getMessage());
                    }
                    channel.close();
                    handedOver = true;
                    return new Lock(null, null, gate);
                }
                if (System.nanoTime() - deadline >= 0) {
                    throw timedOut(abs, lockFile, wait);
                }
                pause(25);
            }
        } finally {
            if (!handedOver) {
                if (channel != null) {
                    try {
                        channel.close();
                    } catch (IOException ignored) {
                        // keep the first failure
                    }
                }
                gate.release();
            }
        }
    }

    private static IOException timedOut(Path abs, Path lockFile, Duration wait) {
        return new IOException("timed out after " + wait.toMillis() + " ms waiting for the lock on "
                + abs.getFileName() + " (" + lockFile + ")");
    }

    private static void pause(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while waiting");
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** Test seam: the clock the sweep throttle reads, and a clean slate. */
    static void resetSweepsWith(LongSupplier clock) {
        sweepClock = clock;
        LAST_SWEEP.clear();
    }

    /**
     * Removes SafeFiles temps of any target in {@code dir}: {@code .<name>.<pid>-<12 hex>.tmp}, older than an
     * hour. Never throws. Runs at most once every ten minutes per folder, so the first write after a start sweeps
     * and a busy folder is not listed on every write. It sweeps the whole folder, not only the file being written:
     * the frequent writers would otherwise win every window and the temps of rarely written files (logins, key,
     * conf) would stay for ever. A temp younger than the threshold may belong to a writer that is still going, and
     * a file that does not have our name shape is not ours; both are left alone.
     */
    private static void cleanStaleTemps(Path dir) {
        long now = sweepClock.getAsLong();
        Long last = LAST_SWEEP.get(dir);
        if (last != null && now - last < SWEEP_EVERY_MILLIS) {
            return;
        }
        LAST_SWEEP.put(dir, now);
        Instant cutoff = Instant.now().minus(STALE_TEMP);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir,
                p -> TEMP_SHAPE.matcher(p.getFileName().toString()).matches())) {
            for (Path p : files) {
                try {
                    FileTime modified = Files.getLastModifiedTime(p);
                    if (modified.toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(p);
                    }
                } catch (IOException ignored) {
                    // not ours to fix; try again on the next sweep
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // cleanup is best effort
        }
    }

    /** Best effort: the replacement keeps the old file's group when this process may set it. Never fails a save. */
    private static void keepGroup(Path old, Path tmp) {
        try {
            java.nio.file.attribute.GroupPrincipal group = Files.readAttributes(old,
                    java.nio.file.attribute.PosixFileAttributes.class).group();
            java.nio.file.attribute.PosixFileAttributeView view =
                    Files.getFileAttributeView(tmp, java.nio.file.attribute.PosixFileAttributeView.class);
            if (view != null && group != null) {
                view.setGroup(group);
            }
        } catch (IOException | RuntimeException ignored) {
            // no old file, not a member of that group, or no POSIX view: the save goes on
        }
    }

    /**
     * True when the kill fault is aimed at {@code fileName}: {@code -Dwatchtower.fault.killDuringWrite=<file name>}
     * in a test build. The value {@code true} keeps the old meaning, any file. Off in a normal build.
     */
    static boolean killsWrite(String fileName) {
        String v = TestBuild.faultValue("killDuringWrite");
        if (v == null) {
            return false;
        }
        return "true".equalsIgnoreCase(v) || v.equals(fileName);
    }

    private static void syncFolder(Path dir) {
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
            FORCE_CALLS.incrementAndGet();
        } catch (IOException | RuntimeException ignored) {
            // Windows cannot open a folder for reading; the rename itself is already durable enough there
        }
    }

    /** Lets the body close the stream it was given without closing the channel we still need to fsync. */
    private static final class NonClosingStream extends FilterOutputStream {
        NonClosingStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }
}
