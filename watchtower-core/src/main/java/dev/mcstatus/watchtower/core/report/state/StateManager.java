package dev.mcstatus.watchtower.core.report.state;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.analyze.ModRestartNudge;
import dev.mcstatus.watchtower.core.collect.ModChangeDetector;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.report.ClientModIgnoreState;
import dev.mcstatus.watchtower.core.report.CrashReviewState;
import dev.mcstatus.watchtower.core.report.IssueAckState;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.OffsetState;
import dev.mcstatus.watchtower.core.report.PackSnapshotState;
import dev.mcstatus.watchtower.core.report.SequenceState;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.SuppressionState;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persists incremental report state (ported from mc-status-report.sh post-run Python block).
 */
public final class StateManager {

    private static final int MAX_SAMPLES = 288;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final Duration BATCH_LOCK_WAIT = Duration.ofSeconds(10);
    /** First run plus one re-run after a rebind (D19). */
    private static final int BATCH_ATTEMPTS = 2;
    private static final Logger LOG = Logger.getLogger(StateManager.class.getName());

    private StateManager() {
    }

    /**
     * Several state edits in one read-change-write: reads the document once, runs {@code edits}, writes once (D8).
     * An edit that throws writes nothing. The store is found with {@link StorageHandles#stateStore}: a handle's
     * stable view when a handle owns {@code statePath} (D26, D31), so a call after a rebind to memory reads and
     * writes the memory store. It never builds a JSON store in a stopped world: a closed handle refuses with
     * {@link StorageStoppedException}. For a JSON
     * state file the cross-process lock (D15) is held around the whole cycle exactly once: the write inside it skips
     * {@link StateFile}'s own lock, because that lock is not reentrant.
     *
     * <p>Rebind safety (D19, D21, D22): when a storage handle owns {@code statePath}, the state slot carries a
     * sequence lock. Its generation is odd while a rebind moves the slot and even when settled; any other swap
     * adds two. A rebind never takes the locks held here.
     * <ol>
     *   <li>Outside the state path lock, the batch reads the generation. If it is odd, it waits until it is even
     *       (at most the handle's {@code moveWait}, ten seconds by default) and keeps that even value. No batch
     *       holds the path lock while it waits, so other state writers and the server thread are not held up.</li>
     *   <li>It takes the path lock and reads the generation again. If it moved, it lets go and waits again, under
     *       the same deadline.</li>
     *   <li>It runs {@code edits} and writes, still under the lock, then reads the generation once more. If it still
     *       equals the even value, the write went to the store installed now, and the batch is done.</li>
     *   <li>Otherwise the write may have gone to the store that was replaced. The batch lets go of the lock, waits
     *       until settled and runs {@code edits} once more on the new store, from that store's current document (a
     *       memory write made after the swap is kept). If the generation changes again, it logs a WARN and
     *       throws.</li>
     * </ol>
     * Because of that re-run, {@code edits} must only change the document it is given. A wait that runs out, or an
     * interrupt while waiting, logs a WARN and throws; an interrupt also keeps the thread's interrupt flag.
     *
     * <p>On the server thread (D23) the batch never waits: if the slot is moving, or the generation moved under
     * the write, it logs a WARN and throws, and the next cycle saves again. It checks before it takes any lock.
     *
     * <p>A save that fails because its store stopped (N3): if the slot already changed, the edit is redone on the
     * new store. If it has not changed yet, the batch lets go of the lock and waits (at most {@code moveWait}) for the
     * switch to memory that follows a stopped writer, then redoes the edit there. Any other failed save, a failure
     * with no switch in time, and a failure on the server thread give back the original error. The redo counts
     * toward D19's one re-run.
     *
     * <p>A world stop is not a rebind (D21). If the slot is emptied or the handle closed after the batch began
     * (during a wait or after a write), the batch returns: a write already made stands, nothing runs again, and no
     * JSON store or {@code state.json} is made. A batch that starts after the stop is refused with
     * {@link StorageStoppedException} (M9, M-A; D26).
     */
    public static void batch(Path statePath, Consumer<StateEdit> edits) throws IOException {
        Object pathLock = WatchtowerPathLocks.lockFor(statePath);
        StorageHandle owner = StorageHandles.owner(Kind.STATE, statePath);
        if (owner == null) {
            synchronized (pathLock) {
                runOnce(statePath, edits);
            }
            return;
        }
        int runs = 0;
        boolean firstPass = true;
        long deadline = System.nanoTime() + owner.moveWait().toNanos();
        while (true) {
            long settled = settledGeneration(owner, statePath, deadline);
            if (settled == STOPPED) {
                return;
            }
            IOException stoppedSave = null;
            synchronized (pathLock) {
                if (!firstPass && stopped(owner)) {
                    return;
                }
                firstPass = false;
                if (owner.stateGeneration() != settled) {
                    // It moved between the wait and the lock; nothing is written yet. Wait again, same deadline.
                    if (System.nanoTime() - deadline > 0L) {
                        throw stillSwitching(owner, statePath);
                    }
                    continue;
                }
                runs++;
                IOException failed = null;
                try {
                    runOnce(statePath, edits);
                } catch (IOException e) {
                    failed = e;
                }
                if (stopped(owner)) {
                    if (failed != null) {
                        throw failed; // D21: on a stop, a write that failed fails as it always has
                    }
                    return;
                }
                boolean moved = owner.stateGeneration() != settled;
                if (failed == null && !moved) {
                    return;
                }
                if (failed != null && !moved && !(failed instanceof StorageStoppedException)) {
                    throw failed;
                }
                if (ServerThread.isCurrent()) {
                    if (moved) {
                        throw switchingOnServerThread(statePath);
                    }
                    throw failed;
                }
                if (runs >= BATCH_ATTEMPTS) {
                    if (!moved) {
                        throw failed;
                    }
                    LOG.log(Level.WARNING, "The state store for {0} was replaced twice during one batch, so the batch"
                            + " gave up.", statePath);
                    throw new IOException("The state store was replaced twice while saving; the change was not saved."
                            + " It will be tried again on the next cycle.", failed);
                }
                if (!moved) {
                    // N3: the store stopped saving and the switch to memory that follows has not landed yet.
                    stoppedSave = failed;
                }
            }
            deadline = System.nanoTime() + owner.moveWait().toNanos();
            if (stoppedSave != null) {
                awaitStoreChange(owner, statePath, settled, deadline, stoppedSave);
            }
        }
    }

