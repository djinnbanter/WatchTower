package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ForensicsIndexCache {

    @FunctionalInterface
    public interface Builder {
        JarClassIndex build() throws Exception;
    }

    private static final System.Logger LOG = System.getLogger(ForensicsIndexCache.class.getName());

    /** How long a failed build is remembered before the next ask may start one again. */
    private static final long FAILURE_HOLD_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);

    private static final ConcurrentHashMap<String, Slot> SLOTS = new ConcurrentHashMap<>();

    /** The one build thread, on the current server start's {@code Jobs}. */
    private static final Executor BUILD_THREAD =
            new StaleWhileRefresh.JobsThread(CurrentJobs::get, "watchtower-forensics-index");

    private static volatile Executor buildExecutor = BUILD_THREAD;

    private static volatile java.util.function.LongSupplier nanoClock = System::nanoTime;

    /** Which server start is asking: the current {@code Jobs}. A build flag from another start is stale. */
    private static volatile java.util.function.Supplier<Object> buildOwnerNow = CurrentJobs::get;

    private ForensicsIndexCache() {
    }

    /**
     * The stored index when it matches {@code fingerprintToken}. Otherwise starts one build on a job thread and
     * answers empty; ask again later. Never builds on the calling thread and takes no lock.
     */
    public static Optional<JarClassIndex> lookupOrStart(String serverDir, String fingerprintToken, Builder builder) {
        return lookupOrStart(serverDir, fingerprintToken, builder, buildExecutor);
    }

    static Optional<JarClassIndex> lookupOrStart(String serverDir, String fingerprintToken, Builder builder,
            Executor executor) {
        Slot slot = SLOTS.computeIfAbsent(key(serverDir), ignored -> new Slot());
        Entry stored = slot.entry;
        if (stored != null && Objects.equals(stored.token, fingerprintToken)) {
            return Optional.of(stored.index);
        }
        Failure held = slot.failure;
        if (held != null && Objects.equals(held.token, fingerprintToken)) {
            if (nanoClock.getAsLong() - held.atNanos < FAILURE_HOLD_NANOS) {
                throw new IndexBuildFailed(held.text);
            }
            slot.failure = null;
        }
        // A build queued under an earlier server start can be dropped when that start's jobs stop, and its
        // finally never runs. A flag left by another start is stale: take it over (R62 final review M3).
        if (slot.building.get() && slot.buildOwner != buildOwnerNow.get()) {
            slot.building.set(false);
        }
        if (!slot.building.compareAndSet(false, true)) {
            return Optional.empty();
        }
        slot.buildOwner = buildOwnerNow.get();
        try {
            executor.execute(() -> {
                try {
                    JarClassIndex built = builder.build();
                    slot.entry = new Entry(fingerprintToken, built);
                    slot.failure = null;
                } catch (Exception | LinkageError failed) {
                    // Keep the stored index. Remember the failure for a short while so polling does not start a
                    // new build every second; the detail goes to the log once, the dashboard gets plain text.
                    slot.failure = new Failure(fingerprintToken,
                            RulebookText.say("text.common.forensics_index_failed", RulebookText.values()),
                            nanoClock.getAsLong());
                    LOG.log(System.Logger.Level.WARNING, "The mod search index could not be built: " + failed);
                } finally {
                    slot.building.set(false);
                }
            });
        } catch (RuntimeException refused) {
            slot.building.set(false);
        }
        return Optional.empty();
    }

    public static JarClassIndex get(String serverDir, String fingerprintToken, Builder builder) throws Exception {
        Slot slot = SLOTS.computeIfAbsent(key(serverDir), ignored -> new Slot());
        synchronized (slot) {
            Entry stored = slot.entry;
            if (stored != null && Objects.equals(stored.token, fingerprintToken)) {
                return stored.index;
            }
            JarClassIndex built = builder.build();
            slot.entry = new Entry(fingerprintToken, built);
            return built;
        }
    }

    static void resetForTests() {
        SLOTS.clear();
        buildExecutor = BUILD_THREAD;
        nanoClock = System::nanoTime;
        buildOwnerNow = CurrentJobs::get;
    }

    /** Tests pose as a new server start by changing who the current owner is. */
    static void setBuildOwnerForTest(java.util.function.Supplier<Object> owner) {
        buildOwnerNow = owner != null ? owner : CurrentJobs::get;
    }

    /** Tests move the clock to step past the short hold after a failed build. */
    static void setNanoClockForTest(java.util.function.LongSupplier clock) {
        nanoClock = clock != null ? clock : System::nanoTime;
    }

    /** What a poll gets while a failed build is on hold. The message is the plain sentence for the dashboard. */
    public static final class IndexBuildFailed extends RuntimeException {
        public IndexBuildFailed(String message) {
            super(message);
        }
    }

    /** Tests hand in their own executor so a route test can hold the build; null puts the job thread back. */
    static void setBuildExecutorForTest(Executor executor) {
        buildExecutor = executor != null ? executor : BUILD_THREAD;
    }

    private static String key(String serverDir) {
        return Path.of(serverDir).toAbsolutePath().normalize().toString();
    }

    private record Entry(String token, JarClassIndex index) {
    }

    private record Failure(String token, String text, long atNanos) {
    }

    private static final class Slot {
        private volatile Entry entry;
        private volatile Failure failure;
        private final AtomicBoolean building = new AtomicBoolean();
        private volatile Object buildOwner;
    }
}
