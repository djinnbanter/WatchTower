package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.EngineAvailability;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Async Support compose — scheduled tick, dashboard compose, and CLI.
 * Never runs full {@link dev.mcstatus.watchtower.core.report.engine.ReportEngine} / StagingBuilder.
 */
public final class SupportComposeRunner {

    /** The single-flight job a compose runs as, and the name of its server-thread finish (R49 D12). */
    public static final String JOB = "support-compose";

    private SupportComposeRunner() {
    }

    public static CompletableFuture<Void> runAsync(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback
    ) {
        return runAsync(server, state, feedback, false, SupportComposeOptions.quickDefaults());
    }

    public static CompletableFuture<Void> runAsync(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean scheduled
    ) {
        return runAsync(server, state, feedback, scheduled, SupportComposeOptions.quickDefaults());
    }

    public static CompletableFuture<Void> runAsync(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean scheduled,
            SupportComposeOptions options
    ) {
        if (!state.tryBeginReport()) {
            feedback.accept(RulebookText.say("text.common.report_already_running", java.util.Map.of()));
            return CompletableFuture.completedFuture(null);
        }
        state.setReportStage("compose", "Composing support bundle");
        return continueAfterBegin(server, state, feedback, scheduled, options);
    }

    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean scheduled
    ) {
        return continueAfterBegin(server, state, feedback, scheduled, SupportComposeOptions.quickDefaults());
    }

    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean scheduled,
            SupportComposeOptions options
    ) {
        // A throw here (often on the server thread) must not leave the report lock held (R49 D9 M1).
        boolean[] ownsLock = {true};
        try {
            return begin(server, state, feedback, scheduled, options, ownsLock);
        } catch (RuntimeException e) {
            String msg = startFailureMessage(e);
            ModRuntime.logger().warn("[Watchtower] Support compose failed to start", e);
            if (ownsLock[0]) {
                state.finishReport(false, msg, null, null, null, null);
            }
            return CompletableFuture.completedFuture(null);
        }
    }

    private static CompletableFuture<Void> begin(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            boolean scheduled,
            SupportComposeOptions options,
            boolean[] ownsLock
    ) {
        if (!WatchtowerSetup.isReady()) {
            ownsLock[0] = false;
            state.finishReport(false, WatchtowerSetup.getMessage(), null, null, null,
                    null);
            feedback.accept(WatchtowerSetup.getMessage());
            return CompletableFuture.completedFuture(null);
        }
        if (!EngineAvailability.isAvailable()) {
            String reason = EngineAvailability.getFailureReason();
            ownsLock[0] = false;
            state.finishReport(false, reason, null, null, null, null);
            feedback.accept(reason);
            return CompletableFuture.completedFuture(null);
        }

        SupportComposeOptions opts = options != null ? options : SupportComposeOptions.quickDefaults();
        Jobs begun = state.jobs();
        feedback.accept("Composing support bundle from continuous data...");
        CompletableFuture<SupportComposer.ComposeResult> run = state.startJob(JOB, () -> {
            try {
                return SupportComposeService.compose(server, opts);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, why -> {
            ownsLock[0] = false;
            state.finishReport(false, why, null, null, null, null);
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
                        String msg = failureMessage(err);
                        ModRuntime.logger().warn("[Watchtower] Support compose failed", err);
                        return new ComposeOutcome(false, msg, null);
                    }
                    return new ComposeOutcome(true, "Support bundle ready", result);
                })
                .thenCompose(outcome -> finishAfterCompose(CompletableFuture.completedFuture(outcome),
                        () -> StorageHandles.opsStoreForServer(server.serverDirectory()), serverThreadFor(state, begun),
                        done -> finishOnServerThread(server, state, feedback, done, scheduled)));
    }

    /** What the browser is told when a compose cannot even start. */
    static String startFailureMessage(RuntimeException e) {
        return failureMessage(e);
    }

    /** What the browser is told when a compose fails; a file error never shows its path or class name. */
    static String failureMessage(Throwable err) {
        return dev.mcstatus.watchtower.core.util.PlainErrors.forBrowser(err, "Support compose failed");
    }

    /** The server-thread hop for a compose finish: refused work ends the report lock instead (D12). */
    static Executor serverThreadFor(WatchtowerRuntimeState state) {
        return serverThreadFor(state, state.jobs());
    }

    /**
     * Same hop, for a compose that began under {@code begun}. A finish that arrives under a different server
     * start's {@code Jobs} is dropped: that start's stop already ended the lock, and this one must not end the new
     * start's.
     */
    static Executor serverThreadFor(WatchtowerRuntimeState state, Jobs begun) {
        return finish -> {
            if (!state.sameStart(begun)) {
                ModRuntime.logger().debug("Support compose finish dropped: it began under an earlier server start");
                return;
            }
            handOffFinish(state, finish);
        };
    }

    private static void handOffFinish(WatchtowerRuntimeState state, Runnable finish) {
        state.handOff(JOB, finish, () -> state.finishReport(false,
                WatchtowerRuntimeState.STOPPED_MESSAGE, null, null, null, null));
    }

    static CompletableFuture<Void> finishAfterCompose(
            CompletableFuture<ComposeOutcome> composed,
            Supplier<OpsStore> ops,
            Executor serverThread,
            Consumer<ComposeOutcome> finish
    ) {
        // The ops save waits on the storage writer in SQLite mode, so it stays off the tick.
        return composed.thenAccept(outcome -> {
            recordComposeAt(outcome, ops);
            serverThread.execute(() -> finish.accept(outcome));
        });
    }

    private static void recordComposeAt(ComposeOutcome outcome, Supplier<OpsStore> ops) {
        if (!outcome.success() || outcome.result() == null) {
            return;
        }
        try {
            OpsCacheWriter.applySupportComposeAt(ops.get());
        } catch (IOException e) {
            ModRuntime.logger().warn("[Watchtower] Failed to record support compose timestamp", e);
        } catch (RuntimeException e) {
            // A closed storage view throws on use (D34). The bundle is done; only its timestamp is lost.
            ModRuntime.logger().warn("[Watchtower] Support compose timestamp not recorded: {}", e.getMessage());
        }
    }

    private static void finishOnServerThread(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            ComposeOutcome outcome,
            boolean scheduled
    ) {
        try {
            ServerThreadSaves.run("support finish", () -> finishBody(server, state, feedback, outcome, scheduled));
        } catch (IOException e) {
            ModRuntime.logger().warn("[Watchtower] Support finish failed", e);
        }
    }

    /**
     * The real issue counts of a finished compose, read from its own facts. A failed or stopped compose has none, so
     * this returns null and the counts the dashboard already holds stay as they were.
     */
    static FactsReader.IssueCounts issueCountsOf(ComposeOutcome outcome) {
        SupportComposer.ComposeResult result = outcome == null ? null : outcome.result();
        if (result == null || result.factsJson() == null) {
            return null;
        }
        try {
            return FactsReader.readIssueCountsFromJson(
                    com.google.gson.JsonParser.parseString(result.factsJson()).getAsJsonObject());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void finishBody(
            ServerContext server,
            WatchtowerRuntimeState state,
            Consumer<String> feedback,
            ComposeOutcome outcome,
            boolean scheduled
    ) {
        SupportComposer.ComposeResult result = outcome.result();
        String brief = result != null && result.reportId() != null && result.briefText() != null
                ? WatchtowerPaths.reportDir(server).resolve(ReportNames.briefName(result.reportId())).toString() : "";
        String facts = result != null && result.reportId() != null && result.factsJson() != null
                ? WatchtowerPaths.reportDir(server).resolve(ReportNames.factsName(result.reportId())).toString() : "";
        String zip = result != null && result.zipPath() != null ? result.zipPath().toString() : "";
        state.finishReport(outcome.success(), outcome.message(), brief, facts, zip, issueCountsOf(outcome));

        if (outcome.success() && result != null) {
            if (scheduled) {
                WatchtowerScheduler scheduler = ModRuntime.scheduler();
                if (scheduler != null) {
                    scheduler.onReportCompleted(true);
                    try {
                        StateManager.updateScheduleState(
                                WatchtowerPaths.statePath(server),
                                scheduler.lastWallClockSlotFired(),
                                ReportSchedule.toIso(java.time.LocalDateTime.now(ReportSchedule.serverZone()))
                        );
                    } catch (IOException e) {
                        ModRuntime.logger().warn("[Watchtower] Failed to persist schedule state", e);
                    }
                }
            }
            String msg = zip + " (" + ForensicsZipUtil.formatSize(result.sizeBytes()) + ")";
            ModRuntime.logger().info("[Watchtower] Support compose finished: {}", msg);
            feedback.accept("Support bundle: " + msg);
        } else {
            feedback.accept(outcome.message());
        }
    }

    record ComposeOutcome(boolean success, String message, SupportComposer.ComposeResult result) {
    }
}