    /** What {@link #settledGeneration} returns when a stop ended its wait (D21, I1): the batch writes nothing. */
    private static final long STOPPED = Long.MIN_VALUE;

    /**
     * The state slot's generation once it is settled (even). Called without the path lock. Waits while a move runs,
     * except on the server thread, where it throws at once (D23). Returns {@link #STOPPED} when the slot is empty or
     * the handle closed while a move runs or while it waited; an unbind or close during a move is never undone by
     * the move's swap, so that answer stays true (M2, M-D).
     */
    private static long settledGeneration(StorageHandle owner, Path statePath, long deadline) throws IOException {
        long generation = owner.stateGeneration();
        if ((generation & 1L) == 0L) {
            return generation;
        }
        if (stopped(owner)) {
            return STOPPED;
        }
        if (ServerThread.isCurrent()) {
            throw switchingOnServerThread(statePath);
        }
        while (true) {
            long settled;
            try {
                settled = owner.awaitStateSettled(deadline);
            } catch (InterruptedException e) {
                throw interrupted(statePath, e);
            }
            if (settled == StorageHandle.STILL_MOVING) {
                throw stillSwitching(owner, statePath);
            }
            if (stopped(owner)) {
                return STOPPED;
            }
            if ((settled & 1L) == 0L) {
                return settled;
            }
            if (System.nanoTime() - deadline > 0L) {
                throw stillSwitching(owner, statePath); // M-B: never spin past the deadline
            }
        }
    }

