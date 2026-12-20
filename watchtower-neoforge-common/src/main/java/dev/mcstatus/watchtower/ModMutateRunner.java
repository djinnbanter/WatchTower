package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModRestartNudge;
import dev.mcstatus.watchtower.core.collect.ModHistoryStore;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.collect.mods.ModDependencyRange;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.ModJarPaths;
import dev.mcstatus.watchtower.core.collect.ModJarSwap;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.collect.mods.ModUpdateRequirementsChecker;
import dev.mcstatus.watchtower.core.collect.mods.ModVersionRequirementsCache;
import dev.mcstatus.watchtower.core.mods.Mutations;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.runtime.JobsStopped;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Async assisted mod-mutate runner. Invoked after {@link WatchtowerRuntimeState#tryBeginMutate}.
 * Never restarts the game server; sets {@link ModRestartNudge} on successful disk changes.
 */
public final class ModMutateRunner {

    /** Error code when one or more staged jars have unmet requirements or incompatibilities. */
    public static final String REQUIREMENTS_UNMET = "requirements_unmet";

    /** The single-flight job a mutate runs as (R49 D12). */
    public static final String JOB = "mod-mutate";

    private static final String USER_AGENT = "WatchTower/mod-mutate";
    private static final String VERSION_URL = "https://api.modrinth.com/v2/version/";
    private static final String PROJECT_VERSIONS_URL = "https://api.modrinth.com/v2/project/";

    @FunctionalInterface
    public interface VersionMetadataFetcher {
        String getJson(String url) throws IOException, InterruptedException;
    }

    public record PrimaryFile(String url, String filename, String sha512, String versionNumber) {
    }

    private ModMutateRunner() {
    }

    /** The thread a started file step runs on, so a world-stop interrupt cannot cut it (R49 D10). */
    static final String APPLY_JOB = "mod-mutate-apply";

    /** Test hook: runs when a world-stop interrupt reaches a file step that is already going. */
    static volatile Runnable onStepInterruptForTests;

    /** Test hook: runs on the step thread just before a file step begins. */
    static volatile Runnable onStepStartForTests;

    /**
     * Runs one file step (a move, copy, quarantine or undo) whole (R49 D10). The step runs on its own
     * server-owned thread and this thread waits for it without giving up on an interrupt, so a world stop never
     * cuts a mod swap halfway. The interrupt is kept and read before the next step. A step that runs past the stop
     * budget keeps the mutate job running, so it shows in the stop report.
     */
    static <T> T wholeStep(WatchtowerRuntimeState state, Callable<T> step) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = state.jobs().threadFactory(APPLY_JOB, Owner.SERVER).newThread(() -> {
            try {
                Runnable started = onStepStartForTests;
                if (started != null) {
                    started.run();
                }
                result.set(step.call());
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        worker.start();
        boolean interrupted = false;
        while (true) {
            try {
                worker.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
                Runnable hook = onStepInterruptForTests;
                if (hook != null) {
                    hook.run();
                }
            }
        }
        if (interrupted) {
            // Held, not set again yet: the bookkeeping after the step (restart nudge, records, job update) must
            // still write while the server stops (D13 N1). The job sets it again when it ends.
            DEFERRED_STOP.set(Boolean.TRUE);
        }
        Throwable t = failure.get();
        if (t instanceof Exception ex) {
            throw ex;
        }
        if (t instanceof Error err) {
            throw err;
        }
        if (t != null) {
            throw new IllegalStateException(t);
        }
        return result.get();
    }

    /** A world stop that reached a file step already going, held until the job ends (D13 N1). */
    private static final ThreadLocal<Boolean> DEFERRED_STOP = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** True when a world stop asked this job to end. Read between steps only (R49 D10). */
    static boolean stopAsked() {
        return Thread.currentThread().isInterrupted() || DEFERRED_STOP.get();
    }

    /** Sets a held stop's interrupt again, once the job's own writes are done. */
    static void restoreDeferredInterrupt() {
        if (DEFERRED_STOP.get()) {
            DEFERRED_STOP.remove();
            Thread.currentThread().interrupt();
        }
    }

    /** Cancels every batch step that has not finished; none of their file moves began (D13 N2). */
    private static void cancelStepsNotDone(ModMutateJob job) {
        cancelStepsNotDone(job, "server_stopped", WatchtowerRuntimeState.STOPPED_MESSAGE);
    }

    private static void cancelStepsNotDone(ModMutateJob job, String code, String message) {
        if (job.steps == null) {
            return;
        }
        job.update(j -> {
            for (ModMutateJob.Step s : j.steps) {
                if (!ModMutateJob.STATE_DONE.equals(s.state) && !ModMutateJob.STATE_FAILED.equals(s.state)
                        && !ModMutateJob.STATE_CANCELLED.equals(s.state)) {
                    s.state = ModMutateJob.STATE_CANCELLED;
                    s.error = message;
                    s.error_code = code;
                }
            }
        });
    }

    private static void failStopped(WatchtowerRuntimeState state, ModMutateJob job) {
        failJob(state, job, "server_stopped", WatchtowerRuntimeState.STOPPED_MESSAGE, true);
    }

    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job) {
        return continueAfterBegin(server, state, job, new ModrinthFileFetcher(), defaultMetadataFetcher());
    }

    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher.ByteDownloader downloader) {
        return continueAfterBegin(
                server, state, job, new ModrinthFileFetcher(downloader), defaultMetadataFetcher());
    }

    public static CompletableFuture<Void> continueAfterBegin(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher) {
        if (job == null) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> run = state.startJob(JOB, () -> {
            try {
                runJob(server, state, job, fetcher, metadataFetcher);
            } catch (JobsStopped e) {
                // The jobs stopped before a file step could start: nothing was moved.
                cancelStepsNotDone(job);
                failStopped(state, job);
            } catch (OutboundRefused e) {
                // Internet use has the call off: end the job with the plain words, no stack trace.
                cancelStepsNotDone(job);
                failJob(state, job, "turned_off", Internet.plainReason(e), false);
            } catch (Exception e) {
                ModRuntime.logger().warn("[Watchtower] Mod mutate job {} failed", job.id, e);
                failJob(state, job, "internal_error",
                        e.getMessage() != null ? Mutations.stripPaths(e.getMessage()) : "Mutate job failed", true);
            } finally {
                wipeStaging(server, job.id);
                restoreDeferredInterrupt();
            }
            return null;
        }, why -> failJob(state, job,
                WatchtowerRuntimeState.STOPPED_MESSAGE.equals(why) ? "server_stopped" : "already_running",
                why, true));
        if (run == null) {
            auditResult(job);
            state.finishMutate(job.id);
            return CompletableFuture.completedFuture(null);
        }
        // The lock ends after the single flight does, so the next job never finds the flight still taken.
        return run.handle((ignored, err) -> {
            auditResult(job);
            state.finishMutate(job.id);
            return null;
        });
    }

    /** The most detail kept on a result row; it is a reason, never file contents. */
    private static final int AUDIT_DETAIL_MAX = 200;

    /** Who asked and from where, kept from the start row so the result row shows the same role and address. */
    private record Origin(dev.mcstatus.watchtower.core.auth.AccountRole role, String ip) {
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Origin> ORIGINS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Called with the start row. The result row takes the entry out again. */
    static void rememberOrigin(String jobId, dev.mcstatus.watchtower.core.auth.AccountRole role, String ip) {
        if (jobId != null) {
            ORIGINS.put(jobId, new Origin(role, ip));
        }
    }

    /**
     * One row when the job ends, paired with the start row by the job id in the target slot: {@code mod_change_done}
     * or {@code mod_change_failed}. The detail names the change and, on failure, the reason code and a short reason.
     * Folders are cut out of the reason: it keeps at most a file name.
     */
    static void auditResult(ModMutateJob job) {
        if (job == null) {
            return;
        }
        Origin origin = ORIGINS.remove(job.id);
        boolean done = ModMutateJob.STATE_DONE.equals(job.state);
        StringBuilder what = new StringBuilder();
        what.append(job.kind != null ? job.kind : RulebookText.say("text.mods.mutation.audit_what_default", RulebookText.values()));
        if (job.mod_id != null && !job.mod_id.isBlank()) {
            what.append(' ').append(job.mod_id);
        }
        if (job.jar_basename != null && !job.jar_basename.isBlank()) {
            what.append(' ').append(job.jar_basename);
        }
        String detail = what.toString();
        if (!done) {
            String code = job.error_code != null && !job.error_code.isBlank()
                    ? job.error_code : RulebookText.say("text.mods.mutation.audit_unfinished", RulebookText.values());
            String why = job.error != null && !job.error.isBlank() ? Mutations.stripPaths(job.error.strip()) : null;
            detail = why != null
                    ? RulebookText.say("text.mods.mutation.audit_failed_why",
                            RulebookText.values("what", what.toString(), "code", code, "why", why))
                    : RulebookText.say("text.mods.mutation.audit_failed",
                            RulebookText.values("what", what.toString(), "code", code));
        }
        String text = detail.length() > AUDIT_DETAIL_MAX ? detail.substring(0, AUDIT_DETAIL_MAX) : detail;
        DashboardAudit.append(dev.mcstatus.watchtower.core.audit.AuditEvent.of(
                done ? "mod_change_done" : "mod_change_failed",
                job.actor_name, job.actor_id, origin != null ? origin.role() : null, job.id, text,
                origin != null ? origin.ip() : null,
                done ? dev.mcstatus.watchtower.core.audit.AuditEvent.OK
                        : dev.mcstatus.watchtower.core.audit.AuditEvent.FAILED));
    }

    private static void runJob(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher) throws Exception {
        Path modsDir = server.serverDirectory().resolve("mods");
        Path backupsDir = WatchtowerPaths.modBackupsDir(server);
        Path stagingRoot = WatchtowerPaths.modStagingDir(server).resolve(job.id).normalize();

        String kind = job.kind != null ? job.kind : "";
        switch (kind) {
            case ModMutateJob.KIND_SWAP -> runSwap(server, state, job, fetcher, metadataFetcher,
                    modsDir, backupsDir, stagingRoot);
            case ModMutateJob.KIND_BATCH_SWAP -> runBatch(server, state, job, fetcher, metadataFetcher,
                    modsDir, backupsDir, stagingRoot);
            case ModMutateJob.KIND_INSTALL -> runInstall(server, state, job, fetcher, metadataFetcher,
                    modsDir, stagingRoot);
            case ModMutateJob.KIND_QUARANTINE -> runQuarantine(server, state, job, modsDir, backupsDir);
            case ModMutateJob.KIND_UNDO -> runUndo(server, state, job, modsDir, backupsDir);
            default -> failJob(state, job, "unknown_kind", "Unknown mutate job kind: " + kind, false);
        }
    }

    private static void runSwap(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher,
            Path modsDir,
            Path backupsDir,
            Path stagingRoot) throws Exception {
        StageOutcome staged = stageOneSwap(server, state, job, null, fetcher, metadataFetcher, modsDir, stagingRoot);
        if (!staged.ok()) {
            failJob(state, job, staged.errorCode(), staged.message(), staged.retryable());
            return;
        }
        if (stopAsked()) {
            failStopped(state, job);
            return;
        }

        job.transition(ModMutateJob.STATE_CHECKING);
        state.updateMutateJob(job);
        RequirementsOutcome reqCheck = checkStagedRequirements(server, List.of(staged.staged()), metadataFetcher);
        if (!reqCheck.ok()) {
            job.update(j -> {
                j.requirements_problems = reqCheck.problems();
                j.suggested_additions = reqCheck.suggestions();
            });
            failJob(state, job, REQUIREMENTS_UNMET, reqCheck.summary(), false);
            return;
        }

        job.transition(ModMutateJob.STATE_BACKING_UP);
        state.updateMutateJob(job);
        job.transition(ModMutateJob.STATE_APPLYING);
        state.updateMutateJob(job);

        if (stopAsked()) {
            failStopped(state, job);
            return;
        }
        SwapOutcome outcome = applyStagedSwap(state, job, staged.staged(), modsDir, backupsDir);
        if (outcome.ok()) {
            job.update(j -> {
                j.backup_id = outcome.backupId();
                j.jar_basename = outcome.jarBasename();
                j.transition(ModMutateJob.STATE_DONE);
            });
            state.updateMutateJob(job);
            recordRestartNudge(server, outcome.jarBasename());
            recordWatchtowerHistory(server, "update", job, List.of(historyItem(
                    "updated", job.mod_id, outcome.jarBasename(), staged.staged().liveJar(),
                    staged.staged().targetVersion(), null, outcome.backupId())));
            refreshJarMetadataCache(server, "mutate_swap");
        } else {
            failJob(state, job, outcome.errorCode(), outcome.message(), outcome.retryable());
        }
    }

    private static void runBatch(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher,
            Path modsDir,
            Path backupsDir,
            Path stagingRoot) throws Exception {
        boolean continueOnFailure = Boolean.TRUE.equals(job.continue_on_failure);
        String lastError = null;
        String lastCode = null;
        boolean lastRetryable = false;

        if (job.steps == null || job.steps.isEmpty()) {
            failJob(state, job, "empty_batch", "Batch has no steps", false);
            return;
        }

        job.transition(ModMutateJob.STATE_FETCHING);
        state.updateMutateJob(job);

        List<StagedBatchStep> stagedSteps = new ArrayList<>();
        boolean stageFailed = false;
        for (int i = 0; i < job.steps.size(); i++) {
            ModMutateJob.Step step = job.steps.get(i);
            if (stopAsked()) {
                cancelStepsNotDone(job);
                failStopped(state, job);
                return;
            }
            Path stepStaging = stagingRoot.resolve("step-" + i).normalize();
            StageOutcome stageOutcome;
            try {
                stageOutcome = stageOneSwap(server, state, job, step, fetcher, metadataFetcher, modsDir, stepStaging);
            } catch (OutboundRefused e) {
                String plain = Internet.plainReason(e);
                cancelStepsNotDone(job, "turned_off", plain);
                failJob(state, job, "turned_off", plain, false);
                return;
            }
            if (stageOutcome.ok()) {
                stagedSteps.add(new StagedBatchStep(step, stageOutcome.staged()));
            } else {
                stageFailed = true;
                job.update(j -> {
                    step.state = ModMutateJob.STATE_FAILED;
                    step.error = stageOutcome.message();
                    step.error_code = stageOutcome.errorCode();
                });
                lastError = stageOutcome.message();
                lastCode = stageOutcome.errorCode();
                lastRetryable = stageOutcome.retryable();
                if (!continueOnFailure) {
                    final int after = i + 1;
                    job.update(jb -> {
                        for (int j = after; j < jb.steps.size(); j++) {
                            ModMutateJob.Step rest = jb.steps.get(j);
                            if (!ModMutateJob.STATE_FAILED.equals(rest.state)
                                    && !ModMutateJob.STATE_CANCELLED.equals(rest.state)) {
                                rest.state = ModMutateJob.STATE_CANCELLED;
                                rest.error = "Skipped after earlier failure";
                                rest.error_code = "aborted";
                            }
                        }
                    });
                    failJob(state, job, lastCode != null ? lastCode : "batch_failed",
                            lastError != null ? lastError : "Batch failed", lastRetryable);
                    return;
                }
            }
            state.updateMutateJob(job);
        }

        if (stagedSteps.isEmpty()) {
            failJob(state, job, lastCode != null ? lastCode : "batch_failed",
                    lastError != null ? lastError : "Batch failed", lastRetryable);
            return;
        }

        if (stopAsked()) {
            cancelStepsNotDone(job);
            failStopped(state, job);
            return;
        }

        job.transition(ModMutateJob.STATE_VERIFYING);
        job.transition(ModMutateJob.STATE_CHECKING);
        job.update(j -> {
            for (StagedBatchStep s : stagedSteps) {
                s.step().state = ModMutateJob.STATE_CHECKING;
            }
        });
        state.updateMutateJob(job);

        List<StagedSwap> allStaged = stagedSteps.stream().map(StagedBatchStep::staged).toList();
        RequirementsOutcome reqCheck = checkStagedRequirements(server, allStaged, metadataFetcher);
        if (!reqCheck.ok()) {
            Map<String, List<String>> messagesBySource = new HashMap<>();
            for (ModMutateJob.RequirementProblem p : reqCheck.problems()) {
                if (p.source_mod_id != null && !p.source_mod_id.isBlank()) {
                    messagesBySource
                            .computeIfAbsent(p.source_mod_id.trim().toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                            .add(p.message);
                }
            }
            job.update(j -> {
                j.requirements_problems = reqCheck.problems();
                j.suggested_additions = reqCheck.suggestions();
                for (StagedBatchStep s : stagedSteps) {
                    ModMutateJob.Step step = s.step();
                    String key = step.mod_id != null ? step.mod_id.trim().toLowerCase(Locale.ROOT) : "";
                    List<String> ownErrors = messagesBySource.get(key);
                    if (ownErrors != null && !ownErrors.isEmpty()) {
                        step.state = ModMutateJob.STATE_FAILED;
                        step.error_code = REQUIREMENTS_UNMET;
                        step.error = String.join(" ", ownErrors);
                    } else {
                        step.state = ModMutateJob.STATE_CANCELLED;
                        step.error_code = REQUIREMENTS_UNMET;
                        step.error = "Stopped because another mod in this batch has unmet requirements.";
                    }
                }
            });
            failJob(state, job, REQUIREMENTS_UNMET, reqCheck.summary(), false);
            return;
        }

        if (stopAsked()) {
            cancelStepsNotDone(job);
            failStopped(state, job);
            return;
        }

        job.transition(ModMutateJob.STATE_BACKING_UP);
        state.updateMutateJob(job);
        job.transition(ModMutateJob.STATE_APPLYING);
        state.updateMutateJob(job);

        boolean anyOk = false;
        boolean anyFail = stageFailed;
        boolean stopped = false;
        List<JsonObject> batchHistoryItems = new ArrayList<>();
        for (int i = 0; i < stagedSteps.size(); i++) {
            StagedBatchStep entry = stagedSteps.get(i);
            ModMutateJob.Step step = entry.step();
            if (stopAsked()) {
                cancelStepsNotDone(job);
                stopped = true;
                break;
            }
            job.update(j -> step.state = ModMutateJob.STATE_BACKING_UP);
            state.updateMutateJob(job);
            job.update(j -> step.state = ModMutateJob.STATE_APPLYING);
            state.updateMutateJob(job);

            SwapOutcome outcome = applyStagedSwap(state, job, entry.staged(), modsDir, backupsDir);
            if (outcome.ok()) {
                anyOk = true;
                job.update(j -> {
                    step.state = ModMutateJob.STATE_DONE;
                    step.backup_id = outcome.backupId();
                    step.error = null;
                    step.error_code = null;
                });
                recordRestartNudge(server, outcome.jarBasename());
                batchHistoryItems.add(historyItem(
                        "updated",
                        step.mod_id,
                        outcome.jarBasename(),
                        entry.staged().liveJar(),
                        entry.staged().targetVersion(),
                        null,
                        outcome.backupId()));
            } else {
                anyFail = true;
                job.update(j -> {
                    step.state = ModMutateJob.STATE_FAILED;
                    step.error = outcome.message();
                    step.error_code = outcome.errorCode();
                });
                lastError = outcome.message();
                lastCode = outcome.errorCode();
                lastRetryable = outcome.retryable();
                if (!continueOnFailure) {
                    final int after = i + 1;
                    job.update(jb -> {
                        for (int k = after; k < stagedSteps.size(); k++) {
                            ModMutateJob.Step rest = stagedSteps.get(k).step();
                            if (!ModMutateJob.STATE_DONE.equals(rest.state)
                                    && !ModMutateJob.STATE_FAILED.equals(rest.state)) {
                                rest.state = ModMutateJob.STATE_CANCELLED;
                                rest.error = "Skipped after earlier failure";
                                rest.error_code = "aborted";
                            }
                        }
                    });
                    break;
                }
            }
            state.updateMutateJob(job);
        }

        if (stopped) {
            if (anyOk) {
                recordWatchtowerHistory(server, "batch_update", job, batchHistoryItems);
                refreshJarMetadataCache(server, "mutate_batch");
            }
            failStopped(state, job);
            return;
        }
        if (anyFail && !anyOk) {
            failJob(state, job, lastCode != null ? lastCode : "batch_failed",
                    lastError != null ? lastError : "Batch failed", lastRetryable);
        } else if (anyFail) {
            int failed = 0;
            int ok = 0;
            for (ModMutateJob.Step s : job.steps) {
                if (ModMutateJob.STATE_DONE.equals(s.state)) {
                    ok++;
                } else if (ModMutateJob.STATE_FAILED.equals(s.state)) {
                    failed++;
                }
            }
            failJob(state, job, "batch_partial",
                    "Batch finished with " + ok + " applied and " + failed + " failed"
                            + (lastError != null ? ": " + lastError : ""),
                    lastRetryable);
            if (!batchHistoryItems.isEmpty()) {
                recordWatchtowerHistory(server, "batch_update", job, batchHistoryItems);
            }
            refreshJarMetadataCache(server, "mutate_batch");
        } else {
            job.transition(ModMutateJob.STATE_DONE);
            state.updateMutateJob(job);
            recordWatchtowerHistory(server, "batch_update", job, batchHistoryItems);
            refreshJarMetadataCache(server, "mutate_batch");
        }
    }

    private static void runInstall(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher,
            Path modsDir,
            Path stagingRoot) throws Exception {
        String live = resolveLiveJarBasename(server.serverDirectory(), job.mod_id, job.jar_basename);
        if (live != null) {
            failJob(state, job, "already_installed",
                    "Mod already has a jar in mods/: " + live, false);
            return;
        }

        if (job.project_id == null || job.project_id.isBlank()) {
            failJob(state, job, "missing_project", "modrinth_project_id required", false);
            return;
        }
        JsonObject installVersion = fetchVersionJson(job.version_id, job.project_id, metadataFetcher);
        PrimaryFile primary = installVersion != null ? pickPrimaryFile(installVersion) : null;
        if (primary == null) {
            failJob(state, job, "version_not_found",
                    "Modrinth version not found, has no file, or does not belong to this project", true);
            return;
        }
        String installWrongPlatform = platformMismatch(installVersion, serverPlatform(server));
        if (installWrongPlatform != null) {
            failJob(state, job, WRONG_PLATFORM, installWrongPlatform, false);
            return;
        }
        if (job.expected_sha512 != null && !job.expected_sha512.isBlank()
                && !job.expected_sha512.equalsIgnoreCase(primary.sha512())) {
            failJob(state, job, "hash_mismatch",
                    "Expected hash does not match Modrinth primary file", false);
            return;
        }

        job.transition(ModMutateJob.STATE_FETCHING);
        state.updateMutateJob(job);
        Files.createDirectories(stagingRoot);
        ModrinthFileFetcher.Result fetched = fetcher.fetchAndVerify(
                URI.create(primary.url()),
                stagingRoot,
                primary.filename(),
                primary.sha512());
        if (!fetched.ok()) {
            failJob(state, job, fetched.errorCode(), fetched.message(),
                    "download_failed".equals(fetched.errorCode()) || "interrupted".equals(fetched.errorCode()));
            return;
        }

        job.transition(ModMutateJob.STATE_VERIFYING);
        state.updateMutateJob(job);
        job.transition(ModMutateJob.STATE_APPLYING);
        state.updateMutateJob(job);

        String basename = ModJarPaths.safeSegment(primary.filename());
        if (basename == null) {
            failJob(state, job, "invalid_filename", "Modrinth filename is not a safe jar name", false);
            return;
        }
        Path dest = ModJarPaths.resolveTopLevelJar(modsDir, basename);
        if (dest == null) {
            failJob(state, job, "invalid_filename", "Install path rejected", false);
            return;
        }
        var destAllowed = Mutations.allowed(dest, modsDir);
        if (!destAllowed.ok()) {
            failJob(state, job, "not_allowed", destAllowed.message(), false);
            return;
        }
        if (Files.exists(dest)) {
            failJob(state, job, "already_installed", "A jar with that name already exists in mods/", false);
            return;
        }
        if (stopAsked()) {
            failStopped(state, job);
            return;
        }
        Files.createDirectories(modsDir);
        Path staged = fetched.file().path();
        wholeStep(state, () -> {
            SafeFiles.copy(staged, dest, Durability.SYNC);
            return null;
        });

        job.update(j -> {
            j.jar_basename = basename;
            j.backup_id = null; // install has no prior jar to back up
            j.expected_sha512 = primary.sha512();
            j.transition(ModMutateJob.STATE_DONE);
        });
        state.updateMutateJob(job);
        recordRestartNudge(server, basename);
        recordWatchtowerHistory(server, "install", job, List.of(historyItem(
                "added", job.mod_id, basename, null, primary.versionNumber(), null, null)));
        refreshJarMetadataCache(server, "mutate_install");
        ModRuntime.logger().info("[Watchtower] Installed mod {} as {} (job {})",
                job.mod_id, basename, job.id);
    }

    private static void runQuarantine(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            Path modsDir,
            Path backupsDir) throws Exception {
        String jar = resolveLiveJarBasename(server.serverDirectory(), job.mod_id, job.jar_basename);
        if (jar == null) {
            failJob(state, job, "not_found", "No live jar found for mod", false);
            return;
        }
        var allowed = Mutations.allowed(modsDir.resolve(jar), modsDir);
        if (!allowed.ok()) {
            failJob(state, job, "not_allowed", allowed.message(), false);
            return;
        }
        job.update(j -> j.jar_basename = jar);
        job.transition(ModMutateJob.STATE_BACKING_UP);
        state.updateMutateJob(job);
        job.transition(ModMutateJob.STATE_APPLYING);
        state.updateMutateJob(job);

        if (stopAsked()) {
            failStopped(state, job);
            return;
        }
        ModJarSwap.Result result = wholeStep(state, () -> ModJarSwap.quarantine(
                modsDir, backupsDir, job.mod_id, jar,
                new ModJarSwap.SwapMeta(null, "quarantined", job.id, job.actor_id, job.actor_name, null)));
        if (!result.ok()) {
            failJob(state, job, result.errorCode(), result.message(), false);
            return;
        }
        job.update(j -> {
            j.backup_id = result.backupId();
            j.transition(ModMutateJob.STATE_DONE);
        });
        state.updateMutateJob(job);
        recordRestartNudge(server, jar);
        recordWatchtowerHistory(server, "quarantine", job, List.of(historyItem(
                "quarantined", job.mod_id, null, jar, null, null, result.backupId())));
        refreshJarMetadataCache(server, "mutate_quarantine");
    }

    private static void runUndo(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            Path modsDir,
            Path backupsDir) throws Exception {
        job.transition(ModMutateJob.STATE_APPLYING);
        state.updateMutateJob(job);

        ModJarSwap.Result result;
        if (stopAsked()) {
            failStopped(state, job);
            return;
        }
        if (job.backup_id != null && !job.backup_id.isBlank()) {
            String backupId = job.backup_id;
            result = wholeStep(state, () -> ModJarSwap.undo(modsDir, backupsDir, backupId));
        } else if (job.mod_id != null && !job.mod_id.isBlank()) {
            String modId = job.mod_id;
            result = wholeStep(state, () -> ModJarSwap.undoLatest(modsDir, backupsDir, modId));
        } else {
            failJob(state, job, "invalid_undo", "Provide backup_id or mod_id", false);
            return;
        }
        if (!result.ok()) {
            failJob(state, job, result.errorCode(), result.message(), false);
            return;
        }
        job.update(j -> {
            j.backup_id = result.backupId();
            j.jar_basename = result.jarBasename();
            j.transition(ModMutateJob.STATE_DONE);
        });
        state.updateMutateJob(job);
        recordRestartNudge(server, result.jarBasename());
        recordWatchtowerHistory(server, "undo", job, List.of(historyItem(
                "restored", job.mod_id, result.jarBasename(), null, null, null, result.backupId())));
        refreshJarMetadataCache(server, "mutate_undo");
    }

    private record SwapOutcome(
            boolean ok, String backupId, String jarBasename, String errorCode, String message, boolean retryable) {
        static SwapOutcome success(String backupId, String jar) {
            return new SwapOutcome(true, backupId, jar, null, null, false);
        }

        static SwapOutcome fail(String code, String message, boolean retryable) {
            return new SwapOutcome(false, null, null, code, message, retryable);
        }
    }

    private record StagedSwap(
            String modId,
            String versionId,
            String liveJar,
            String targetVersion,
            String stagingFilename,
            Path stagedPath) {
    }

    private record StagedBatchStep(ModMutateJob.Step step, StagedSwap staged) {
    }

    private record StageOutcome(boolean ok, StagedSwap staged, String errorCode, String message, boolean retryable) {
        static StageOutcome success(StagedSwap staged) {
            return new StageOutcome(true, staged, null, null, false);
        }

        static StageOutcome fail(String code, String message, boolean retryable) {
            return new StageOutcome(false, null, code, message, retryable);
        }
    }

    private record RequirementsOutcome(
            boolean ok,
            List<ModMutateJob.RequirementProblem> problems,
            List<ModMutateJob.SuggestedAddition> suggestions,
            String summary) {
    }

    private static StageOutcome stageOneSwap(
            ServerContext server,
            WatchtowerRuntimeState state,
            ModMutateJob job,
            ModMutateJob.Step step,
            ModrinthFileFetcher fetcher,
            VersionMetadataFetcher metadataFetcher,
            Path modsDir,
            Path stagingRoot) throws Exception {
        String modId = step != null ? step.mod_id : job.mod_id;
        String jarHint = step != null ? step.jar_basename : job.jar_basename;
        String versionId = step != null ? step.version_id : job.version_id;
        String projectId = step != null ? step.project_id : job.project_id;
        String expectedSha = step != null ? step.expected_sha512 : job.expected_sha512;
        boolean batchStep = step != null;

        if (versionId == null || versionId.isBlank()) {
            return StageOutcome.fail("missing_version", "modrinth_version_id required", false);
        }
        if (projectId == null || projectId.isBlank()) {
            // Resolve from ops-cache when client omitted it
            projectId = resolveProjectId(server.serverDirectory(), modId);
        }
        if (projectId == null || projectId.isBlank()) {
            return StageOutcome.fail("missing_project", "modrinth_project_id required", false);
        }

        String liveJar = resolveLiveJarBasename(server.serverDirectory(), modId, jarHint);
        if (liveJar == null) {
            return StageOutcome.fail("not_found",
                    "No live jar found for mod " + (modId != null ? modId : ""), false);
        }
        var liveAllowed = Mutations.allowed(modsDir.resolve(liveJar), modsDir);
        if (!liveAllowed.ok()) {
            return StageOutcome.fail("not_allowed", liveAllowed.message(), false);
        }
        if (batchStep) {
            job.update(j -> {
                step.jar_basename = liveJar;
                step.state = ModMutateJob.STATE_FETCHING;
            });
        } else {
            job.update(j -> j.jar_basename = liveJar);
            job.transition(ModMutateJob.STATE_FETCHING);
        }
        state.updateMutateJob(job);

        JsonObject version = fetchVersionJson(versionId, projectId, metadataFetcher);
        PrimaryFile primary = version != null ? pickPrimaryFile(version) : null;
        if (primary == null) {
            return StageOutcome.fail("version_not_found",
                    "Modrinth version not found, has no file, or does not belong to this project", true);
        }
        String wrongPlatform = platformMismatch(version, serverPlatform(server));
        if (wrongPlatform != null) {
            return StageOutcome.fail(WRONG_PLATFORM, wrongPlatform, false);
        }
        String sha = (expectedSha != null && !expectedSha.isBlank()) ? expectedSha.trim() : primary.sha512();
        if (sha == null || sha.isBlank()) {
            return StageOutcome.fail("missing_hash", "Modrinth file has no sha512", false);
        }
        if (expectedSha != null && !expectedSha.isBlank()
                && !expectedSha.equalsIgnoreCase(primary.sha512())) {
            return StageOutcome.fail("hash_mismatch",
                    "Expected hash does not match Modrinth primary file", false);
        }

        Files.createDirectories(stagingRoot);
        ModrinthFileFetcher.Result fetched = fetcher.fetchAndVerify(
                URI.create(primary.url()),
                stagingRoot,
                primary.filename(),
                sha);
        if (!fetched.ok()) {
            boolean retryable = "download_failed".equals(fetched.errorCode())
                    || "interrupted".equals(fetched.errorCode());
            return StageOutcome.fail(fetched.errorCode(), fetched.message(), retryable);
        }

        if (batchStep) {
            job.update(j -> step.state = ModMutateJob.STATE_VERIFYING);
        } else {
            job.transition(ModMutateJob.STATE_VERIFYING);
        }
        state.updateMutateJob(job);
        String otherMod = otherModMessage(fetched.file().path(), modId);
        if (otherMod != null) {
            Files.deleteIfExists(fetched.file().path());
            return StageOutcome.fail(WRONG_MOD, otherMod, false);
        }
        return StageOutcome.success(new StagedSwap(
                modId, versionId, liveJar, primary.versionNumber(), primary.filename(), fetched.file().path()));
    }

    private static SwapOutcome applyStagedSwap(
            WatchtowerRuntimeState state,
            ModMutateJob job,
            StagedSwap staged,
            Path modsDir,
            Path backupsDir) throws Exception {
        if (stopAsked()) {
            return SwapOutcome.fail("server_stopped", WatchtowerRuntimeState.STOPPED_MESSAGE, true);
        }
        ModJarSwap.Result applied = wholeStep(state, () -> ModJarSwap.applySwap(
                modsDir,
                backupsDir,
                staged.stagedPath(),
                staged.modId(),
                staged.liveJar(),
                new ModJarSwap.SwapMeta(
                        null,
                        staged.targetVersion(),
                        job.id,
                        job.actor_id,
                        job.actor_name,
                        staged.stagingFilename())));
        if (!applied.ok()) {
            return SwapOutcome.fail(applied.errorCode(), applied.message(), false);
        }
        return SwapOutcome.success(applied.backupId(), applied.jarBasename());
    }

    private static RequirementsOutcome checkStagedRequirements(
            ServerContext server,
            List<StagedSwap> stagedSwaps,
            VersionMetadataFetcher metadataFetcher) {
        Path serverDir = server.serverDirectory();
        List<ModJarMetadataReader.ModEntry> installed = ModJarMetadataReader.readFromModsDir(serverDir.toString());
        Map<String, String> runningFallback = loadRunningVersionsFallback(serverDir);
        ServerPlatform platform = serverPlatform(server);
        String mcVersion = platform.minecraftVersion() != null ? platform.minecraftVersion() : server.minecraftVersion();
        String neoVersion = server.loaderVersion();
        ModUpdateRequirementsChecker.RuntimeVersions runtime =
                ModUpdateRequirementsChecker.RuntimeVersions.of(mcVersion, neoVersion);

        List<ModUpdateRequirementsChecker.StagedUpdate> stagedUpdates = new ArrayList<>();
        Path watchtowerDir = WatchtowerPaths.watchtowerRoot(serverDir);
        for (StagedSwap s : stagedSwaps) {
            recordStagedRequirements(watchtowerDir, s);
            stagedUpdates.add(new ModUpdateRequirementsChecker.StagedUpdate(
                    s.modId(), s.modId(), s.liveJar(), s.targetVersion(), s.stagedPath()));
        }

        ModUpdateRequirementsChecker.CheckResult res =
                ModUpdateRequirementsChecker.check(installed, stagedUpdates, runtime, runningFallback);
        if (res.ok()) {
            return new RequirementsOutcome(true, List.of(), List.of(), null);
        }

        List<ModMutateJob.RequirementProblem> problems = new ArrayList<>();
        for (ModUpdateRequirementsChecker.Problem p : res.problems()) {
            ModMutateJob.RequirementProblem jp = new ModMutateJob.RequirementProblem();
            jp.kind = p.kind();
            jp.source_mod_id = p.sourceModId();
            jp.source_name = p.sourceDisplay();
            jp.source_version = p.sourceVersion();
            jp.target_mod_id = p.targetModId();
            jp.target_name = p.targetDisplay();
            jp.required_range = p.requiredRange();
            jp.installed_version = p.installedVersion();
            jp.message = p.message();
            problems.add(jp);
        }

        List<ModMutateJob.SuggestedAddition> suggestions =
                resolveSuggestedAdditions(server, installed, res.problems(), metadataFetcher);
        String summary = "The update plan changed. Check for updates again.";
        return new RequirementsOutcome(false, problems, suggestions, summary);
    }

    private static void recordStagedRequirements(Path watchtowerDir, StagedSwap staged) {
        if (watchtowerDir == null || staged == null
                || staged.versionId() == null || staged.versionId().isBlank()
                || staged.stagedPath() == null) {
            return;
        }
        List<ModJarMetadataReader.ModEntry> entries = ModJarMetadataReader.readJar(staged.stagedPath());
        if (entries.isEmpty()) {
            return;
        }
        ModJarMetadataReader.ModEntry chosen = entries.get(0);
        if (staged.modId() != null && !staged.modId().isBlank()) {
            for (ModJarMetadataReader.ModEntry entry : entries) {
                if (entry != null && staged.modId().equalsIgnoreCase(entry.id())) {
                    chosen = entry;
                    break;
                }
            }
        }
        ModVersionRequirementsCache.record(watchtowerDir, staged.versionId(), chosen);
    }

    private static List<ModMutateJob.SuggestedAddition> resolveSuggestedAdditions(
            ServerContext server,
            List<ModJarMetadataReader.ModEntry> installed,
            List<ModUpdateRequirementsChecker.Problem> problems,
            VersionMetadataFetcher metadataFetcher) {
        if (server == null || problems == null || problems.isEmpty()) {
            return List.of();
        }
        Path serverDir = server.serverDirectory();
        Map<String, List<String>> rangesByTarget = new LinkedHashMap<>();
        Map<String, Set<String>> neededByTarget = new LinkedHashMap<>();
        Map<String, String> displayByTarget = new LinkedHashMap<>();
        Map<String, String> installedVerByTarget = new LinkedHashMap<>();

        for (ModUpdateRequirementsChecker.Problem p : problems) {
            if (!ModUpdateRequirementsChecker.KIND_VERSION_OUT_OF_RANGE.equals(p.kind())) {
                continue;
            }
            if (p.targetModId() == null || p.targetModId().isBlank()
                    || p.requiredRange() == null || p.requiredRange().isBlank()) {
                continue;
            }
            String key = p.targetModId().trim().toLowerCase(Locale.ROOT);
            rangesByTarget.computeIfAbsent(key, k -> new ArrayList<>()).add(p.requiredRange());
            neededByTarget.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(p.sourceDisplay());
            displayByTarget.putIfAbsent(key, p.targetDisplay());
            installedVerByTarget.putIfAbsent(key, p.installedVersion());
        }
        if (rangesByTarget.isEmpty()) {
            return List.of();
        }

        ReportConfig config;
        try {
            config = ModReportConfig.forServer(server);
        } catch (IOException e) {
            config = ReportConfig.builder().build();
        }
        JsonObject facts = ModrinthScanJob.loadFactsForLookup(
                serverDir.toString(), config, WatchtowerPaths.reportDir(serverDir), null);

        List<ModMutateJob.SuggestedAddition> out = new ArrayList<>();
        for (var entry : rangesByTarget.entrySet()) {
            String targetId = entry.getKey();
            List<String> ranges = entry.getValue();
            String projectId = resolveProjectId(serverDir, targetId);
            String liveJar = resolveLiveJarBasename(serverDir, targetId, null);
            if (projectId == null || projectId.isBlank() || liveJar == null || liveJar.isBlank()) {
                continue;
            }
            CandidateVersion chosen = findFittingVersion(
                    serverDir, targetId, projectId, ranges, config, facts, metadataFetcher);
            if (chosen == null) {
                continue;
            }
            ModMutateJob.SuggestedAddition add = new ModMutateJob.SuggestedAddition();
            add.mod_id = targetId;
            add.display_name = displayByTarget.getOrDefault(targetId, targetId);
            add.jar_basename = liveJar;
            add.current_version = installedVerByTarget.getOrDefault(targetId,
                    installedVersionOf(installed, targetId));
            add.project_id = projectId;
            add.version_id = chosen.versionId();
            add.version_number = chosen.versionNumber();
            add.impact_fingerprint = ModMutateHttp.expectedFingerprintFor(serverDir, targetId, chosen.versionId());
            add.needed_by = List.copyOf(neededByTarget.getOrDefault(targetId, Set.of()));
            out.add(add);
        }
        return out;
    }

    private record CandidateVersion(String versionId, String versionNumber) {
    }

    private static CandidateVersion findFittingVersion(
            Path serverDir,
            String modId,
            String projectId,
            List<String> ranges,
            ReportConfig config,
            JsonObject facts,
            VersionMetadataFetcher metadataFetcher) {
        if (metadataFetcher != null) {
            try {
                JsonArray versions = fetchProjectVersions(projectId, config, serverDir, facts, metadataFetcher);
                for (JsonElement el : versions) {
                    if (el == null || !el.isJsonObject()) {
                        continue;
                    }
                    JsonObject v = el.getAsJsonObject();
                    String id = firstStr(v, "id", "version_id");
                    String ver = Json.str(v, "version_number", null);
                    if (id != null && ver != null && pickPrimaryFile(v) != null && satisfiesAll(ver, ranges)) {
                        return new CandidateVersion(id, ver);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException ignored) {
                // Fall back to cached scan update row if Modrinth cannot be reached.
            }
        }
        return findFittingVersionFromScan(serverDir, modId, ranges);
    }

    private static CandidateVersion findFittingVersionFromScan(Path serverDir, String modId, List<String> ranges) {
        try {
            JsonObject root = StorageHandles.opsStoreForServer(serverDir).readDocument();
            JsonArray updates = ModMutateHttp.liveUpdateRows(root);
            if (updates == null) {
                return null;
            }
            for (JsonElement el : updates) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject u = el.getAsJsonObject();
                String id = firstStr(u, "mod_id", "id");
                if (id == null || !modId.equalsIgnoreCase(id)) {
                    continue;
                }
                String verId = firstStr(u, "compatible_version_id", "modrinth_compatible_version_id", "version_id");
                String verNum = Json.str(u, "latest_compatible", null);
                if (verId != null && verNum != null && satisfiesAll(verNum, ranges)) {
                    return new CandidateVersion(verId, verNum);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean satisfiesAll(String version, List<String> ranges) {
        for (String range : ranges) {
            if (!ModDependencyRange.YES.equals(ModDependencyRange.verdict(range, version))) {
                return false;
            }
        }
        return true;
    }

    private static String installedVersionOf(List<ModJarMetadataReader.ModEntry> installed, String modId) {
        if (installed == null) {
            return null;
        }
        for (ModJarMetadataReader.ModEntry e : installed) {
            if (e != null && e.id() != null && modId.equalsIgnoreCase(e.id())) {
                return e.version();
            }
        }
        return null;
    }

    private static Map<String, String> loadRunningVersionsFallback(Path serverDir) {
        Map<String, String> out = new HashMap<>();
        try {
            JsonObject root = StorageHandles.opsStoreForServer(serverDir).readDocument();
            JsonArray mods = findModsArray(root);
            if (mods == null) {
                return out;
            }
            for (JsonElement el : mods) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject m = el.getAsJsonObject();
                String id = firstStr(m, "id", "mod_id");
                String ver = Json.str(m, "version", null);
                if (id == null || id.isBlank()) {
                    continue;
                }
                // Every running mod is listed, with "?" when its version is not known, so the
                // requirements check counts it as installed.
                boolean known = ver != null && !ver.isBlank() && !"?".equals(ver.trim());
                out.putIfAbsent(id.trim().toLowerCase(Locale.ROOT), known ? ver.trim() : "?");
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static PrimaryFile fetchPrimaryFile(
            String versionId,
            String expectedProjectId,
            String expectedSha512Ignored,
            VersionMetadataFetcher metadataFetcher) throws IOException, InterruptedException {
        return pickPrimaryFile(fetchVersionJson(versionId, expectedProjectId, metadataFetcher));
    }

    /** One Modrinth version, or null when it is missing or belongs to another project. */
    static JsonObject fetchVersionJson(
            String versionId,
            String expectedProjectId,
            VersionMetadataFetcher metadataFetcher) throws IOException, InterruptedException {
        if (versionId == null || versionId.isBlank() || metadataFetcher == null) {
            return null;
        }
        String body = metadataFetcher.getJson(VERSION_URL + versionId.trim());
        if (body == null || body.isBlank()) {
            return null;
        }
        JsonElement parsed = JsonParser.parseString(body);
        if (!parsed.isJsonObject()) {
            return null;
        }
        JsonObject version = parsed.getAsJsonObject();
        if (expectedProjectId != null && !expectedProjectId.isBlank()) {
            String actualProject = Json.str(version, "project_id", null);
            if (actualProject == null || !expectedProjectId.trim().equalsIgnoreCase(actualProject.trim())) {
                return null;
            }
        }
        return version;
    }

    /** Error code when the downloaded jar is not the mod it replaces. */
    static final String WRONG_MOD = "wrong_mod";

    /**
     * Null when the downloaded jar declares {@code modId}; otherwise the reason in plain words. A version picked by a
     * slug or name match, or a crafted request, could name another mod's file, so a swap reads the new jar's mod
     * ids before anything is applied. With no installed id there is nothing to compare (an install of a new mod).
     */
    static String otherModMessage(Path newJar, String modId) {
        if (modId == null || modId.isBlank()) {
            return null;
        }
        java.util.Set<String> ids = dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader.modIdsIn(newJar);
        if (ids.contains(modId.trim().toLowerCase(java.util.Locale.ROOT))) {
            return null;
        }
        String found = ids.isEmpty() ? "no mod id WatchTower can read" : "the mod id " + String.join(", ", ids);
        return "The downloaded file is not " + modId.trim() + ": it has " + found + ". Nothing was changed.";
    }

    /** Error code when a version is built for another loader or Minecraft version. */
    static final String WRONG_PLATFORM = "wrong_platform";

    /** The loader and Minecraft version the version list filters on; Minecraft is null when unknown. */
    record ServerPlatform(String loader, String minecraftVersion) {
    }

    /** Same values {@link #fetchProjectVersions} filters on: the loader from config, Minecraft from the facts. */
    static ServerPlatform serverPlatform(ServerContext server) {
        Path dir = server != null ? server.serverDirectory() : null;
        ReportConfig config;
        try {
            config = server != null ? ModReportConfig.forServer(server) : ReportConfig.builder().build();
        } catch (IOException e) {
            config = ReportConfig.builder().build();
        }
        JsonObject facts = null;
        if (dir != null) {
            facts = ModrinthScanJob.loadFactsForLookup(dir.toString(), config, WatchtowerPaths.reportDir(dir), null);
        }
        String loader = ModrinthLookupService.normalizeLoader(config.loader());
        String mc = ModrinthLookupService.resolveMinecraftVersion(facts, dir != null ? dir.toString() : null);
        return new ServerPlatform(loader, mc == null || mc.isBlank() ? null : mc);
    }

    /**
     * Null when {@code version} lists the server's loader and its Minecraft version; otherwise the reason in plain
     * words. The version list offers only matching versions unless the owner asks for all of them, and a crafted
     * request could name any version id, so every download and swap checks again before anything is fetched. When
     * the server's loader or Minecraft version is unknown nothing can be checked, so the answer is no.
     */
    static String platformMismatch(JsonObject version, ServerPlatform platform) {
        if (platform == null || platform.loader() == null || platform.loader().isBlank()
                || platform.minecraftVersion() == null) {
            return "WatchTower cannot tell which loader and Minecraft version this server runs, so it cannot check "
                    + "that this version fits. Nothing was changed.";
        }
        boolean loaderOk = lists(version, "loaders", platform.loader());
        boolean mcOk = lists(version, "game_versions", platform.minecraftVersion());
        if (loaderOk && mcOk) {
            return null;
        }
        String server = ModrinthLookupService.loaderDisplayName(platform.loader())
                + (platform.minecraftVersion() != null ? " " + platform.minecraftVersion() : "");
        return "This version is not built for " + server + ", which this server runs. Nothing was changed.";
    }

    private static boolean lists(JsonObject version, String key, String wanted) {
        if (version == null || wanted == null || !version.has(key) || !version.get(key).isJsonArray()) {
            return false;
        }
        for (JsonElement el : version.getAsJsonArray(key)) {
            if (el != null && el.isJsonPrimitive() && wanted.equalsIgnoreCase(el.getAsString().trim())) {
                return true;
            }
        }
        return false;
    }

    static PrimaryFile pickPrimaryFile(JsonObject version) {
        if (version == null || !version.has("files") || !version.get("files").isJsonArray()) {
            return null;
        }
        JsonArray files = version.getAsJsonArray("files");
        JsonObject chosen = null;
        for (JsonElement el : files) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject f = el.getAsJsonObject();
            if (f.has("primary") && f.get("primary").getAsBoolean()) {
                chosen = f;
                break;
            }
            if (chosen == null) {
                chosen = f;
            }
        }
        if (chosen == null) {
            return null;
        }
        String url = Json.str(chosen, "url", null);
        String filename = Json.str(chosen, "filename", null);
        String sha512 = null;
        if (chosen.has("hashes") && chosen.get("hashes").isJsonObject()) {
            sha512 = Json.str(chosen.getAsJsonObject("hashes"), "sha512", null);
        }
        if (url == null || filename == null || sha512 == null) {
            return null;
        }
        return new PrimaryFile(url, filename, sha512, Json.str(version, "version_number", null));
    }

    /**
     * List compatible Modrinth versions for a project (loader + MC from platform / config).
     */
    public static JsonArray fetchProjectVersions(
            String projectId,
            ReportConfig config,
            Path serverDir,
            VersionMetadataFetcher metadataFetcher) throws IOException, InterruptedException {
        JsonObject facts = serverDir == null ? null
                : ModrinthScanJob.loadFactsForLookup(serverDir.toString(), config,
                        WatchtowerPaths.reportDir(serverDir), null);
        return fetchProjectVersions(projectId, config, serverDir, facts, metadataFetcher);
    }

    /** Same Minecraft version the scan uses: the report's facts, then the live snapshot, then jar names. */
    public static JsonArray fetchProjectVersions(
            String projectId,
            ReportConfig config,
            Path serverDir,
            JsonObject facts,
            VersionMetadataFetcher metadataFetcher) throws IOException, InterruptedException {
        if (projectId == null || projectId.isBlank() || metadataFetcher == null) {
            return new JsonArray();
        }
        String loader = ModrinthLookupService.normalizeLoader(config != null ? config.loader() : "neoforge");
        String mc = ModrinthLookupService.resolveMinecraftVersion(
                facts, serverDir != null ? serverDir.toString() : null);
        String loaders = URLEncoder.encode("[\"%s\"]".formatted(loader), StandardCharsets.UTF_8);
        String url = PROJECT_VERSIONS_URL + projectId.trim() + "/version?loaders=" + loaders;
        if (mc != null && !mc.isBlank()) {
            String games = URLEncoder.encode("[\"%s\"]".formatted(mc), StandardCharsets.UTF_8);
            url += "&game_versions=" + games;
        }
        String body = metadataFetcher.getJson(url);
        if (body == null || body.isBlank()) {
            return new JsonArray();
        }
        JsonElement parsed = JsonParser.parseString(body);
        JsonArray versions = parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
        return ModrinthLookupService.preferMatchingGameVersion(versions, mc);
    }

    /** The most versions one "all versions" answer carries. */
    public static final int ALL_VERSIONS_CAP = 500;

    /** Every version of a project, cut to {@link #ALL_VERSIONS_CAP}; {@code truncated} when some were left out. */
    public record AllVersions(JsonArray versions, boolean truncated) {
    }

    /**
     * Every Modrinth version of a project, for every loader and Minecraft version, newest first, at most
     * {@link #ALL_VERSIONS_CAP} (beta.6 Versions table). Metadata only; never a jar. Unlike
     * {@link #fetchProjectVersions} nothing is filtered, so a row here may not fit this server: swaps and installs
     * check the loader and Minecraft version again ({@link #platformMismatch}).
     */
    public static AllVersions fetchAllProjectVersions(String projectId, VersionMetadataFetcher metadataFetcher)
            throws IOException, InterruptedException {
        if (projectId == null || projectId.isBlank() || metadataFetcher == null) {
            return new AllVersions(new JsonArray(), false);
        }
        String body = metadataFetcher.getJson(PROJECT_VERSIONS_URL + projectId.trim() + "/version");
        if (body == null || body.isBlank()) {
            return new AllVersions(new JsonArray(), false);
        }
        JsonElement parsed = JsonParser.parseString(body);
        if (!parsed.isJsonArray()) {
            return new AllVersions(new JsonArray(), false);
        }
        List<JsonObject> rows = new ArrayList<>();
        for (JsonElement el : parsed.getAsJsonArray()) {
            if (el != null && el.isJsonObject()) {
                rows.add(el.getAsJsonObject());
            }
        }
        // Modrinth sends newest first; sort anyway so the table never depends on it. ISO times sort as text.
        rows.sort(Comparator.comparing((JsonObject v) -> {
            String at = Json.str(v, "date_published", null);
            return at != null ? at : "";
        }).reversed());
        JsonArray out = new JsonArray();
        for (int i = 0; i < Math.min(rows.size(), ALL_VERSIONS_CAP); i++) {
            out.add(rows.get(i));
        }
        return new AllVersions(out, rows.size() > ALL_VERSIONS_CAP);
    }

    /** True when jarBasename is owned by modId (metadata id match, else basename prefix match). */
    static boolean jarHintBelongsToMod(Path serverDir, String modId, String jarBasename) {
        if (jarBasename == null || jarBasename.isBlank()) {
            return false;
        }
        if (modId == null || modId.isBlank()) {
            return true;
        }
        String wanted = modId.trim();
        String jar = jarBasename.trim();
        try {
            for (ModJarMetadataReader.ModEntry entry : ModJarMetadataReader.readFromModsDir(serverDir.toString())) {
                if (entry.jarFile() == null || !jar.equalsIgnoreCase(entry.jarFile())) {
                    continue;
                }
                if (entry.id() != null && wanted.equalsIgnoreCase(entry.id())) {
                    return true;
                }
                // Metadata says this jar belongs to a different mod id
                if (entry.id() != null && !entry.id().isBlank()) {
                    return false;
                }
            }
        } catch (Exception ignored) {
        }
        return jarBasenameMatchesModId(jar, wanted);
    }

    /**
     * Resolve live jar basename from mods/ metadata and ops-cache JSON.
     * When jarHint points at an existing file that does not belong to modId, ignore the hint
     * and continue with modId-based resolution (do not swap/quarantine the wrong jar).
     */
    public static String resolveLiveJarBasename(Path serverDir, String modId, String jarHint) {
        if (jarHint != null && !jarHint.isBlank()) {
            String safe = ModJarPaths.safeSegment(jarHint.trim());
            if (safe != null) {
                Path live = ModJarPaths.resolveTopLevelJar(serverDir.resolve("mods"), safe);
                if (live != null && Files.isRegularFile(live)) {
                    if (jarHintBelongsToMod(serverDir, modId, safe)) {
                        return safe;
                    }
                    // Mismatch: ignore hint; fall through to modId resolution
                }
            }
        }
        if (modId == null || modId.isBlank()) {
            return null;
        }
        String wanted = modId.trim();

        try {
            for (ModJarMetadataReader.ModEntry entry : ModJarMetadataReader.readFromModsDir(serverDir.toString())) {
                if (entry.id() != null && wanted.equalsIgnoreCase(entry.id())
                        && entry.jarFile() != null && !entry.jarFile().isBlank()) {
                    return entry.jarFile();
                }
            }
        } catch (Exception ignored) {
        }

        String fromOps = findJarInOpsCache(serverDir, wanted);
        if (fromOps != null) {
            Path live = ModJarPaths.resolveTopLevelJar(serverDir.resolve("mods"), fromOps);
            if (live != null && Files.isRegularFile(live)
                    && jarHintBelongsToMod(serverDir, wanted, fromOps)) {
                return fromOps;
            }
        }

        // Fallback: exact stem / modid- prefix only (never bare substring — avoids create vs somecreatemod)
        Path mods = serverDir.resolve("mods");
        if (Files.isDirectory(mods)) {
            List<String> matches = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, "*.jar")) {
                for (Path p : stream) {
                    String name = p.getFileName().toString();
                    if (jarBasenameMatchesModId(name, wanted)) {
                        matches.add(name);
                    }
                }
            } catch (IOException ignored) {
            }
            if (matches.size() == 1) {
                return matches.get(0);
            }
        }
        return null;
    }

    /** {@code modid.jar}, {@code modid-*.jar}, {@code modid+*.jar}, {@code modid_*.jar} only. */
    static boolean jarBasenameMatchesModId(String jarName, String modId) {
        if (jarName == null || modId == null || modId.isBlank()) {
            return false;
        }
        String lower = jarName.toLowerCase(Locale.ROOT);
        String id = modId.trim().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".jar")) {
            return false;
        }
        if (lower.equals(id + ".jar")) {
            return true;
        }
        return lower.startsWith(id + "-")
                || lower.startsWith(id + "+")
                || lower.startsWith(id + "_");
    }

    /** Find Modrinth project id for a local mod from ops-cache / facts enrichment. */
    public static String resolveProjectId(Path serverDir, String modId) {
        if (serverDir == null || modId == null || modId.isBlank()) {
            return null;
        }
        String wanted = modId.trim();
        try {
            JsonObject root = StorageHandles.opsStoreForServer(serverDir).readDocument();
            // The last Modrinth scan's live block holds the project ids (running_mods does not).
            if (root.has("modrinth_scan") && root.get("modrinth_scan").isJsonObject()) {
                JsonObject scan = root.getAsJsonObject("modrinth_scan");
                for (String list : new String[] {"mods", "updates"}) {
                    if (!scan.has(list) || !scan.get(list).isJsonArray()) {
                        continue;
                    }
                    for (JsonElement el : scan.getAsJsonArray(list)) {
                        if (!el.isJsonObject()) {
                            continue;
                        }
                        JsonObject m = el.getAsJsonObject();
                        String id = firstStr(m, "id", "mod_id");
                        if (id != null && wanted.equalsIgnoreCase(id)) {
                            String project = firstStr(m, "modrinth_project_id", "project_id");
                            if (project != null && !project.isBlank()) {
                                return project;
                            }
                        }
                    }
                }
            }
            JsonArray mods = findModsArray(root);
            if (mods == null) {
                return null;
            }
            for (JsonElement el : mods) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject m = el.getAsJsonObject();
                String id = firstStr(m, "id", "mod_id");
                if (id == null || !wanted.equalsIgnoreCase(id)) {
                    continue;
                }
                String project = firstStr(m, "modrinth_project_id", "project_id");
                if (project != null && !project.isBlank()) {
                    return project;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String findJarInOpsCache(Path serverDir, String modId) {
        try {
            JsonObject root = StorageHandles.opsStoreForServer(serverDir).readDocument();
            JsonArray mods = findModsArray(root);
            if (mods == null) {
                return null;
            }
            for (JsonElement el : mods) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject m = el.getAsJsonObject();
                String id = firstStr(m, "id", "mod_id");
                if (id == null || !modId.equalsIgnoreCase(id)) {
                    continue;
                }
                String jar = firstStr(m, "jar_file", "jar");
                if (jar != null && !jar.isBlank()) {
                    return Path.of(jar).getFileName().toString();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static JsonArray findModsArray(JsonObject root) {
        if (root == null) {
            return null;
        }
        if (root.has(OpsCacheSchema.RUNNING_MODS) && root.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            JsonObject rm = root.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_MODS) && rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()) {
                return rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS);
            }
        }

        if (root.has("mods") && root.get("mods").isJsonArray()) {
            return root.getAsJsonArray("mods");
        }
        return null;
    }

    private static JsonObject historyItem(
            String kind,
            String modId,
            String jar,
            String prevJar,
            String version,
            String prevVersion,
            String backupId) {
        JsonObject item = new JsonObject();
        item.addProperty("kind", kind);
        if (modId != null && !modId.isBlank()) {
            item.addProperty("mod_id", modId);
        }
        if (jar != null && !jar.isBlank()) {
            item.addProperty("jar", jar);
        }
        if (prevJar != null && !prevJar.isBlank()) {
            item.addProperty("prev_jar", prevJar);
        }
        if (version != null && !version.isBlank()) {
            item.addProperty("version", version);
        }
        if (prevVersion != null && !prevVersion.isBlank()) {
            item.addProperty("prev_version", prevVersion);
        }
        if (backupId != null && !backupId.isBlank()) {
            item.addProperty("backup_id", backupId);
        }
        return item;
    }

    private static void recordWatchtowerHistory(
            ServerContext server, String action, ModMutateJob job, List<JsonObject> rawItems) {
        if (server == null || rawItems == null || rawItems.isEmpty()) {
            return;
        }
        try {
            Path statePath = WatchtowerPaths.statePath(server);
            JsonObject state = StateManager.loadStateObject(statePath);
            JsonArray opsBaseline = ModsInventoryDiff.loadOpsBaseline(state);
            boolean driftEnabled = ModReportConfig.forServer(server).modJarDriftEnabled();
            JsonArray currentSnap = ModsInventoryDiff.buildSnapshot(
                    server.serverDirectory().toAbsolutePath().toString(), opsBaseline, driftEnabled);
            Map<String, JsonObject> currentByJar = indexSnapByJar(currentSnap);
            Map<String, JsonObject> prevByJar = indexSnapByJar(opsBaseline);

            JsonArray items = new JsonArray();
            for (JsonObject raw : rawItems) {
                JsonObject item = raw.deepCopy();
                String jar = Json.str(item, "jar", "");
                String prevJar = Json.str(item, "prev_jar", "");
                JsonObject cur = !jar.isBlank() ? currentByJar.get(jar.toLowerCase(Locale.ROOT)) : null;
                JsonObject prev = !prevJar.isBlank() ? prevByJar.get(prevJar.toLowerCase(Locale.ROOT)) : null;
                if (cur != null) {
                    if (Json.str(item, "mod_id", "").isBlank()) {
                        String curId = Json.str(cur, "mod_id", "");
                        if (!curId.isBlank()) {
                            item.addProperty("mod_id", curId);
                        }
                    }
                    String curName = Json.str(cur, "display_name", "");
                    if (!curName.isBlank() && Json.str(item, "display_name", "").isBlank()) {
                        item.addProperty("display_name", curName);
                    }
                    String curVer = Json.str(cur, "version", "");
                    if (!curVer.isBlank() && Json.str(item, "version", "").isBlank()) {
                        item.addProperty("version", curVer);
                    }
                    if (!item.has("size") && cur.has("size")) {
                        item.add("size", cur.get("size"));
                    }
                    if (!item.has("mtime") && cur.has("mtime")) {
                        item.add("mtime", cur.get("mtime"));
                    }
                }
                if (prev != null) {
                    String prevName = Json.str(prev, "display_name", "");
                    if (!prevName.isBlank() && Json.str(item, "display_name", "").isBlank()) {
                        item.addProperty("display_name", prevName);
                    }
                    String prevVer = Json.str(prev, "version", "");
                    if (!prevVer.isBlank() && Json.str(item, "prev_version", "").isBlank()) {
                        item.addProperty("prev_version", prevVer);
                    }
                    if (!item.has("prev_size") && prev.has("size")) {
                        item.add("prev_size", prev.get("size"));
                    }
                }
                items.add(item);
            }

            Instant now = Instant.now();
            JsonObject entry = new JsonObject();
            entry.addProperty("at", now.toString());
            entry.addProperty("source", "watchtower");
            entry.addProperty("action", action);
            if (job != null) {
                if (job.actor_name != null && !job.actor_name.isBlank()) {
                    entry.addProperty("actor", job.actor_name);
                }
                if (job.actor_id != null && !job.actor_id.isBlank()) {
                    entry.addProperty("actor_id", job.actor_id);
                }
                if (job.id != null && !job.id.isBlank()) {
                    entry.addProperty("job_id", job.id);
                }
            }
            entry.addProperty("summary", watchtowerHistorySummary(action, items));
            entry.add("items", items);

            int days = OpsScanService.modHistoryDays(server);
            int max = OpsScanService.modHistoryMaxEntries(server);
            ModHistoryStore.recordBatch(statePath, entry, currentSnap, now, days, max);
        } catch (Exception e) {
            ModRuntime.logger().debug("Failed to record mod history: {}", e.toString());
        }
    }

    private static Map<String, JsonObject> indexSnapByJar(JsonArray snap) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        if (snap == null) {
            return out;
        }
        for (JsonElement el : snap) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String jar = Json.str(row, "jar", "");
            if (!jar.isBlank()) {
                out.putIfAbsent(jar.toLowerCase(Locale.ROOT), row);
            }
        }
        return out;
    }

    private static String watchtowerHistorySummary(String action, JsonArray items) {
        if (items.size() == 1 && items.get(0).isJsonObject()) {
            JsonObject one = items.get(0).getAsJsonObject();
            String name = Json.str(one, "display_name", Json.str(one, "mod_id", Json.str(one, "jar", "mod")));
            String ver = Json.str(one, "version", null);
            return switch (action) {
                case "update" -> ver != null && !ver.isBlank() ? "Updated " + name + " to " + ver : "Updated " + name;
                case "batch_update" -> "Updated " + name;
                case "install" -> "Installed " + name;
                case "quarantine" -> "Quarantined " + name;
                case "undo" -> "Restored " + name;
                default -> "Changed " + name;
            };
        }
        return switch (action) {
            case "batch_update" -> "Updated " + items.size() + " mods";
            default -> "Changed " + items.size() + " mods";
        };
    }

    private static void recordRestartNudge(ServerContext server, String jarBasename) {
        if (jarBasename == null || jarBasename.isBlank()) {
            return;
        }
        try {
            Path statePath = WatchtowerPaths.statePath(server);
            JsonObject pending = StateManager.getModRestartPending(statePath);
            pending = ModRestartNudge.recordChange(pending, jarBasename, Instant.now());
            StateManager.setModRestartPending(statePath, pending);
        } catch (Exception e) {
            ModRuntime.logger().debug("Failed to set mod restart nudge: {}", e.toString());
        }
    }

    private static void refreshJarMetadataCache(ServerContext server, String reason) {
        if (server == null) {
            return;
        }
        try {
            ModJarMetadataCache.get().invalidate(reason);
            ModJarMetadataCacheScheduler.requestRebuild(server, reason);
        } catch (Exception e) {
            ModRuntime.logger().debug("Mod jar metadata cache refresh failed: {}", e.toString());
        }
    }

    static void failJob(
            WatchtowerRuntimeState state,
            ModMutateJob job,
            String code,
            String message,
            boolean retryable) {
        job.update(j -> {
            j.error_code = code;
            j.error = message != null ? message : "Mutate failed";
            j.retryable = retryable;
            j.transition(ModMutateJob.STATE_FAILED);
        });
        state.updateMutateJob(job);
    }

    private static void wipeStaging(ServerContext server, String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return;
        }
        Path staging = WatchtowerPaths.modStagingDir(server).resolve(jobId).normalize();
        Path root = WatchtowerPaths.modStagingDir(server).normalize();
        if (!staging.startsWith(root)) {
            return;
        }
        try {
            if (Files.isDirectory(staging)) {
                try (Stream<Path> walk = Files.walk(staging)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
                }
            }
        } catch (IOException ignored) {
        }
    }

    public static VersionMetadataFetcher defaultMetadataFetcher() {
        return url -> {
            HttpResponse<byte[]> response = Internet.outbound().get(
                    OutboundCalls.MOD_METADATA.name(), URI.create(url), Map.of("User-Agent", USER_AGENT));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("HTTP " + response.statusCode());
            }
            return new String(response.body(), StandardCharsets.UTF_8);
        };
    }

    private static String firstStr(JsonObject o, String... keys) {
        for (String key : keys) {
            String v = Json.str(o, key, null);
            if (v != null) {
                return v;
            }
        }
        return null;
    }
}
