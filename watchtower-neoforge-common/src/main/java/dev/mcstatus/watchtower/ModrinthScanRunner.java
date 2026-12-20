package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.EngineAvailability;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Runs {@link ModrinthScanJob} off the server thread with live progress into runtime state. */
public final class ModrinthScanRunner {

    /** The single-flight job a scan runs as (R49 D12). */
    public static final String JOB = "modrinth-scan";

    private ModrinthScanRunner() {
    }

    /**
     * Continue after {@link WatchtowerRuntimeState#tryBeginModrinthScan()} already succeeded
     * so status polls never race the async start.
     */
    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback
    ) {
        // A throw here (often on the server thread) must not leave the begin lock held (R49 D9 M1).
        boolean[] ownsLock = {true};
        try {
            return begin(server, state, feedback, ownsLock);
        } catch (RuntimeException e) {
            String msg = userMessage(e);
            ModRuntime.logger().warn("[Watchtower] Modrinth scan failed to start", e);
            if (ownsLock[0]) {
                state.finishModrinthScan(false, msg, null);
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static CompletableFuture<Void> begin(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean[] ownsLock
    ) {
        if (!WatchtowerSetup.isReady()) {
            ownsLock[0] = false;
            state.finishModrinthScan(false, WatchtowerSetup.getMessage(), null);
            feedback.accept(WatchtowerSetup.getMessage());
            return CompletableFuture.completedFuture(null);
        }
        if (!EngineAvailability.isAvailable()) {
            String reason = EngineAvailability.getFailureReason();
            ownsLock[0] = false;
            state.finishModrinthScan(false, reason, null);
            feedback.accept(reason);
            return CompletableFuture.completedFuture(null);
        }

        Jobs begun = state.jobs();
        feedback.accept("Starting Modrinth scan...");
        state.setModrinthScanStage("prepare", "Preparing Modrinth scan");

        CompletableFuture<ModrinthScanJob.ScanResult> run = state.startJob(JOB, () -> runScan(server, state), why -> {
            ownsLock[0] = false;
            state.finishModrinthScan(false, why, null);
            feedback.accept(why);
        });
        // Started: the job owns the lock now and ends it when it finishes.
        ownsLock[0] = false;
        if (run == null) {
            return CompletableFuture.completedFuture(null);
        }
        return run
                .handle((result, err) -> {
                    if (err != null) {
                        String msg = userMessage(err);
                        ModRuntime.logger().warn("[Watchtower] Modrinth scan error", err);
                        return new ModrinthScanJob.ScanResult(false, msg, null);
                    }
                    return result;
                })
                .thenAccept(result -> {
                    if (!state.sameStart(begun)) {
                        // The server restarted while this scan ran: the stop already ended its lock.
                        ModRuntime.logger().debug("Modrinth scan finish dropped: it began under an earlier server start");
                        return;
                    }
                    boolean ok = result != null && result.success();
                    String msg = result != null ? result.message() : dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.mods.scan.stage_failed", java.util.Map.of());
                    JsonObject status = result != null ? result.status() : null;
                    state.finishModrinthScan(ok, msg, status);
                    // The caller's feedback writes the line to the log; logging it here too printed it twice.
                    feedback.accept(msg);
                });
    }

    private static ModrinthScanJob.ScanResult runScan(ServerContext server, WatchtowerRuntimeState state) {
        try {
            ReportConfig config = ModReportConfig.forServer(server, ReportRunOptions.empty());
            String serverDir = server.serverDirectory().toAbsolutePath().normalize().toString();
            Path reportDir = WatchtowerPaths.reportDir(server);
            OpsStore ops = StorageHandles.opsStoreForServer(server.serverDirectory());
            ModrinthScanProgress progress = new ModrinthScanProgress() {
                @Override
                public void stage(String id, String label) {
                    state.setModrinthScanStage(id, label);
                }

                @Override
                public void detail(String message) {
                    state.setModrinthScanDetail(message);
                }

                @Override
                public void progress(int done, int total) {
                    state.setModrinthScanUnits(done, total);
                }

                @Override
                public void batch(int index, int count, int size) {
                    state.setModrinthScanBatch(index, count, size);
                }

                @Override
                public void etaSeconds(Integer seconds) {
                    state.setModrinthScanEtaSeconds(seconds);
                }
            };
            return ModrinthScanJob.run(serverDir, config, reportDir, ops, progress, RulebookRuntime.limits());
        } catch (Exception e) {
            ModRuntime.logger().warn("[Watchtower] Modrinth scan failed", e);
            return new ModrinthScanJob.ScanResult(
                    false,
                    userMessage(e),
                    null);
        }
    }

    /** What the scan result says on failure. A stopped store gets one plain sentence; anything else keeps its text. */
    static String userMessage(Throwable e) {
        Throwable t = e;
        while ((t instanceof java.util.concurrent.CompletionException || t instanceof java.util.concurrent.ExecutionException)
                && t.getCause() != null) {
            t = t.getCause();
        }
        if (t instanceof dev.mcstatus.watchtower.core.storage.StorageStoppedException
                || (t instanceof IllegalStateException
                && dev.mcstatus.watchtower.core.storage.SwappableStores.STOPPED_MESSAGE.equals(t.getMessage()))) {
            return dev.mcstatus.watchtower.core.storage.SwappableStores.STOPPED_MESSAGE;
        }
        return e.getMessage() != null ? e.getMessage()
                : dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.mods.scan.stage_failed", java.util.Map.of());
    }
}