    /**
     * N3: run 1 failed because its store stopped saving, and the slot has not changed yet. The switch to memory
     * follows a stopped writer, so wait (off the path lock, at most {@code moveWait}) for the slot to change; the
     * caller then redoes the edit on the new store. A stop, or no switch in time, gives back the original error.
     */
    private static void awaitStoreChange(StorageHandle owner, Path statePath, long from, long deadline,
            IOException cause) throws IOException {
        long changed;
        try {
            changed = owner.awaitStateChange(from, deadline);
        } catch (InterruptedException e) {
            IOException io = interrupted(statePath, e);
            io.addSuppressed(cause);
            throw io;
        }
        if (changed == StorageHandle.STILL_MOVING) {
            LOG.log(Level.WARNING, "The state store for {0} stopped saving and was not switched within {1} s.",
                    new Object[] {statePath, owner.moveWait().toSeconds()});
            throw cause;
        }
        if (stopped(owner)) {
            throw cause;
        }
    }

    private static IOException interrupted(Path statePath, InterruptedException e) {
        Thread.currentThread().interrupt();
        LOG.log(Level.WARNING, "A state batch for {0} was interrupted while the state store was being switched.",
                statePath);
        return new IOException("Saving was interrupted while the state store was being switched; the change was"
                + " not saved.", e);
    }

    private static IOException stillSwitching(StorageHandle owner, Path statePath) {
        LOG.log(Level.WARNING, "The state store for {0} was still being switched after {1} s, so the batch gave up.",
                new Object[] {statePath, owner.moveWait().toSeconds()});
        return new IOException("The state store was still being switched after waiting "
                + owner.moveWait().toSeconds() + " seconds; the change was not saved. It will be tried again on the"
                + " next cycle.");
    }

    private static IOException switchingOnServerThread(Path statePath) {
        LOG.log(Level.WARNING, "A state batch for {0} ran on the server thread while the state store was being"
                + " switched; it did not wait and will be retried.", statePath);
        return new IOException("The state store is being switched; the change was not saved and will be retried.");
    }

    /** True when the world is stopping: the handle is closed or its state slot was emptied. */
    private static boolean stopped(StorageHandle owner) {
        return owner.isClosed() || !owner.isBound(Kind.STATE);
    }

    /**
     * True when the state document is a JSON file, so the cross-process lock (D15) must wrap the cycle. Decided by
     * the handle's engine kind, not by {@code instanceof} on a view.
     */
    public static boolean usesFileLock(StateStore store, Path statePath) {
        if (store instanceof JsonStateStore) {
            return true;
        }
        // A view over a handle's slot is a Proxy, so instanceof is always false there (D30). Ask the handle.
        StorageHandle owner = StorageHandles.owner(Kind.STATE, statePath);
        if (owner == null || owner.engine() != StorageHandle.Engine.JSON) {
            return false;
        }
        Object current = owner.current(Kind.STATE);
        return current == null || current instanceof JsonStateStore;
    }

    private static void runOnce(Path statePath, Consumer<StateEdit> edits) throws IOException {
        StateStore store = StorageHandles.stateStore(statePath);
        if (usesFileLock(store, statePath)) {
            try (SafeFiles.Lock ignored = SafeFiles.lock(statePath, BATCH_LOCK_WAIT)) {
                JsonObject state = store.read();
                StateEdit edit = new StateEdit(state);
                edits.accept(edit);
                if (edit.skipped) {
                    return;
                }
                // Guard, not a live path: usesFileLock is true only for a raw JsonStateStore or for a JSON world whose
                // state slot holds nothing, and stateStore then hands out the registry's JsonStateStore for the same
                // file, so this store is a JsonStateStore and the throw below cannot be reached today. It stays so a
                // future change that lets the two disagree stops here instead of writing to another store.
                if (!(store instanceof JsonStateStore) && StorageHandles.owner(Kind.STATE, statePath) == null) {
                    throw new IllegalStateException("The state file lock was taken for a store that is not the"
                            + " state file.");
                }
                JsonStateStore files = store instanceof JsonStateStore json ? json : new JsonStateStore(statePath);
                files.writeWhileLocked(state);
            }
        } else {
            JsonObject state = store.read();
            StateEdit edit = new StateEdit(state);
            edits.accept(edit);
            if (!edit.skipped) {
                store.write(state);
            }
        }
    }

    /** The document inside a {@link #batch}. Each setter changes the same keys its single-call twin does. */
    public static final class StateEdit {
        private final JsonObject state;
        private boolean skipped;

        private StateEdit(JsonObject state) {
            this.state = state;
        }

