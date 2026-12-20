package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedState;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.analyze.BackupVerifyPolicy;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.Owner;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single-flight auto light-verify for backup inventory (1.1.20). Never on the tick thread.
 */
public final class BackupVerifyScheduler {

    private static final BackupVerifyScheduler INSTANCE = new BackupVerifyScheduler();

    static final String JOB = "backup-verify";

    /**
     * The boot settle, the verify drain and test restores run one at a time, in order, as before: they queue here
     * and one world job ({@link #JOB}) at a time works through them.
     */
    private final SerialJob executor = new SerialJob();
    private final Deque<String> queue = new ArrayDeque<>();
    /** Paths queued or being checked. A scan that runs during a long check must not queue the same backup again. */
    private final java.util.Set<String> active = new java.util.HashSet<>();
    /** Queued paths an admin asked for by hand. Load never defers these. Memory only, like {@link #active}. */
    private final java.util.Map<String, java.util.function.Consumer<String>> manualPaths = new java.util.HashMap<>();
    /** Counts finished checks. A scan that read the store outside the lock skips queuing if one finished meanwhile. */
    private long finishedCount;
    /** Where each queued or running check is. Memory only, like {@link #active}; never written to the store. */
    private final java.util.Map<String, Live> live = new java.util.HashMap<>();

    /** One check's visible state: step, who asked (null for the scheduler's own), files counted so far. */
    private static final class Live {
        volatile String step = "queued";
        volatile String by;
        volatile long filesSeen = -1;
    }

    /** What a manual click got back. Only {@link #QUEUED} and {@link #ALREADY} mean a check will run. */
    public enum ManualResult { QUEUED, ALREADY, NOT_RUNNING, STOPPED }

    private static String key(String path) {
        return dev.mcstatus.watchtower.core.analyze.BackupVerifyAttacher.normalizePath(path);
    }
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean restoreBusy = new AtomicBoolean(false);
    private volatile ServerContext server;

    /** What one check needs from the world. The live one reads {@link #server}; tests pass a fake. */
    interface Steps {
        boolean bound();

        boolean shouldDefer() throws Exception;

        boolean underBackupDirs(String path) throws Exception;

        JsonObject check(Path file, java.util.function.BooleanSupplier stop) throws Exception;

        void save(String path, JsonObject verify) throws Exception;

        boolean worldStopped();

        /** True when the backup's row already has a verify, or is gone from the inventory. */
        boolean hasVerify(String path);

        /** As {@link #check(Path, java.util.function.BooleanSupplier)}, telling {@code progress} the step. */
        default JsonObject check(Path file, java.util.function.BooleanSupplier stop,
                                 BackupVerifier.Progress progress) throws Exception {
            return check(file, stop);
        }

        void saved() throws Exception;
    }

    private final Steps steps;
    private final java.util.function.Consumer<Runnable> submit;

    private BackupVerifyScheduler() {
        this.steps = new LiveSteps();
        this.submit = task -> executor.execute(task);
    }

    /** Test seam: no singleton, no Jobs. {@code submit} runs the drain (a test passes {@code Runnable::run}). */
    BackupVerifyScheduler(Steps steps, java.util.function.Consumer<Runnable> submit) {
        this.steps = steps;
        this.submit = submit;
    }

    /** Paths queued or being checked, for tests. */
    java.util.Set<String> activeSnapshot() {
        synchronized (queue) {
            return new java.util.HashSet<>(active);
        }
    }

    /**
     * Paths queued or being checked right now: the only "being checked" truth. Readers overlay it as {@code pending}
     * at read time; nothing writes it to the store.
     */
    public java.util.Set<String> pendingPaths() {
        return activeSnapshot();
    }

    /**
     * The same paths as {@link #pendingPaths()}, each with what the check is doing: {@code step} (queued, opening,
     * listing), {@code by} when an account asked for it, {@code files_seen} once counting has started.
     */
    public java.util.Map<String, JsonObject> pendingDetail() {
        java.util.Map<String, JsonObject> out = new java.util.LinkedHashMap<>();
        synchronized (queue) {
            for (String path : active) {
                JsonObject d = new JsonObject();
                Live l = live.get(path);
                d.addProperty("step", l != null ? l.step : "queued");
                if (l != null && l.by != null) {
                    d.addProperty("by", l.by);
                }
                if (l != null && l.filesSeen >= 0) {
                    d.addProperty("files_seen", l.filesSeen);
                }
                out.put(path, d);
            }
        }
        return out;
    }

