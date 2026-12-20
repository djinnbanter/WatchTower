package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;
import java.util.List;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.SingleFlight;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background warm/rebuild of {@link ModJarMetadataCache}. Never runs on the tick thread.
 */
public final class ModJarMetadataCacheScheduler {

    static final String BOOT_JOB = "mod-jar-meta-boot";
    static final String RUN_JOB = "mod-jar-meta";

    private static final AtomicBoolean BOOT_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean FOLLOW_UP = new AtomicBoolean(false);
    /** True from {@link #stop()} until the next boot: no rebuild may start (inventory row 18, revive after stop). */
    private static final AtomicBoolean STOPPED = new AtomicBoolean(false);
    private static volatile JobHandle bootJob;

    private ModJarMetadataCacheScheduler() {
    }

    public static void startBootWarm(ServerContext server) {
        // A boot call starts a new world: rebuilds may start again.
        STOPPED.set(false);
        if (server == null || !BOOT_STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            bootJob = CurrentJobs.get().once(BOOT_JOB, Owner.WORLD, Duration.ofSeconds(5), () -> {
                try {
                    requestRebuild(server, "boot");
                } catch (Exception e) {
                    ModRuntime.logger().debug("Mod jar metadata boot warm failed: {}", e.toString());
                    throw JobFailures.unchecked(e);
                }
            });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Mod jar metadata boot warm not scheduled: {}", refused.toString());
        }
    }

    /** Cancels the boot warm and refuses new runs until the next boot. A run in progress ends at the jobs stop. */
    public static void stop() {
        STOPPED.set(true);
        BOOT_STARTED.set(false);
        JobHandle boot = bootJob;
        bootJob = null;
        if (boot != null) {
            boot.cancel();
        }
        FOLLOW_UP.set(false);
        ModJarMetadataCache.get().setRebuilding(false);
    }

    public static void checkFingerprint(ServerContext server) {
        if (server == null) {
            return;
        }
        try {
            Path modsDir = server.serverDirectory().resolve("mods");
            String diskFp = ModJarMetadataCache.fingerprintModsDir(modsDir);
            ModJarMetadataCache cache = ModJarMetadataCache.get();
            String cachedFp = cache.snapshot().fingerprint();
            if (cache.isDirty() || !diskFp.equals(cachedFp)) {
                requestRebuild(server, "fingerprint");
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Mod jar metadata fingerprint check failed: {}", e.toString());
        }
    }

    public static void requestRebuild(ServerContext server, String reason) {
        if (server == null || STOPPED.get()) {
            return;
        }
        final String trigger = reason != null ? reason : "rebuild";
        SingleFlight.Start<Void> start;
        try {
            start = CurrentJobs.get().<Void>singleFlight(RUN_JOB, Owner.WORLD).start(() -> {
                rebuildUntilSettled(server, trigger);
                return null;
            });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Mod jar metadata rebuild not started: {}", refused.toString());
            return;
        }
        if (start instanceof SingleFlight.AlreadyRunning) {
            FOLLOW_UP.set(true);
        }
    }

    /**
     * One rebuild, then another while a request came in during it, the cache went dirty, or the folder changed.
     * The follow-up runs in the same flight: a new start from inside this one would be answered "already running".
     */
    private static void rebuildUntilSettled(ServerContext server, String trigger) {
        String reason = trigger;
        while (true) {
            try {
                runRebuild(server, reason);
            } finally {
                ModJarMetadataCache.get().setRebuilding(false);
            }
            if (STOPPED.get() || Thread.currentThread().isInterrupted()) {
                return;
            }
            if (!(FOLLOW_UP.compareAndSet(true, false)
                    || ModJarMetadataCache.get().isDirty()
                    || fingerprintMismatched(server))) {
                return;
            }
            reason = "follow_up";
        }
    }

    private static boolean fingerprintMismatched(ServerContext server) {
        try {
            Path modsDir = server.serverDirectory().resolve("mods");
            String diskFp = ModJarMetadataCache.fingerprintModsDir(modsDir);
            return !diskFp.equals(ModJarMetadataCache.get().snapshot().fingerprint());
        } catch (Exception e) {
            return false;
        }
    }

    private static void runRebuild(ServerContext server, String reason) {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.setRebuilding(true);
        try {
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            Path modsDir = server.serverDirectory().resolve("mods");
            // The count is one directory read. Publish it now so it does not wait for, or fail with, the unzip.
            cache.publishJarCount(ModJarMetadataCache.fingerprintModsDir(modsDir));
            List<ModJarMetadataReader.ModEntry> entries = ModJarMetadataReader.readFromModsDir(serverDir);
            String fp = ModJarMetadataCache.fingerprintModsDir(modsDir);
            cache.publish(fp, entries);
            ModRuntime.logger().debug(
                    "Mod jar metadata cache rebuilt ({}) entries={}", reason, entries.size());
        } catch (Exception e) {
            ModRuntime.logger().warn("Mod jar metadata rebuild failed ({}): {}", reason, e.toString());
        }
    }

    public static boolean isRunning() {
        try {
            return CurrentJobs.get().singleFlight(RUN_JOB, Owner.WORLD).isRunning();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