        /**
         * The live state document for this batch. A batch may run its edits twice (one redo after a rebind), so
         * a lambda that changes this document must give the same result on a second pass.
         */
        public JsonObject document() {
            return state;
        }

        /**
         * Says this pass changed nothing, so the batch writes nothing and leaves the file as it is. Call it from
         * inside the edit, under the lock, after looking at the live document. A redo after a rebind starts with a
         * fresh edit, so the call has to be made again on that pass.
         */
        public void skipWrite() {
            skipped = true;
        }

        public void setLastLagIncidentAt(long epochSec) {
            state.addProperty("last_lag_incident_at", epochSec);
        }

        public void setLastSparkAutoCaptureAt(long epochSec) {
            state.addProperty("last_spark_auto_capture_at", epochSec);
        }

        public void setLagBreachStreak(int streak) {
            state.addProperty("lag_breach_streak", streak);
        }

        public void setLagHealthyStreak(int streak) {
            state.addProperty("lag_healthy_streak", streak);
        }

        public void setLastTickLagEventAt(long epochSec) {
            state.addProperty("last_tick_lag_event_at", epochSec);
        }

        public void updateOpsLogOffset(JsonObject offset) {
            JsonObject copy = offset.deepCopy();
            state.add("ops_log_offset", copy);
            state.add("activity_log_offset", copy.deepCopy());
        }

        /** Merges {@code patch} into {@code external_kill_session}; a null value removes the key. */
        public void updateExternalKillSession(JsonObject patch) {
            if (patch == null) {
                return;
            }
            JsonObject session = state.has("external_kill_session") && state.get("external_kill_session").isJsonObject()
                    ? state.getAsJsonObject("external_kill_session").deepCopy()
                    : new JsonObject();
            for (String key : patch.keySet()) {
                if (patch.get(key).isJsonNull()) {
                    session.remove(key);
                } else {
                    session.add(key, patch.get(key).deepCopy());
                }
            }
            state.add("external_kill_session", session);
        }