    public static BackupVerifyScheduler get() {
        return INSTANCE;
    }

    public void bind(ServerContext server) {
        bind(server, Clock.systemUTC());
    }

    /** {@link #bind(ServerContext)} reading boot time from {@code clock}. */
    void bind(ServerContext server, Clock clock) {
        this.server = server;
        // A new world: work left from the last one (stopped with it) does not carry over.
        executor.reset();
        running.set(false);
        restoreBusy.set(false);
        java.time.Instant bootAt = clock.instant();
        // The state file is read and written on the scheduler's own thread, not on the server thread that binds.
        executor.execute(() -> {
            try {
                settleInterruptedRestore(WatchtowerPaths.statePath(server), bootAt, clock);
            } catch (java.io.IOException | RuntimeException e) {
                // A state file that cannot be read at boot must not stop the mod from starting.
                ModRuntime.logger().debug("Backup verify boot settle failed ({}): {}", JOB, e.toString());
            }
        });
    }

    /** At boot no worker can be running, so a saved "running" test restore did not finish. */
    static void settleInterruptedRestore(Path statePath) throws java.io.IOException {
        settleInterruptedRestore(statePath, java.time.Instant.MAX);
    }

    /**
     * Settles only a job started before {@code bootAt}. A job started after it belongs to this run: an admin can
     * start a test restore in the moment before this settle runs on the scheduler's thread.
     */
    static void settleInterruptedRestore(Path statePath, java.time.Instant bootAt) throws java.io.IOException {
        settleInterruptedRestore(statePath, bootAt, Clock.systemUTC());
    }

    static void settleInterruptedRestore(Path statePath, java.time.Instant bootAt, Clock clock)
            throws java.io.IOException {
        // One batch from read to write: the state batch holds its own lock, so a route's job write cannot land in between.
        dev.mcstatus.watchtower.core.report.state.StateManager.batch(statePath, e -> {
            String key = dev.mcstatus.watchtower.core.analyze.BackupTestRestore.STATE_KEY;
            JsonObject doc = e.document();
            JsonObject job = doc.has(key) && doc.get(key).isJsonObject()
                    ? doc.getAsJsonObject(key).deepCopy() : new JsonObject();
            if (startedAtOrAfter(job, bootAt)) {
                e.skipWrite();
                return;
            }
            JsonObject settled = dev.mcstatus.watchtower.core.analyze.BackupTestRestore.interruptIfStale(
                    job, false, clock.instant());
            if (settled == job) {
                e.skipWrite();
            } else if (settled == null || settled.entrySet().isEmpty()) {
                doc.remove(key);
            } else {
                doc.add(key, settled.deepCopy());
            }
        });
    }

    private static boolean startedAtOrAfter(JsonObject job, java.time.Instant bootAt) {
        if (job == null || !job.has("started_at")) {
            return false;
        }
        try {
            return !java.time.Instant.parse(job.get("started_at").getAsString()).isBefore(bootAt);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    public void unbind() {
        this.server = null;
        synchronized (queue) {
            queue.clear();
            active.clear();
            live.clear();
            manualPaths.clear();
        }
    }

    public boolean isRestoreBusy() {
        return restoreBusy.get();
    }

    public void enqueueAfterScan() {
        ServerContext ctx = server;
        if (ctx == null) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(ctx);
            if (!config.backupVerifyAuto() || !config.hasBackupDirs() || !config.backupTrackingEnabled()) {
                return;
            }
            JsonObject cache = StorageHandles.opsStoreForServer(ctx.serverDirectory()).readDocument();
            if (!cache.has(OpsCacheSchema.BACKUPS_LIVE) || !cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                return;
            }
            for (String path : BackupVerifyPolicy.pathsNeedingVerify(
                    cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE))) {
                enqueueFromScan(path);
            }
            kick();
        } catch (Exception e) {
            ModRuntime.logger().debug("Backup verify enqueue failed: {}", e.toString());
        }
    }

    public void enqueue(String absolutePath) {
        if (absolutePath == null || absolutePath.isBlank()) {
            return;
        }
        absolutePath = key(absolutePath);
        synchronized (queue) {
            if (active.add(absolutePath)) {
                live.put(absolutePath, new Live());
                queue.addLast(absolutePath);
            }
        }
        kick();
    }

