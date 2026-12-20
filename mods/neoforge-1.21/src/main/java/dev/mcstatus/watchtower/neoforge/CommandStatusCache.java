package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.FactsReader;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.SingleFlight;

import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What {@code /watchtower status} and {@code /watchtower issues} print from disk, read ahead of time off the tick
 * (R49 T5, spec 3.3). The commands run on the server thread and read only this copy and the state's memory.
 */
final class CommandStatusCache {

    /** Everything the two commands used to read from files. {@code savedAtMs} and {@code trendSamples} are -1 for none. */
    record Snapshot(String gradeWord, long snapshotSavedAtMs, int trendSamples, List<FactsReader.IssueSummary> issues) {
        static final Snapshot EMPTY = new Snapshot(null, -1L, -1, List.of());
    }

    /** Reads the ops cache document; may throw. */
    @FunctionalInterface
    interface OpsDocument {
        JsonObject read() throws Exception;
    }

    private static volatile Snapshot current = Snapshot.EMPTY;

    private CommandStatusCache() {
    }

    static Snapshot current() {
        return current;
    }

    /** A world stop: the next server start must not show this world's grade and issues. */
    static void reset() {
        current = Snapshot.EMPTY;
        FOLLOW_UP.set(false);
        AFTER_ROUNDS = () -> { };
    }

    /** Reads the files and keeps the result. Call from a writer or job thread, not the tick. */
    static void refresh(ServerContext server, WatchtowerRuntimeState state) {
        try {
            current = compute(WatchtowerFiles.root(server.serverDirectory()), WatchtowerPaths.statePath(server),
                    () -> StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument());
        } catch (Exception e) {
            ModRuntime.logger().debug("[command-cache] Refresh failed: {}", e.toString());
        }
    }

    static Snapshot compute(Path watchtowerRoot, Path statePath,
                            OpsDocument opsDocument) {
        JsonObject ops = null;
        try {
            ops = opsDocument.read();
        } catch (Exception e) {
            ModRuntime.logger().debug("[command-cache] issues_live unreadable: {}", e.toString());
        }
        // F-status: command text. The stored status block is the answer; with no block there is no grade word.
        // Old reports are not used (21 Nov), so the remembered facts are never read here.
        String grade = gradeWordFromBlock(ops);
        List<FactsReader.IssueSummary> issues = List.of();
        if (ops != null) {
            try {
                issues = FactsReader.readActiveIssuesLive(ops);
            } catch (Exception e) {
                ModRuntime.logger().debug("[command-cache] issues_live unreadable: {}", e.toString());
            }
        }
        return new Snapshot(grade, WatchtowerCommandText.snapshotSavedAtMs(watchtowerRoot),
                WatchtowerCommandText.trendSamples(statePath), issues);
    }

    private static String gradeWordFromBlock(JsonObject ops) {
        if (ops == null || !ops.has(OpsCacheSchema.STATUS) || !ops.get(OpsCacheSchema.STATUS).isJsonObject()) {
            return null;
        }
        JsonObject block = ops.getAsJsonObject(OpsCacheSchema.STATUS);
        if (!block.has("grade_word") || !block.get("grade_word").isJsonPrimitive()) {
            return null;
        }
        String word = block.get("grade_word").getAsString();
        return word.isBlank() ? null : word;
    }

    private static final String REFRESH_JOB = "command-status-refresh";
    private static final AtomicBoolean FOLLOW_UP = new AtomicBoolean(false);
    /** Test seam: runs after the job's last check, while the flight is still held. Does nothing outside tests. */
    static volatile Runnable AFTER_ROUNDS = () -> { };

    /**
     * Asks for a refresh after an ops cache save (maintainer Q-2). The save thread only hands off: the read runs in
     * one single-flight job, and a request that arrives while it runs makes it go round once more. Never on the tick.
     */
    static void requestRefresh(ServerContext server, WatchtowerRuntimeState state) {
        if (server == null) {
            return;
        }
        Jobs jobs;
        try {
            jobs = WatchtowerRuntimeState.jobsOf(state);
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("[command-cache] Refresh not started: {}", refused.toString());
            return;
        }
        requestRefresh(jobs, () -> refresh(server, state));
    }

    /** True while a request is waiting for a round that has not begun. */
    static boolean followUpPending() {
        return FOLLOW_UP.get();
    }

    /** The single-flight part of {@link #requestRefresh(ServerContext, WatchtowerRuntimeState)}, with the read passed in. */
    static void requestRefresh(Jobs jobs, Runnable refresh) {
        // Raised before the hand-off, so a request that meets a running job has already left its mark and the job
        // reads it on its next check. The job lowers it at the top of each round, before it reads.
        FOLLOW_UP.set(true);
        try {
            SingleFlight.Start<Void> start = jobs.<Void>singleFlight(REFRESH_JOB, Owner.WORLD).start(() -> {
                do {
                    FOLLOW_UP.set(false);
                    refresh.run();
                } while (FOLLOW_UP.get() && !Thread.currentThread().isInterrupted());
                AFTER_ROUNDS.run();
                return null;
            });
            if (start instanceof SingleFlight.Started<Void> started) {
                // A request that lands after the last check above meets AlreadyRunning and is not read by this run.
                // The flight is released before the result completes, so one more request here starts a new run.
                started.result().whenComplete((v, e) -> {
                    if (FOLLOW_UP.get()) {
                        requestRefresh(jobs, refresh);
                    }
                });
            }
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("[command-cache] Refresh not started: {}", refused.toString());
        }
    }

    /** The part of the status line after the mod count. Reads memory and the cached copy only. */
    static String statusTail(WatchtowerRuntimeState state, Snapshot cache, long nowMs, DateTimeFormatter timeFormat) {
        StringBuilder sb = new StringBuilder();
        if (cache.gradeWord() != null) {
            sb.append(" | ").append(cache.gradeWord());
        }
        sb.append(WatchtowerCommandText.snapshotSuffix(cache.snapshotSavedAtMs(), nowMs));
        sb.append(WatchtowerCommandText.trendSuffix(cache.trendSamples()));
        state.getLastReportFinished().ifPresentOrElse(
                finished -> sb.append(" | Last Support compose ")
                        .append(timeFormat.format(finished))
                        .append(state.isLastReportSuccess() ? " OK" : " FAILED")
                        .append(String.format(Locale.ROOT, " (%d active, %d historical issues)",
                                state.getLastActiveIssueCount(), state.getLastHistoricalIssueCount())),
                () -> sb.append(" | No Support compose yet"));
        if (state.isReportRunning()) {
            sb.append(" | Support compose running...");
        }
        String briefPath = state.getLastBriefPath();
        if (briefPath != null && !briefPath.isBlank()
                && !ReportNames.supportArtifact(Path.of(briefPath).getFileName().toString())) {
            sb.append(" | Brief: ").append(briefPath);
        }
        return sb.toString();
    }

    /** The issues to list: the state's memory first, then the cached ledger. */
    static List<FactsReader.IssueSummary> issues(WatchtowerRuntimeState state, Snapshot cache) {
        List<FactsReader.IssueSummary> fromState = state.getLastActiveIssues();
        return fromState.isEmpty() ? cache.issues() : fromState;
    }
}
