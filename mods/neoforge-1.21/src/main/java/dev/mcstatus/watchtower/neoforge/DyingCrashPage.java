package dev.mcstatus.watchtower.neoforge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.MemoryWindowSource;
import dev.mcstatus.watchtower.core.storage.MemoryBacked;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageWriter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Writes the crash page while the process is dying. Holds no Minecraft types: the mixins pass a plain
 * {@link Path} and {@link Throwable}. Every entry point catches {@code Throwable} and never throws.
 * Nothing here runs long on the server thread: the write runs on a daemon thread, joined for at most 5 s.
 */
public final class DyingCrashPage {

    static final long JOIN_MILLIS = 5000L;
    private static final int SCAN_LIMIT = 20;

    /** Test seam: the page write. */
    @FunctionalInterface
    interface Writer {
        void write(Path crashTxt, Path serverDir, JsonObject preCrashOrNull, Map<String, String> families);
    }

    /** Test seam: the snapshot of the minutes before the crash. */
    @FunctionalInterface
    interface PreCrash {
        JsonObject build(Path crashTxt, Path serverDir);
    }

    static volatile Writer writer = CrashPageWriter::writeDying;
    static volatile PreCrash preCrash = DyingCrashPage::liveSnapshot;
    /** Test seam: where the live metrics come from. */
    static volatile Supplier<MetricsStore> metricsSource = () -> LiveMetricsService.get().metrics();
    static volatile Consumer<Thread> hookRegistrar = t -> Runtime.getRuntime().addShutdownHook(t);

    private static final AtomicBoolean HOOK_INSTALLED = new AtomicBoolean();
    private static volatile Path serverDir;
    private static volatile Instant bootStart;

    private DyingCrashPage() {}

    /** Called from the MinecraftServer mixin. {@code crashTxt} is null when the report did not save. */
    public static void onCrash(Path crashTxt, Throwable cause) {
        try {
            CrashPageWriter.markProcessCrashed();
            if (crashTxt == null) {
                return;
            }
            Path dir = serverDirFor(crashTxt);
            if (dir == null) {
                return;
            }
            boolean oom = rootCause(cause) instanceof OutOfMemoryError;
            runBounded(() -> writeOne(crashTxt, dir, !oom));
        } catch (Throwable ignored) {
            // A missing page is not a second crash.
        }
    }

    /** Called from the watchdog mixin, before the process exits. */
    public static void onWatchdog() {
        try {
            CrashPageWriter.markProcessCrashed();
            Path dir = serverDir;
            Instant since = bootStart;
            if (dir == null || since == null) {
                return;
            }
            runBounded(() -> scan(dir, since));
        } catch (Throwable ignored) {
            // Same rule as onCrash.
        }
    }

    /** Once per JVM: registers the hook and records the boot start the mixin path reads. */
    public static void installShutdownHook(Path dir, Instant start) {
        try {
            serverDir = dir;
            bootStart = start;
            if (!HOOK_INSTALLED.compareAndSet(false, true)) {
                return;
            }
            Thread t = new Thread(() -> {
                try {
                    runBounded(() -> scan(dir, start));
                } catch (Throwable ignored) {
                    // Never rethrow from a shutdown hook.
                }
            }, "watchtower-crash-page-hook");
            hookRegistrar.accept(t);
        } catch (Throwable ignored) {
            // Same rule as onCrash.
        }
    }

    /** Writes a page for each of this boot's crash files that has none. */
    static void scan(Path dir, Instant since) {
        Path crashDir = dir.resolve("crash-reports");
        if (!Files.isDirectory(crashDir)) {
            return;
        }
        List<Path> todo = new ArrayList<>();
        try (Stream<Path> s = Files.list(crashDir)) {
            s.filter(p -> p.getFileName().toString().endsWith(".txt")).forEach(p -> {
                try {
                    if (!Files.getLastModifiedTime(p).toInstant().isBefore(since) && !CrashPageWriter.hasPage(p)) {
                        todo.add(p);
                    }
                } catch (Exception ignored) {
                    // Skip a file that cannot be read.
                }
            });
        } catch (Exception e) {
            return;
        }
        int n = 0;
        for (Path p : todo) {
            if (n++ >= SCAN_LIMIT) {
                break;
            }
            writeOne(p, dir, true);
        }
    }