    /**
     * A manual Verify click. The check runs on the worker; this returns at once. A path already queued or being
     * checked is not queued again, but a click still lifts the defer-under-load rule for it.
     *
     * @return true when the path was newly queued, false when it was already queued or being checked
     */
    public ManualResult enqueueManual(String absolutePath) {
        return enqueueManual(absolutePath, null);
    }

    /**
     * @param onFinished called on the worker with the final status after the result is saved; not called when the
     *                   check is stopped or fails
     */
    public ManualResult enqueueManual(String absolutePath, java.util.function.Consumer<String> onFinished) {
        return enqueueManual(absolutePath, null, onFinished);
    }

    /**
     * @param by the account name that asked, kept with the verdict; null for none
     */
    public ManualResult enqueueManual(String absolutePath, String by,
                                      java.util.function.Consumer<String> onFinished) {
        if (absolutePath == null || absolutePath.isBlank() || !steps.bound()) {
            return ManualResult.NOT_RUNNING;
        }
        if (steps.worldStopped()) {
            return ManualResult.STOPPED;
        }
        String path = key(absolutePath);
        boolean added;
        synchronized (queue) {
            // A second click while the path is queued keeps the first admin's callback and adds this one.
            java.util.function.Consumer<String> mine = onFinished != null ? onFinished : status -> { };
            java.util.function.Consumer<String> first = manualPaths.get(path);
            manualPaths.put(path, first == null ? mine : status -> {
                first.accept(status);
                mine.accept(status);
            });
            added = active.add(path);
            if (added) {
                live.put(path, new Live());
                queue.addLast(path);
            }
            Live l = live.get(path);
            if (l != null && l.by == null && by != null && !by.isBlank()) {
                l.by = by;
            }
        }
        kick();
        return added ? ManualResult.QUEUED : ManualResult.ALREADY;
    }

    /**
     * A scan found {@code path} with no verify. The row is read again under the queue lock: a check that finished
     * after the scan read the cache has saved its verify before it left {@code active}, so it is not queued twice.
     */
    void enqueueFromScan(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        path = key(path);
        long seen;
        synchronized (queue) {
            if (active.contains(path)) {
                return;
            }
            seen = finishedCount;
        }
        // The store read is outside the lock, so a click is not held up by it. A check that finished meanwhile
        // changes the count: skip, and the next scan decides again.
        boolean has = steps.hasVerify(path);
        synchronized (queue) {
            if (!has && !active.contains(path) && finishedCount == seen) {
                active.add(path);
                live.put(path, new Live());
                queue.addLast(path);
            }
        }
    }

    public void runLightVerifyNow(String absolutePath) {
        enqueue(absolutePath);
        kick();
    }

    public void submitRestore(Runnable task) {
        if (!restoreBusy.compareAndSet(false, true)) {
            throw new IllegalStateException("busy");
        }
        executor.execute(() -> {
            try {
                task.run();
            } finally {
                restoreBusy.set(false);
            }
        });
    }