        public void updateCrashMtimeIndex(Map<String, Long> index) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, Long> e : index.entrySet()) {
                obj.addProperty(e.getKey(), e.getValue());
            }
            state.add("crash_mtime_index", obj);
        }

        public void updateCrashFingerprintIndex(Map<String, String> index) {
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, String> e : index.entrySet()) {
                if (e.getValue() != null) {
                    obj.addProperty(e.getKey(), e.getValue());
                }
            }
            state.add("crash_fp_index", obj);
        }
    }

    public static void updateAfterReport(Path statePath, String windowStart, JsonObject facts, int lookbackHours)
            throws IOException {
        updateAfterReport(statePath, windowStart, facts, lookbackHours, ZonedDateTime.now(ZoneId.systemDefault()));
    }

    /** As above with the report time fixed, so a repeated pass of the batch lambda writes the same values. */
    public static void updateAfterReport(Path statePath, String windowStart, JsonObject facts, int lookbackHours,
                                  ZonedDateTime now) throws IOException {
        StateManager.batch(statePath, edit -> {
            double cutoff = now.toEpochSecond() - (long) lookbackHours * 3600L;

            JsonObject state = edit.document();
            JsonObject system = facts.getAsJsonObject("system");
            JsonObject minecraft = facts.has("minecraft") ? facts.getAsJsonObject("minecraft") : new JsonObject();
            JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();

            Double hostPct = jsonDouble(system, "host_cpu_pct_now");
            Double javaPct = jsonDouble(system, "java_cpu_pct_avg");

            JsonArray samples = StateFile.samples(state, "cpu_samples");
            if (hostPct != null) {
                JsonObject entry = new JsonObject();
                entry.addProperty("time", now.format(ISO));
                entry.addProperty("host_pct", hostPct);
                if (javaPct != null) {
                    entry.addProperty("java_pct", javaPct);
                }
                if (!lastHasValue(samples, "time", entry.get("time"))) {
                    samples.add(entry);
                }
            }
            state.add("cpu_samples", pruneSamples(samples, cutoff));

            JsonArray tpsSamples = StateFile.samples(state, "tps_samples");
            JsonObject tpsData = minecraft.has("tps") ? minecraft.getAsJsonObject("tps") : null;
            if (tpsData != null && tpsData.has("overworld")) {
                JsonObject ow = tpsData.getAsJsonObject("overworld");
                JsonElement msptEl = ow.get("mspt");
                Double mspt = msptEl != null && msptEl.isJsonPrimitive() ? msptEl.getAsDouble() : null;
                JsonObject entry = StateFile.tpsSample(now, mspt,
                        tpsData.has("source") ? tpsData.get("source").getAsString() : "unknown");
                if (entry != null && !lastHasValue(tpsSamples, "time", entry.get("time"))) {
                    tpsSamples.add(entry);
                }
            }
            state.add("tps_samples", pruneSamples(tpsSamples, cutoff));

            JsonArray worldHistory = state.has("world_size_history")
                    ? state.getAsJsonArray("world_size_history")
                    : new JsonArray();
            JsonObject storage = optional.has("storage") ? optional.getAsJsonObject("storage") : null;
            Long wb = storage != null && storage.has("world_bytes") ? storage.get("world_bytes").getAsLong() : null;
            if (wb != null) {
                JsonObject wh = new JsonObject();
                wh.addProperty("ts", now.toEpochSecond());
                wh.addProperty("world_bytes", wb);
                if (!lastHasValue(worldHistory, "ts", wh.get("ts"))) {
                    worldHistory.add(wh);
                }
            }
            state.add("world_size_history", pruneWorldHistory(worldHistory, cutoff));
            if (wb != null) {
                state.addProperty("world_size_bytes", wb);
            }

            if (optional.has("bandwidth")) {
                state.add("bandwidth_sample", optional.getAsJsonObject("bandwidth").deepCopy());
            }
            if (minecraft.has("mod_count")) {
                state.addProperty("mod_count", minecraft.get("mod_count").getAsInt());
            }
            JsonObject nativeBlob = optional.has("watchtower_native")
                    ? optional.getAsJsonObject("watchtower_native") : null;
            if (nativeBlob != null && nativeBlob.has("mods")) {
                state.add("mod_ids", ModChangeDetector.modIdsArray(nativeBlob));
                state.addProperty("mod_ids_full", true);
            }

            state.addProperty("last_run", now.format(ISO));
            state.addProperty("window_start", windowStart);
            if (optional.has("mods_inventory_snapshot")) {
                state.add("last_mods_snapshot", optional.getAsJsonArray("mods_inventory_snapshot").deepCopy());
            }
            if (optional.has("disk_baseline")) {
                state.add("disk_baseline", optional.getAsJsonObject("disk_baseline").deepCopy());
            } else if (system != null && system.has("disk_use_pct")) {
                // The baseline is the previous report's sample, so a finished jump clears.
                state.add("disk_baseline", dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator
                        .baselineFromSystem(system, now.toInstant()));
            }

        });
    }

    public static void acknowledgeCrash(Path statePath, String crashFile, Instant when) throws IOException {
        acknowledgeCrash(statePath, crashFile, when, null, null, null);
    }

    public static void acknowledgeCrash(
            Path statePath, String crashFile, Instant when,
            String by, String category, String plainEnglish) throws IOException {
        CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, category, plainEnglish);
    }

    public static void acknowledgeCrash(
            Path statePath, String crashFile, Instant when,
            String by, String ruleId, String category, String plainEnglish) throws IOException {
        CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, ruleId, category, plainEnglish);
    }

    public static void unacknowledgeCrash(Path statePath, String crashFile) throws IOException {
        CrashReviewState.unacknowledgeCrash(statePath, crashFile);
    }

    public static JsonObject getAcknowledgedCrashes(Path statePath) throws IOException {
        return CrashReviewState.getAcknowledgedCrashes(statePath);
    }

    public static JsonObject getAcknowledgedGroups(Path statePath) throws IOException {
        return CrashReviewState.getAcknowledgedGroups(statePath);
    }

    public static int acknowledgeAllCrashes(
            Path statePath, Collection<String> crashFiles, Instant when, String by) throws IOException {
        return CrashReviewState.acknowledgeAllCrashes(statePath, crashFiles, when, by);
    }

    public static void recordAcknowledgedGroup(
            Path statePath, String fingerprint, Instant when, String by, int memberCount) throws IOException {
        CrashReviewState.recordAcknowledgedGroup(statePath, fingerprint, when, by, memberCount);
    }

    public static JsonObject getInboxDismissals(Path statePath) throws IOException {
        return CrashReviewState.getInboxDismissals(statePath);
    }

    public static JsonObject getAcknowledgedIssues(Path statePath) throws IOException {
        return IssueAckState.getAcknowledgedIssues(statePath);
    }

    public static void acknowledgeIssue(Path statePath, String issueId, Instant when, String by) throws IOException {
        IssueAckState.acknowledgeIssue(statePath, issueId, when, by);
    }

    public static void acknowledgeIssue(
            Path statePath, String issueId, Instant when, String by,
            String title, String severity, String evidence) throws IOException {
        IssueAckState.acknowledgeIssue(statePath, issueId, when, by, title, severity, evidence);
    }

    public static void unacknowledgeIssue(Path statePath, String issueId) throws IOException {
        IssueAckState.unacknowledgeIssue(statePath, issueId);
    }

    public static int acknowledgeAllIssues(
            Path statePath, Collection<String> issueIds, Instant when, String by) throws IOException {
        return IssueAckState.acknowledgeAllIssues(statePath, issueIds, when, by);
    }

    public static int acknowledgeAllIssues(
            Path statePath, Collection<String> issueIds, Instant when, String by,
            Map<String, IssueAckState.AckMeta> metaById) throws IOException {
        return IssueAckState.acknowledgeAllIssues(statePath, issueIds, when, by, metaById);
    }

    public static void dismissInboxItem(Path statePath, String itemId, Instant when, String by) throws IOException {
        CrashReviewState.dismissInboxItem(statePath, itemId, when, by);
    }

    public static void dismissInboxItem(
            Path statePath,
            String itemId,
            Instant when,
            String by,
            String title,
            String body,
            String latestVersion) throws IOException {
        CrashReviewState.dismissInboxItem(statePath, itemId, when, by, title, body, latestVersion);
    }

    public static void clearInboxItem(Path statePath, String itemId) throws IOException {
        CrashReviewState.clearInboxItem(statePath, itemId);
    }

    public static void ignoreClientMod(Path statePath, String modId, Instant when) throws IOException {
        ignoreClientMod(statePath, modId, when, null, null);
    }

    public static void ignoreClientMod(
            Path statePath,
            String modId,
            Instant when,
            String by,
            String note) throws IOException {
        ClientModIgnoreState.ignoreClientMod(statePath, modId, when, by, note);
    }

    public static void unignoreClientMod(Path statePath, String modId) throws IOException {
        ClientModIgnoreState.unignoreClientMod(statePath, modId);
    }

    public static JsonObject getIgnoredClientMods(Path statePath) throws IOException {
        return ClientModIgnoreState.getIgnoredClientMods(statePath);
    }

    public static Map<String, Long> getCrashMtimeIndex(Path statePath) throws IOException {
        return CrashReviewState.getCrashMtimeIndex(statePath);
    }

    public static Map<String, String> getCrashFingerprintIndex(Path statePath) throws IOException {
        return CrashReviewState.getCrashFingerprintIndex(statePath);
    }

    public static void updateCrashMtimeIndex(Path statePath, Map<String, Long> index) throws IOException {
        CrashReviewState.updateCrashMtimeIndex(statePath, index);
    }

    public static void updateCrashFingerprintIndex(Path statePath, Map<String, String> index) throws IOException {
        CrashReviewState.updateCrashFingerprintIndex(statePath, index);
    }

    public static int incrementOpsCacheSeq(Path statePath) throws IOException {
        return SequenceState.incrementOpsCacheSeq(statePath);
    }

    public static void saveLastModsOpsSnapshot(Path statePath, JsonArray snapshot) throws IOException {
        PackSnapshotState.saveLastModsOpsSnapshot(statePath, snapshot);
    }

    public static long getLastLagIncidentAt(Path statePath) throws IOException {
        return OffsetState.getLastLagIncidentAt(statePath);
    }

    public static void setLastLagIncidentAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastLagIncidentAt(statePath, epochSec);
    }

    public static long getLastSparkAutoCaptureAt(Path statePath) throws IOException {
        return OffsetState.getLastSparkAutoCaptureAt(statePath);
    }

    public static void setLastSparkAutoCaptureAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastSparkAutoCaptureAt(statePath, epochSec);
    }

    public static int getLagBreachStreak(Path statePath) throws IOException {
        return OffsetState.getLagBreachStreak(statePath);
    }

    public static void setLagBreachStreak(Path statePath, int streak) throws IOException {
        OffsetState.setLagBreachStreak(statePath, streak);
    }

    public static int getLagHealthyStreak(Path statePath) throws IOException {
        return OffsetState.getLagHealthyStreak(statePath);
    }

    public static void setLagHealthyStreak(Path statePath, int streak) throws IOException {
        OffsetState.setLagHealthyStreak(statePath, streak);
    }

    public static JsonObject getActivityLogOffset(Path statePath) throws IOException {
        return getOpsLogOffset(statePath);
    }

    public static void updateActivityLogOffset(Path statePath, JsonObject offset) throws IOException {
        updateOpsLogOffset(statePath, offset);
    }

    public static JsonObject getOpsLogOffset(Path statePath) throws IOException {
        return OffsetState.getOpsLogOffset(statePath);
    }

    public static void updateOpsLogOffset(Path statePath, JsonObject offset) throws IOException {
        OffsetState.updateOpsLogOffset(statePath, offset);
    }

    public static JsonObject getExternalKillSession(Path statePath) throws IOException {
        return OffsetState.getExternalKillSession(statePath);
    }

    public static void updateExternalKillSession(Path statePath, JsonObject patch) throws IOException {
        OffsetState.updateExternalKillSession(statePath, patch);
    }

    public static JsonObject getActivityBackfillState(Path statePath) throws IOException {
        return OffsetState.getActivityBackfillState(statePath);
    }

    public static void setActivityBackfillState(Path statePath, JsonObject backfill) throws IOException {
        OffsetState.setActivityBackfillState(statePath, backfill);
    }

    public static void clearActivityBackfillState(Path statePath) throws IOException {
        OffsetState.clearActivityBackfillState(statePath);
    }

    public static JsonObject getPackChangeSnapshot(Path statePath) throws IOException {
        return PackSnapshotState.getPackChangeSnapshot(statePath);
    }

    public static void setPackChangeSnapshot(Path statePath, JsonObject snapshot) throws IOException {
        PackSnapshotState.setPackChangeSnapshot(statePath, snapshot);
    }

    public record PlayerStatsCursor(long mtime, long ticks) {
    }

    public static Map<String, PlayerStatsCursor> getPlayerStatsIndex(Path statePath) throws IOException {
        return OffsetState.getPlayerStatsIndex(statePath);
    }

    public static void updatePlayerStatsIndex(Path statePath, Map<String, PlayerStatsCursor> index) throws IOException {
        OffsetState.updatePlayerStatsIndex(statePath, index);
    }

    public static long getLastTickLagEventAt(Path statePath) throws IOException {
        return OffsetState.getLastTickLagEventAt(statePath);
    }

    public static void setLastTickLagEventAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastTickLagEventAt(statePath, epochSec);
    }

    public static String getLastScheduledSlot(Path statePath) throws IOException {
        return SequenceState.getLastScheduledSlot(statePath);
    }

    public static String getLastScheduledReportAt(Path statePath) throws IOException {
        return SequenceState.getLastScheduledReportAt(statePath);
    }

    public static void updateScheduleState(Path statePath, String slotKey, String reportAtIso) throws IOException {
        SequenceState.updateScheduleState(statePath, slotKey, reportAtIso);
    }

    public static String getScheduledRetrySlot(Path statePath) throws IOException {
        return SequenceState.getScheduledRetrySlot(statePath);
    }

    public static int getScheduledRetryCount(Path statePath) throws IOException {
        return SequenceState.getScheduledRetryCount(statePath);
    }

    public static void setScheduledRetry(Path statePath, String slotKey, int count) throws IOException {
        SequenceState.setScheduledRetry(statePath, slotKey, count);
    }

    public static boolean isCrashAcked(JsonObject acks, String crashFile) {
        return CrashReviewState.isCrashAcked(acks, crashFile);
    }

    private static void writeState(Path statePath, JsonObject state) throws IOException {
        StorageHandles.stateStore(statePath).write(state);
    }

    public static JsonObject loadStateObject(Path statePath) throws IOException {
        return loadState(statePath);
    }

    /**
     * Replaces the whole document. The caller read it earlier, outside the cross-process lock, so another
     * process's write in between is lost. Use {@link #batch} to change keys; this is for callers that really
     * hold a complete new document.
     *
     * @deprecated No main code calls this. It writes the whole document, so it can lose another process's change.
     *     Use {@link #batch}. Kept only so tests can seed a state file.
     */
    @Deprecated
    public static void writeStateObject(Path statePath, JsonObject state) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            writeState(statePath, state);
        }
    }

    public static JsonArray getSuppressedIssues(Path statePath) throws IOException {
        return SuppressionState.getSuppressedIssues(statePath);
    }

    public static void setSuppressedIssues(Path statePath, JsonArray suppressed) throws IOException {
        SuppressionState.setSuppressedIssues(statePath, suppressed);
    }

    public static JsonObject getModRestartPending(Path statePath) throws IOException {
        JsonObject state = loadState(statePath);
        if (!state.has(ModRestartNudge.STATE_KEY) || !state.get(ModRestartNudge.STATE_KEY).isJsonObject()) {
            return new JsonObject();
        }
        return state.getAsJsonObject(ModRestartNudge.STATE_KEY).deepCopy();
    }

    public static void setModRestartPending(Path statePath, JsonObject pending) throws IOException {
        batch(statePath, e -> {
            JsonObject state = e.document();
            if (pending == null || pending.entrySet().isEmpty()
                    || (pending.has("jars") && pending.getAsJsonArray("jars").isEmpty())) {
                state.remove(ModRestartNudge.STATE_KEY);
            } else {
                state.add(ModRestartNudge.STATE_KEY, pending.deepCopy());
            }
        });
    }

    public static JsonObject getBackupTestRestore(Path statePath) throws IOException {
        JsonObject state = loadState(statePath);
        if (!state.has(BackupTestRestore.STATE_KEY) || !state.get(BackupTestRestore.STATE_KEY).isJsonObject()) {
            return new JsonObject();
        }
        return state.getAsJsonObject(BackupTestRestore.STATE_KEY).deepCopy();
    }

    public static void setBackupTestRestore(Path statePath, JsonObject job) throws IOException {
        batch(statePath, e -> {
            JsonObject state = e.document();
            if (job == null || job.entrySet().isEmpty()) {
                state.remove(BackupTestRestore.STATE_KEY);
            } else {
                state.add(BackupTestRestore.STATE_KEY, job.deepCopy());
            }
        });
    }

    private static JsonObject loadState(Path path) throws IOException {
        return StorageHandles.stateStore(path).read();
    }

    /**
     * True when the last row of the series already has this value under this key. A batch can run its edit twice
     * with the same report time, and the second pass must not add the same sample again.
     */
    private static boolean lastHasValue(JsonArray series, String key, JsonElement value) {
        if (series.size() == 0 || value == null || !series.get(series.size() - 1).isJsonObject()) {
            return false;
        }
        JsonObject last = series.get(series.size() - 1).getAsJsonObject();
        return last.has(key) && last.get(key).equals(value);
    }

    private static JsonArray pruneSamples(JsonArray samples, double cutoff) {
        return StateFile.pruneSamples(samples, cutoff, MAX_SAMPLES);
    }

    private static JsonArray pruneWorldHistory(JsonArray history, double cutoff) {
        JsonArray out = new JsonArray();
        for (JsonElement el : history) {
            JsonObject e = el.getAsJsonObject();
            double ts = e.has("ts") ? e.get("ts").getAsDouble() : 0;
            if (ts >= cutoff) {
                out.add(e);
            }
        }
        return trimTail(out, MAX_SAMPLES);
    }

    private static JsonArray trimTail(JsonArray arr, int max) {
        if (arr.size() <= max) {
            return arr;
        }
        JsonArray out = new JsonArray();
        for (int i = arr.size() - max; i < arr.size(); i++) {
            out.add(arr.get(i));
        }
        return out;
    }

    private static Double jsonDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsDouble();
    }
}