    /** True when the first 8 KB of the crash text names an out-of-memory error. */
    static boolean looksLikeOom(Path crashTxt) {
        try (java.io.InputStream in = Files.newInputStream(crashTxt)) {
            String head = new String(in.readNBytes(8192), java.nio.charset.StandardCharsets.UTF_8);
            return head.contains("java.lang.OutOfMemoryError");
        } catch (Throwable t) {
            return false;
        }
    }

    private static void writeOne(Path crashTxt, Path dir, boolean withSnapshot) {
        try {
            JsonObject pre = null;
            if (withSnapshot && !looksLikeOom(crashTxt)) {
                try {
                    pre = preCrash.build(crashTxt, dir);
                } catch (Throwable ignored) {
                    pre = null;
                }
            }
            Map<String, String> fam;
            try {
                fam = DashboardHttpServer.crashFamilies();
            } catch (Throwable t) {
                fam = Map.of();
            }
            writer.write(crashTxt, dir, pre, fam);
        } catch (Throwable ignored) {
            // Same rule as onCrash.
        }
    }

    private static void runBounded(Runnable r) throws InterruptedException {
        Thread t = new Thread(r, "watchtower-crash-page");
        t.setDaemon(true);
        t.start();
        t.join(JOIN_MILLIS);
    }

    private static Path serverDirFor(Path crashTxt) {
        Path d = serverDir;
        if (d != null) {
            return d;
        }
        Path abs = crashTxt.toAbsolutePath();
        Path crashDir = abs.getParent();
        return crashDir == null ? null : crashDir.getParent();
    }

    static Throwable rootCause(Throwable t) {
        Throwable c = t;
        for (int i = 0; c != null && c.getCause() != null && c.getCause() != c && i < 32; i++) {
            c = c.getCause();
        }
        return c;
    }

    /** True for a store that can answer from memory without the database. */
    static boolean hasMemoryWindow(MetricsStore s) {
        return s instanceof MemoryWindowSource;
    }

    /** Allow-list: a store the dying path may read. Anything else, null included, is skipped. */
    static boolean readsMemoryOnly(MetricsStore s) {
        return s instanceof MemoryBacked || (s != null && s.getClass() == JsonMetricsStore.class);
    }

    /**
     * The dying path never reads the database. MemoryBacked stores and JsonMetricsStore are read as is. A MemoryWindowSource (SQLite) is asked
     * for its in-memory window only. Any other store is skipped (null).
     */
    private static JsonObject liveSnapshot(Path crashTxt, Path dir) {
        MetricsStore store = metricsSource.get();
        boolean direct = readsMemoryOnly(store);
        if (!direct && !hasMemoryWindow(store)) {
            return null;
        }
        long epoch;
        try {
            epoch = Files.getLastModifiedTime(crashTxt).toInstant().getEpochSecond();
        } catch (Exception e) {
            epoch = Instant.now().getEpochSecond();
        }
        if (!direct) {
            // SQLite: its liveWindowBefore reads the database. Ask for the in-memory window instead.
            return PreCrashContextBuilder.buildWithWindow(
                    epoch,
                    10,
                    ((MemoryWindowSource) store).memoryWindowBefore(epoch, 10),
                    dir.resolve("logs").resolve("latest.log"),
                    new JsonObject(),
                    new JsonArray());
        }
        return PreCrashContextBuilder.buildWithMetrics(
                epoch,
                10,
                store,
                dir.resolve("logs").resolve("latest.log"),
                new JsonObject(),
                new JsonArray());
    }

    /** Test hook: forget the stored directory, boot start and install flag. */
    static void resetForTest() {
        HOOK_INSTALLED.set(false);
        CrashPageWriter.resetProcessCrashedForTest();
        serverDir = null;
        bootStart = null;
        writer = CrashPageWriter::writeDying;
        preCrash = DyingCrashPage::liveSnapshot;
        metricsSource = () -> LiveMetricsService.get().metrics();
        hookRegistrar = t -> Runtime.getRuntime().addShutdownHook(t);
    }
}