    private void kick() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        submit.accept(this::drain);
    }

    /**
     * Runs queued tasks one at a time, in order, on {@link #JOB} world jobs. At most one job works the queue; it
     * ends when the queue is empty or a jobs stop interrupts it. A task Jobs refuses to start stays queued for the
     * next world, which {@link #reset} clears.
     */
    private static final class SerialJob {
        private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean draining = new AtomicBoolean(false);

        void execute(Runnable task) {
            tasks.add(task);
            pump();
        }

        void reset() {
            tasks.clear();
            draining.set(false);
        }

        private void pump() {
            if (tasks.isEmpty() || !draining.compareAndSet(false, true)) {
                return;
            }
            try {
                CurrentJobs.get().once(JOB, Owner.WORLD, this::drainAll);
            } catch (RuntimeException refused) {
                draining.set(false);
                ModRuntime.logger().debug("Backup verify job not started: {}", refused.toString());
            }
        }

        private void drainAll() {
            // The drain finishes every queued task first, then reports the first failure to Jobs.
            RuntimeException firstFailure = null;
            while (true) {
                Runnable task;
                while (!Thread.currentThread().isInterrupted() && (task = tasks.poll()) != null) {
                    try {
                        task.run();
                    } catch (RuntimeException e) {
                        ModRuntime.logger().debug("Backup verify task failed ({}): {}", JOB, e.toString());
                        if (firstFailure == null) {
                            firstFailure = e;
                        }
                    }
                }
                draining.set(false);
                // A task added after the last poll found no running drain: take it on here.
                if (Thread.currentThread().isInterrupted() || tasks.isEmpty()
                        || !draining.compareAndSet(false, true)) {
                    if (firstFailure != null) {
                        throw firstFailure;
                    }
                    return;
                }
            }
        }
    }

    private void drain() {
        boolean hold = false;
        try {
            outer:
            while (true) {
                java.util.List<String> deferred = new java.util.ArrayList<>();
                while (true) {
                    String path;
                    synchronized (queue) {
                        path = queue.pollFirst();
                    }
                    if (path == null) {
                        break;
                    }
                    if (runChecked(path, false, new JsonObject[1])) {
                        // Deferred under load: set it aside and keep going, so a manual click behind it still runs.
                        deferred.add(path);
                    }
                }
                synchronized (queue) {
                    boolean handClick = false;
                    for (String d : deferred) {
                        queue.addLast(d);
                        handClick |= manualPaths.containsKey(d);
                    }
                    if (handClick) {
                        continue outer;
                    }
                }
                // Anything still deferred waits for the next scan kick instead of being polled again at once.
                hold = !deferred.isEmpty();
                break;
            }
        } finally {
            running.set(false);
            synchronized (queue) {
                if (!hold && !queue.isEmpty()) {
                    kick();
                }
            }
        }
    }

    /**
     * @param manual when true, skip defer-under-load
     */
    public JsonObject verifyOne(String absolutePath, boolean manual) {
        JsonObject[] out = new JsonObject[1];
        runChecked(absolutePath, manual, out);
        return out[0];
    }

    /** @return true when the check was deferred under load (the path stays queued and active) */
    private boolean runChecked(String absolutePath, boolean manual, JsonObject[] result) {
        if (absolutePath == null) {
            return false;
        }
        boolean deferred = false;
        try {
            if (!steps.bound()) {
                return false;
            }
            java.util.function.Consumer<String> onFinished;
            synchronized (queue) {
                onFinished = manualPaths.get(absolutePath);
            }
            if (!manual && onFinished == null && steps.shouldDefer()) {
                deferred = true;
                return true;
            }
            if (!steps.underBackupDirs(absolutePath)) {
                return false;
            }
            // No file or time limit. A Jobs stop (interrupt) or a stopped world ends the check; nothing is written.
            Live shown;
            synchronized (queue) {
                shown = live.get(absolutePath);
            }
            final Live progressTo = shown != null ? shown : new Live();
            JsonObject verify = steps.check(Path.of(absolutePath), steps::worldStopped, new BackupVerifier.Progress() {
                @Override
                public void step(String step) {
                    progressTo.step = step;
                }

                @Override
                public void filesSeen(long n) {
                    progressTo.filesSeen = n;
                }
            });
            // Who asked rides with the verdict (the time is already in it). The step and count never do.
            if (progressTo.by != null && !verify.has("by")) {
                verify.addProperty("by", progressTo.by);
            }
            steps.save(absolutePath, verify);
            result[0] = verify;
            steps.saved();
            if (onFinished != null) {
                onFinished.accept(verify.has("status") ? verify.get("status").getAsString() : null);
            }
        } catch (BackupVerifier.VerifyStoppedException stopped) {
            ModRuntime.logger().debug("Backup check stopped: {}", absolutePath);
        } catch (IllegalStateException e) {
            // A stopped storage handle refuses the write: the world is stopping, so nothing is written.
            if (StorageStoppedState.isStopped(e)) {
                ModRuntime.logger().debug("Backup check not saved, storage stopped: {}", absolutePath);
            } else {
                ModRuntime.logger().debug("Backup light verify failed: {}", e.toString());
                failedAfterOrBeforeSave(absolutePath, e, result);
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Backup light verify failed: {}", e.toString());
            failedAfterOrBeforeSave(absolutePath, e, result);
        } finally {
            if (!deferred) {
                finished(absolutePath);
            }
        }
        return false;
    }

    /** A throw after a good save (saved() or the audit callback) is logged; the real result is never overwritten. */
    private void failedAfterOrBeforeSave(String absolutePath, Exception e, JsonObject[] result) {
        if (result[0] != null) {
            ModRuntime.logger().warn("Backup check finished but a follow-up step failed: {}", e.toString());
            return;
        }
        endUnreadable(absolutePath, e, result);
    }

    /**
     * A check that threw ends in {@code not_checked} with a plain reason. A read error (file in use, access denied)
     * is not proof of corruption, so it is never {@code broken} and raises no backup issue. The row now has a verify,
     * so a scan does not queue it again.
     */
    private void endUnreadable(String absolutePath, Exception e, JsonObject[] result) {
        try {
            String reason = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage().strip();
            if (reason.length() > 160) {
                reason = reason.substring(0, 160);
            }
            JsonObject verify = new JsonObject();
            verify.addProperty("status", BackupVerifier.STATUS_NOT_CHECKED);
            verify.addProperty("checked_at", java.time.Instant.now().toString());
            verify.addProperty("mode", "light");
            com.google.gson.JsonArray findings = new com.google.gson.JsonArray();
            findings.add(dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                    "text.common.backup_unreadable",
                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values("reason", reason)));
            verify.add("findings", findings);
            steps.save(absolutePath, verify);
            result[0] = verify;
            steps.saved();
            java.util.function.Consumer<String> cb;
            synchronized (queue) {
                cb = manualPaths.get(absolutePath);
            }
            if (cb != null) {
                cb.accept(BackupVerifier.STATUS_NOT_CHECKED);
            }
        } catch (Exception again) {
            // A stopped storage handle or a second failure: nothing more to record.
            ModRuntime.logger().debug("Backup unreadable result not saved: {}", again.toString());
        }
    }

    private void finished(String absolutePath) {
        synchronized (queue) {
            active.remove(absolutePath);
            live.remove(absolutePath);
            manualPaths.remove(absolutePath);
            finishedCount++;
        }
    }

    /** The real steps: the bound server's config, storage and live metrics. */
    private final class LiveSteps implements Steps {
        @Override
        public boolean bound() {
            return server != null;
        }

        @Override
        public boolean shouldDefer() throws Exception {
            ReportConfig config = ModReportConfig.forServer(server);
            int players = 0;
            double mspt = 0;
            try {
                JsonObject live = LiveMetricsService.get().getLiveResponse();
                JsonObject latest = live.has("latest") && live.get("latest").isJsonObject()
                        ? live.getAsJsonObject("latest") : live;
                if (latest.has("players_online") && !latest.get("players_online").isJsonNull()) {
                    players = latest.get("players_online").getAsInt();
                }
                if (latest.has("mspt") && !latest.get("mspt").isJsonNull()) {
                    mspt = latest.get("mspt").getAsDouble();
                }
            } catch (Exception ignored) {
            }
            return BackupVerifyPolicy.shouldDeferAuto(players, mspt, config);
        }

        @Override
        public boolean underBackupDirs(String path) throws Exception {
            ReportConfig config = ModReportConfig.forServer(server);
            return BackupVerifyPolicy.isPathUnderBackupDirs(Path.of(path), config, config.serverDir());
        }

        @Override
        public JsonObject check(Path file, java.util.function.BooleanSupplier stop) {
            // The check's own listing carries file_count and size_bytes (R29): counted once on this worker, never
            // on the server thread, with no second walk.
            return BackupVerifier.lightVerify(file, stop);
        }

        @Override
        public JsonObject check(Path file, java.util.function.BooleanSupplier stop,
                                BackupVerifier.Progress progress) {
            return BackupVerifier.lightVerify(file, stop, progress);
        }

        @Override
        public void save(String path, JsonObject verify) throws Exception {
            OpsCacheWriter.applyBackupVerify(StorageHandles.opsStoreForServer(server.serverDirectory()), path, verify);
        }

        @Override
        public boolean worldStopped() {
            ServerContext ctx = server;
            if (ctx == null) {
                return true;
            }
            Path dir = ctx.serverDirectory();
            return StorageHandles.find(dir).isEmpty() && StorageHandles.closed(dir).isPresent();
        }

        @Override
        public boolean hasVerify(String path) {
            try {
                JsonObject cache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
                if (!cache.has(OpsCacheSchema.BACKUPS_LIVE) || !cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                    return true;
                }
                return !BackupVerifyPolicy.pathsNeedingVerify(cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE))
                        .contains(path);
            } catch (Exception e) {
                return true;
            }
        }

        @Override
        public void saved() throws Exception {
            OpsScanService.refreshIssuesLive(server);
        }
    }
}
