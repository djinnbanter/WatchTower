package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.rulebook.RulebookKeys;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.update.RulebookBodies;
import dev.mcstatus.watchtower.core.update.RulebookBodySource;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Daily signed rulebook check (off server tick). Each wake first installs a pair the admin dropped into
 * {@code import/}, then runs the download only when a check is due and the import installed nothing.
 * It never writes {@code watchtower.conf}.
 */
public final class RulebookScheduler {

    private static final RulebookScheduler INSTANCE = new RulebookScheduler();
    private static final long INITIAL_DELAY_MINUTES = 1L;
    private static final long PERIOD_MINUTES = 60L;

    static final String JOB = "rulebook";

    /** The live schedule, a periodic world job on {@link CurrentJobs}; cancelling it ends its thread. */
    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private volatile ServerContext server;
    private volatile String lastFailure;

    private RulebookScheduler() {
    }

    public static RulebookScheduler get() {
        return INSTANCE;
    }

    public synchronized void start(ServerContext ctx) {
        stopSchedule();
        server = ctx;
        lastFailure = null;
        bootOldPack(ctx.serverDirectory());
        try {
            future.set(CurrentJobs.get().periodic(JOB, Owner.WORLD, Duration.ofMinutes(PERIOD_MINUTES),
                    Duration.ofMinutes(INITIAL_DELAY_MINUTES), () -> reportToJobs(runGuarded(this::wakeServer))));
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Rulebook check not scheduled: {}", refused.toString());
        }
    }

    /**
     * Runs one wake. Anything it throws, errors included, is logged once per distinct message and swallowed,
     * because an escaped throwable would silently cancel every later daily check.
     */
    Throwable runGuarded(Runnable wake) {
        try {
            wake.run();
            lastFailure = null;
            return null;
        } catch (Throwable e) {
            String text = e.toString();
            if (!text.equals(lastFailure)) {
                lastFailure = text;
                ModRuntime.logger().warn("Rulebook check failed: {}", text);
            }
            return e;
        }
    }

    /** Hands a swallowed failure to Jobs so the health line counts it; the periodic schedule keeps running. */
    private static void reportToJobs(Throwable failure) {
        if (failure instanceof RuntimeException re) {
            throw re;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    /**
     * The rulebook is the only knowledge path. An old installed pack is never loaded at boot, so the live
     * book starts without one. A failure is logged once and never stops start().
     */
    static void bootOldPack(Path serverDir) {
        bootOldPack(serverDir, line -> ModRuntime.logger().info(line));
    }

    /** say gets one plain line when an old pack file is still on disk, so the owner knows it does nothing now. */
    static void bootOldPack(Path serverDir, java.util.function.Consumer<String> say) {
        try {
            if (Files.isRegularFile(WatchtowerFiles.intelActive(serverDir))) {
                say.accept("WatchTower found an old knowledge pack (watchtower/intel/active.json). "
                        + "It is ignored now; the rulebook replaces it.");
            }
            IntelligencePackCatalog.clearActive();
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("Old pack load failed: {}", e.toString());
        }
    }

    public synchronized void stop() {
        stopSchedule();
        server = null;
    }

    private void stopSchedule() {
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }

    private void wakeServer() {
        ServerContext ctx = server;
        if (ctx == null || !RulebookRuntime.isInstalled()) {
            return;
        }
        Path serverDir = ctx.serverDirectory().toAbsolutePath();
        RulebookService service = RulebookRuntime.service();
        RulebookUpdate.Handles handles = new RulebookUpdate.Handles(serverDir, service,
                StorageHandles.stateView(WatchtowerFiles.state(serverDir)), StorageHandles.opsStoreForServer(ctx.serverDirectory()),
                RulebookService::builtinResourceStream, RulebookKeys.fromClasspath(), ctx.modVersion());
        wake(handles, Instant.now(), RulebookBodies.lazy("WatchTower/" + ctx.modVersion()));
    }

    /** One wake: import first, then the check when it is due and the import installed nothing. */
    static void wake(RulebookUpdate.Handles h, Instant now, RulebookBodySource source) {
        Path imported = WatchtowerFiles.rulebookImport(h.serverDir());
        boolean hadPair = Files.isRegularFile(imported.resolve("rulebook.json.gz"))
                && Files.isRegularFile(imported.resolve("rulebook.json.gz.sig"));
        RulebookUpdate.importLocal(h, now);
        // An accepted import moves the pair out of import/, so a pair that is gone means a book went in.
        boolean installed = hadPair && !Files.isRegularFile(imported.resolve("rulebook.json.gz"));
        if (installed || !RulebookUpdate.due(h.serverDir(), now)) {
            return;
        }
        // Updates are on by default, so nothing is fetched on a schedule until the owner has finished setup and
        // seen what is sent. A check the owner asks for from the dashboard does not come through here.
        if (RulebookUpdate.updatesOn(h.serverDir())
                && !new SetupWizardStore(WatchtowerPaths.watchtowerRoot(h.serverDir())).finished()) {
            RulebookUpdate.noteWaitingForSetup(h);
            return;
        }
        RulebookUpdate.attempt(h, now, source);
    }
}
