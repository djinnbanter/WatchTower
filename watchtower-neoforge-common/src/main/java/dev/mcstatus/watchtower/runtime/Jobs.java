package dev.mcstatus.watchtower.runtime;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.core.util.TestBuild;
import org.slf4j.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Owns every background thread WatchTower starts. A job has a name, an {@link Owner} and a
 * {@link JobStatus.Kind}; {@link #stopWorld} and {@link #stopAll} stop jobs in reverse start order inside one
 * shared wait, and name the ones that did not stop. After a stop, starting a job of that owner throws
 * {@link JobsStopped} until {@link #start} is called for the next world.
 *
 * <p>Every run is counted in {@link #status()}: a run that throws is caught, counted, and logged at WARN with the
 * job's name the first time (repeats log at DEBUG until a run succeeds). Counts are in memory and start again at
 * the next server start ({@link #start} after {@link #stopAll}). A run that ends because a stop or cancel
 * interrupted it is not a failure. A run still going when its stop's wait ran out keeps its line, shown as
 * stopped, until it ends; if it ends after the next server start, its result is not counted in the new start.
 *
 * <p>Test builds only ({@code -Dwatchtower.testBuild=true}): {@code -Dwatchtower.fault.job=<name>} makes every run
 * of that job fail without running its work, so the failure shows on the health line. Building a {@code Jobs}
 * in a test build logs one WARN line saying so.
 *
 * <p>Not in here (D-52): the disk writer's final flush and storage close keep their own limits and run after
 * {@link #stopAll}'s budget, outside {@code Jobs}. The name {@code disk-writer} is refused so it cannot be
 * registered by mistake.
 */
public final class Jobs {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*");
    private static final String THREAD_PREFIX = "watchtower-";
    /** Names that run outside Jobs stops (D-52): the disk writer flushes after the jobs budget. */
    private static final Set<String> OUTSIDE_JOBS = Set.of("disk-writer");

    private final Clock clock;
    private final JobExecutorFactory executors;
    private final Logger log;

    private final Object lock = new Object();
    /** Guarded by {@link #lock}. Keyed by job name. */
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** Guarded by {@link #lock}. Run after world jobs stop, in the order added. */
    private final Map<String, Runnable> worldStopHooks = new LinkedHashMap<>();
    private long nextOrder;
    private boolean worldStopped;
    private boolean allStopped;
    /** Set by {@link #stopAll}: the next {@link #start} is a new server start, so counts begin again. */
    private boolean newServerOnStart;
    /** Guarded by {@link #lock}. Goes up at each server start that zeroes the counts; a run counts only in its own. */
    private long serverCycle;
    /** Guarded by {@link #lock}. Goes up at each stop; a run that began before a stop and was interrupted is stopped, not failed. */
    private long stopCycle;
    private volatile Executor serverExecutor;
    /** Guarded by {@link #lock}. Handoffs given to the server executor that have neither run nor been refused. */
    private final List<Handoff> pendingHandoffs = new ArrayList<>();
    /** Guarded by {@link #lock}. Handoff names with no job line whose last handoff failed, so repeats log at DEBUG. */
    private final Set<String> failingHandoffs = new java.util.HashSet<>();

    public Jobs(Clock clock, JobExecutorFactory executors, Logger log) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.executors = Objects.requireNonNull(executors, "executors");
        this.log = Objects.requireNonNull(log, "log");
        TestBuild.bootWarning().ifPresent(log::warn);
    }

    /** Runs {@code work} after {@code firstDelay}, then {@code every} after each run ends. Replaces a periodic job of the same name. */
    public JobHandle periodic(String name, Owner owner, Duration every, Duration firstDelay, Runnable work) {
        return schedule(name, owner, every, firstDelay, false, work);
    }

    /** Like {@link #periodic}, but {@code every} is measured from the start of each run. */
    public JobHandle periodicAtFixedRate(String name, Owner owner, Duration every, Duration firstDelay, Runnable work) {
        return schedule(name, owner, every, firstDelay, true, work);
    }

    /** Runs {@code work} once, now. Several runs may share one name; they share one status line. */
    public JobHandle once(String name, Owner owner, Runnable work) {
        return once(name, owner, Duration.ZERO, work);
    }

    /** Runs {@code work} once, after {@code delay}. */
    public JobHandle once(String name, Owner owner, Duration delay, Runnable work) {
        checkName(name);
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(delay, "delay");
        Objects.requireNonNull(work, "work");
        synchronized (lock) {
            refuseIfStopped(name, owner);
            Entry e = entryFor(name, owner, JobStatus.Kind.ONCE);
            e.prune();
            long cycle = serverCycle;
            JobExecutorFactory.Running r = executors.submit(threadName(name), delay, () -> run(e, cycle, () -> {
                work.run();
                return null;
            }, null));
            e.tasks.add(r);
            boolean[] cancelled = {false};
            return new JobHandle(name, owner, JobStatus.Kind.ONCE, () -> {
                synchronized (lock) {
                    cancelled[0] = true;
                    r.cancel();
                    e.tasks.remove(r);
                }
            }, () -> {
                synchronized (lock) {
                    return !cancelled[0] && !r.isDone();
                }
            });
        }
    }

    /** The single-flight guard for {@code name}. The same name always answers the same object. */
    @SuppressWarnings("unchecked")
    public <T> SingleFlight<T> singleFlight(String name, Owner owner) {
        checkName(name);
        Objects.requireNonNull(owner, "owner");
        synchronized (lock) {
            Entry e = entries.get(name);
            if (e == null) {
                Entry created = newEntry(name, owner, JobStatus.Kind.SINGLE_FLIGHT);
                created.flightHandle = new SingleFlight<>(name, owner, c -> startFlight(created, c), () -> {
                    synchronized (lock) {
                        return created.flight != null;
                    }
                });
                e = created;
            } else {
                checkSame(e, owner, JobStatus.Kind.SINGLE_FLIGHT);
            }
            return (SingleFlight<T>) e.flightHandle;
        }
    }

    /**
     * Threads for code that runs its own loop or queue (the live host sampler, core code that takes a
     * {@link ThreadFactory}). Each thread is a daemon named {@code watchtower-<name>}; a stop interrupts and waits
     * for it. After a stop, {@code newThread} throws {@link JobsStopped}. An executor built on these threads must
     * also be passed to {@link #executor}, or a stop cannot end its idle workers. Not for the disk writer (D-52).
     */
    public ThreadFactory threadFactory(String name, Owner owner) {
        checkName(name);
        Objects.requireNonNull(owner, "owner");
        synchronized (lock) {
            checkFree(name, owner, JobStatus.Kind.THREAD);
        }
        return body -> newOwnThread(name, owner, JobStatus.Kind.THREAD, body);
    }

    /** Threads for a pool (the HTTP pool). Server-owned; {@link #stopAll} stops them after every other job. */
    public ThreadFactory poolThreadFactory(String name) {
        checkName(name);
        synchronized (lock) {
            checkFree(name, Owner.SERVER, JobStatus.Kind.POOL);
        }
        return body -> newOwnThread(name, Owner.SERVER, JobStatus.Kind.POOL, body);
    }

    /**
     * Registers an executor the caller built (usually on {@link #threadFactory} threads) under a {@code THREAD}
     * line, so a stop calls {@code shutdownNow()} on it and waits for it inside the shared budget. Returns it.
     * Refused after a stop with {@link JobsStopped}; the executor is shut down first, so it is not left running.
     */
    public <S extends ExecutorService> S executor(String name, Owner owner, S service) {
        return register(name, owner, JobStatus.Kind.THREAD, service);
    }

    /** Like {@link #executor}, for a pool (the HTTP pool): server-owned, stopped after every other job. */
    public <S extends ExecutorService> S poolExecutor(String name, S service) {
        return register(name, Owner.SERVER, JobStatus.Kind.POOL, service);
    }

    /** The server thread's executor ({@code ServerContext::execute}), or null when no server is running. */
    public void bindServerExecutor(Executor serverExecutor) {
        this.serverExecutor = serverExecutor;
    }

    /** {@link #onServerThread(String, Runnable, Runnable)} with nothing to release. */
    public boolean onServerThread(String name, Runnable work) {
        return onServerThread(name, work, null);
    }

    /**
     * Hands {@code work} to the server thread, once. The work runs only on the bound server thread
     * ({@link ServerThread#isCurrent()}) while world jobs are not stopped. Otherwise it is refused: {@code onRefused}
     * runs exactly once and the work never runs. That covers no server bound, {@code execute} throwing (counted as
     * a failure on the line of that name, if one exists), an executor that runs the task inline on another thread
     * (a stopped {@code MinecraftServer} does), and a task still queued when world jobs stop ({@link #stopWorld}
     * and {@link #stopAll} refuse every handoff that has not run). Returns false when the handoff was refused before
     * this method returned.
     *
     * <p>{@code onRefused} is where a caller ends the lock it took before calling. When the work does run,
     * {@code onRefused} is not called, even if the work throws: the work owns its own release then.
     *
     * <p>A handoff does not make a status line or reserve {@code name}: a failure counts on an existing line of that
     * name (a single-flight, periodic or thread job). When there is none it is only logged: WARN once per name,
     * DEBUG for repeats until a handoff of that name runs cleanly.
     */
    public boolean onServerThread(String name, Runnable work, Runnable onRefused) {
        checkName(name);
        Objects.requireNonNull(work, "work");
        Handoff h = new Handoff(name, work, onRefused);
        Executor exec = serverExecutor;
        synchronized (lock) {
            if (exec == null || isStopped(Owner.WORLD)) {
                h.settled.set(true);
            } else {
                pendingHandoffs.add(h);
            }
        }
        if (h.settled.get()) {
            refused(name, onRefused);
            return false;
        }
        try {
            exec.execute(() -> runHandoff(h));
        } catch (RuntimeException | Error ex) {
            boolean mine;
            Entry e;
            synchronized (lock) {
                pendingHandoffs.remove(h);
                mine = h.settled.compareAndSet(false, true);
                e = entries.get(name);
            }
            handoffFailed(name, e, ex);
            if (mine) {
                refused(name, onRefused);
            }
            if (ex instanceof VirtualMachineError vme) {
                throw vme;
            }
            return false;
        }
        return !h.refused;
    }

    private void runHandoff(Handoff h) {
        boolean run;
        boolean refuse = false;
        Entry e;
        synchronized (lock) {
            pendingHandoffs.remove(h);
            boolean allowed = !isStopped(Owner.WORLD) && ServerThread.isCurrent();
            run = allowed && h.settled.compareAndSet(false, true);
            if (!allowed && h.settled.compareAndSet(false, true)) {
                refuse = true;
                h.refused = true;
            }
            e = entries.get(h.name);
        }
        if (refuse) {
            refused(h.name, h.onRefused);
        }
        if (!run) {
            return;
        }
        try {
            h.work.run();
            if (e == null) {
                synchronized (lock) {
                    failingHandoffs.remove(h.name);
                }
            }
        } catch (Throwable t) {
            handoffFailed(h.name, e, t);
            if (t instanceof VirtualMachineError vme) {
                throw vme;
            }
        }
    }

    private void handoffFailed(String name, Entry e, Throwable failure) {
        if (e != null) {
            finish(e, failure, false);
            return;
        }
        boolean warn;
        synchronized (lock) {
            warn = failingHandoffs.add(name);
        }
        String line = RulebookText.say("text.common.job_failed", RulebookText.values("job", name, "error", describe(failure)));
        if (warn) {
            log.warn(line, failure);
        } else {
            log.debug(line, failure);
        }
    }

    /** Refuses every handoff the server has not run yet. Call with world jobs already marked stopped. */
    private void refusePendingHandoffs() {
        List<Handoff> drop = new ArrayList<>();
        synchronized (lock) {
            for (Handoff h : pendingHandoffs) {
                if (h.settled.compareAndSet(false, true)) {
                    h.refused = true;
                    drop.add(h);
                }
            }
            pendingHandoffs.clear();
        }
        for (Handoff h : drop) {
            refused(h.name, h.onRefused);
        }
    }

    /** Runs {@code clear} each time world jobs stop, after they stop (world caches). The same name replaces. */
    public void onWorldStop(String name, Runnable clear) {
        checkName(name);
        Objects.requireNonNull(clear, "clear");
        synchronized (lock) {
            worldStopHooks.put(name, clear);
        }
    }

    /** Stops world jobs (reverse start order), waits up to {@code wait} in all, then runs the world-stop hooks. */
    public StopReport stopWorld(Duration wait) {
        Instant deadline = clock.instant().plus(wait);
        List<String> stopped = new ArrayList<>();
        List<String> stillRunning = new ArrayList<>();
        synchronized (lock) {
            worldStopped = true;
            stopCycle++;
        }
        refusePendingHandoffs();
        stopPhase(Owner.WORLD, false, deadline, stopped, stillRunning);
        runWorldStopHooks();
        return new StopReport(stopped, stillRunning);
    }

    /**
     * Stops world jobs, runs the world-stop hooks, then server jobs, then pool threads, all inside one wait of
     * {@code wait}. A job still running when the wait runs out is named in {@code stillRunning} and left as a daemon.
     */
    public StopReport stopAll(Duration wait) {
        Instant deadline = clock.instant().plus(wait);
        List<String> stopped = new ArrayList<>();
        List<String> stillRunning = new ArrayList<>();
        synchronized (lock) {
            allStopped = true;
            worldStopped = true;
            newServerOnStart = true;
            stopCycle++;
        }
        refusePendingHandoffs();
        stopPhase(Owner.WORLD, false, deadline, stopped, stillRunning);
        runWorldStopHooks();
        stopPhase(Owner.SERVER, false, deadline, stopped, stillRunning);
        stopPhase(Owner.SERVER, true, deadline, stopped, stillRunning);
        return new StopReport(stopped, stillRunning);
    }

    /**
     * True once jobs of {@code owner} are stopped ({@link #stopWorld} or {@link #stopAll}) and not started again. A
     * caller that ends its own thread after a stop reads this to skip a second wait: the stop already waited for the
     * thread inside its budget and named it if it was still running.
     */
    public boolean hasStopped(Owner owner) {
        Objects.requireNonNull(owner, "owner");
        synchronized (lock) {
            return isStopped(owner);
        }
    }

    /** Lets jobs start again (the next world, or the next server after {@link #stopAll}, which also zeroes counts). */
    public void start() {
        synchronized (lock) {
            worldStopped = false;
            allStopped = false;
            if (newServerOnStart) {
                newServerOnStart = false;
                serverCycle++;
                for (Entry e : entries.values()) {
                    e.resetCounts();
                }
            }
        }
    }

    /** One line per job, in start order. */
    public List<JobStatus> status() {
        synchronized (lock) {
            // A left-over line goes once its last run has ended.
            entries.values().removeIf(e -> {
                if (!e.leftOver) {
                    return false;
                }
                e.prune();
                if (!e.tasks.isEmpty()) {
                    return false;
                }
                e.removed = true;
                return true;
            });
            return entries.values().stream()
                    .sorted(Comparator.comparingLong(e -> e.order))
                    .map(this::statusOf)
                    .toList();
        }
    }

    // --- internals ---

    private JobHandle schedule(String name, Owner owner, Duration every, Duration firstDelay, boolean fixedRate, Runnable work) {
        checkName(name);
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(every, "every");
        Objects.requireNonNull(firstDelay, "firstDelay");
        Objects.requireNonNull(work, "work");
        if (every.isZero() || every.isNegative()) {
            throw new IllegalArgumentException("every must be positive: " + every);
        }
        synchronized (lock) {
            refuseIfStopped(name, owner);
            Entry old = entries.get(name);
            if (old != null) {
                checkSame(old, owner, JobStatus.Kind.PERIODIC);
            }
            Entry e = new Entry(name, owner, JobStatus.Kind.PERIODIC, nextOrder++);
            long cycle = serverCycle;
            JobExecutorFactory.Running r = executors.schedule(threadName(name), firstDelay, every, fixedRate, () -> run(e, cycle, () -> {
                work.run();
                return null;
            }, null));
            if (old != null) {
                old.removed = true;
                old.tasks.forEach(JobExecutorFactory.Running::cancel);
                // A left-over run of the last cycle stays tracked, so the next stop waits for it again.
                old.tasks.stream().filter(t -> !t.isDone()).forEach(e.tasks::add);
                entries.remove(name);
            }
            e.tasks.add(r);
            entries.put(name, e);
            return new JobHandle(name, owner, JobStatus.Kind.PERIODIC, () -> {
                synchronized (lock) {
                    if (!e.removed) {
                        e.removed = true;
                        e.tasks.forEach(JobExecutorFactory.Running::cancel);
                        entries.remove(name, e);
                    }
                }
            }, () -> {
                synchronized (lock) {
                    return !e.removed;
                }
            });
        }
    }

    private SingleFlight.Start<?> startFlight(Entry e, Callable<?> work) {
        Objects.requireNonNull(work, "work");
        CompletableFuture<Object> result = new CompletableFuture<>();
        synchronized (lock) {
            refuseIfStopped(e.name, e.owner);
            if (e.flight != null) {
                return new SingleFlight.AlreadyRunning<>();
            }
            e.flight = result;
            try {
                e.prune();
                long cycle = serverCycle;
                e.tasks.add(executors.submit(threadName(e.name), Duration.ZERO, () -> run(e, cycle, work, result)));
            } catch (RuntimeException | Error ex) {
                e.flight = null;
                throw ex;
            }
        }
        return new SingleFlight.Started<>(result);
    }

    private <S extends ExecutorService> S register(String name, Owner owner, JobStatus.Kind kind, S service) {
        checkName(name);
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(service, "service");
        synchronized (lock) {
            if (isStopped(owner)) {
                service.shutdownNow();
                throw new JobsStopped(name, owner);
            }
            Entry e = entryFor(name, owner, kind);
            e.prune();
            e.tasks.add(new ServiceRunning(service));
        }
        return service;
    }

    private Thread newOwnThread(String name, Owner owner, JobStatus.Kind kind, Runnable body) {
        Objects.requireNonNull(body, "body");
        synchronized (lock) {
            refuseIfStopped(name, owner);
            Entry e = entryFor(name, owner, kind);
            e.prune();
            long cycle = serverCycle;
            JobExecutorFactory.OwnThread t = executors.newThread(threadName(name), () -> run(e, cycle, () -> {
                body.run();
                return null;
            }, null));
            e.tasks.add(t);
            return t.thread();
        }
    }

    /**
     * One counted run. {@code flight}, when set, is the single-flight result: the flight is released before the
     * result completes, so a caller that waits on it can start the next run at once.
     */
    private void run(Entry e, long serverAtStart, Callable<?> work, CompletableFuture<Object> flight) {
        long stopAtStart;
        synchronized (lock) {
            e.running++;
            stopAtStart = stopCycle;
        }
        Object value = null;
        Throwable failure = null;
        try {
            if (TestBuild.faultsJob(e.name)) {
                throw new JobFault(e.name);
            }
            value = work.call();
        } catch (Throwable t) {
            failure = t;
        } finally {
            boolean count;
            boolean stopInterrupt;
            synchronized (lock) {
                e.running--;
                if (flight != null && e.flight == flight) {
                    e.flight = null;
                }
                count = serverAtStart == serverCycle;
                stopInterrupt = failure != null && isInterrupt(failure)
                        && (stopAtStart != stopCycle || e.removed || isStopped(e.owner));
            }
            if (!count) {
                log.debug("job {} ended after the server it started in; not counted", e.name, failure);
            } else if (stopInterrupt) {
                log.debug("job {} ended by a stop", e.name, failure);
                finishStopped(e);
            } else {
                finish(e, failure, true);
            }
        }
        if (flight != null) {
            if (failure == null) {
                flight.complete(value);
            } else {
                flight.completeExceptionally(failure);
            }
        }
        if (failure instanceof VirtualMachineError vme) {
            throw vme;
        }
    }

    /** A run the stop interrupted: counted as a run, neither a success nor a failure. */
    private void finishStopped(Entry e) {
        synchronized (lock) {
            e.runs++;
        }
    }

    /** True when {@code t}, or a cause of it, is how an interrupt shows: the stop's or a cancel's. */
    private static boolean isInterrupt(Throwable t) {
        int depth = 0;
        for (Throwable c = t; c != null && depth < 16; c = c.getCause(), depth++) {
            if (c instanceof InterruptedException
                    || c instanceof java.nio.channels.ClosedByInterruptException
                    || c instanceof java.nio.channels.FileLockInterruptionException
                    || (c instanceof java.io.InterruptedIOException && !(c instanceof java.net.SocketTimeoutException))) {
                return true;
            }
        }
        return false;
    }

    private void finish(Entry e, Throwable failure, boolean ran) {
        boolean warn = false;
        String error = null;
        synchronized (lock) {
            Instant now = clock.instant();
            if (ran) {
                e.runs++;
            }
            if (failure == null) {
                e.lastOkAt = now;
                e.failing = false;
            } else {
                error = describe(failure);
                e.failures++;
                e.lastErrorAt = now;
                e.lastError = error;
                warn = !e.failing;
                e.failing = true;
            }
        }
        if (failure != null) {
            String line = RulebookText.say("text.common.job_failed", RulebookText.values("job", e.name, "error", error));
            if (warn) {
                log.warn(line, failure);
            } else {
                log.debug(line, failure);
            }
        }
    }

    private void stopPhase(Owner owner, boolean pools, Instant deadline, List<String> stopped, List<String> stillRunning) {
        List<Entry> victims = new ArrayList<>();
        Map<Entry, List<JobExecutorFactory.Running>> live = new LinkedHashMap<>();
        synchronized (lock) {
            if (owner == Owner.WORLD) {
                worldStopped = true;
            }
            entries.values().stream()
                    .filter(e -> e.owner == owner && (e.kind == JobStatus.Kind.POOL) == pools)
                    .sorted(Comparator.comparingLong((Entry e) -> e.order).reversed())
                    .forEach(victims::add);
            for (Entry e : victims) {
                List<JobExecutorFactory.Running> tasks = e.tasks.stream().filter(t -> !t.isDone()).toList();
                tasks.forEach(JobExecutorFactory.Running::cancel);
                if (!tasks.isEmpty()) {
                    live.put(e, tasks);
                }
            }
        }
        boolean interrupted = false;
        Set<Entry> outlived = new java.util.HashSet<>();
        for (Map.Entry<Entry, List<JobExecutorFactory.Running>> m : live.entrySet()) {
            boolean done = true;
            for (JobExecutorFactory.Running t : m.getValue()) {
                Duration left = Duration.between(clock.instant(), deadline);
                if (left.isNegative()) {
                    left = Duration.ZERO;
                }
                try {
                    if (interrupted ? !t.isDone() : !t.awaitDone(left)) {
                        done = false;
                    }
                } catch (InterruptedException ie) {
                    interrupted = true;
                    if (!t.isDone()) {
                        done = false;
                    }
                }
            }
            (done ? stopped : stillRunning).add(m.getKey().name);
            if (!done) {
                outlived.add(m.getKey());
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        synchronized (lock) {
            for (Entry e : victims) {
                e.prune();
                if (e.kind == JobStatus.Kind.SINGLE_FLIGHT) {
                    if (e.tasks.isEmpty() && e.flight != null) {
                        CompletableFuture<Object> f = e.flight;
                        e.flight = null;
                        f.cancel(false);
                    }
                } else if (outlived.contains(e)) {
                    // Still running after the wait: keep the line, shown as stopped, until the run ends.
                    e.leftOver = true;
                } else if (entries.get(e.name) == e) {
                    e.removed = true;
                    entries.remove(e.name);
                }
            }
        }
    }

    private void runWorldStopHooks() {
        List<Map.Entry<String, Runnable>> hooks;
        synchronized (lock) {
            hooks = new ArrayList<>(worldStopHooks.entrySet());
        }
        for (Map.Entry<String, Runnable> h : hooks) {
            try {
                h.getValue().run();
            } catch (RuntimeException | LinkageError ex) {
                log.warn(RulebookText.say("text.common.job_failed",
                        RulebookText.values("job", h.getKey(), "error", describe(ex))), ex);
            }
        }
    }

    private void refused(String name, Runnable onRefused) {
        if (onRefused == null) {
            return;
        }
        try {
            onRefused.run();
        } catch (RuntimeException ex) {
            log.debug("onRefused for job {} threw", name, ex);
        }
    }

    private boolean isStopped(Owner owner) {
        return allStopped || (owner == Owner.WORLD && worldStopped);
    }

    private void refuseIfStopped(String name, Owner owner) {
        if (isStopped(owner)) {
            throw new JobsStopped(name, owner);
        }
    }

    private Entry entryFor(String name, Owner owner, JobStatus.Kind kind) {
        Entry e = entries.get(name);
        if (e == null) {
            return newEntry(name, owner, kind);
        }
        checkSame(e, owner, kind);
        e.leftOver = false;
        return e;
    }

    private void checkFree(String name, Owner owner, JobStatus.Kind kind) {
        Entry e = entries.get(name);
        if (e != null) {
            checkSame(e, owner, kind);
        }
    }

    private Entry newEntry(String name, Owner owner, JobStatus.Kind kind) {
        Entry e = new Entry(name, owner, kind, nextOrder++);
        entries.put(name, e);
        return e;
    }

    private static void checkSame(Entry e, Owner owner, JobStatus.Kind kind) {
        if (e.owner != owner || e.kind != kind) {
            throw new IllegalArgumentException("job " + e.name + " is already a " + e.kind + " job of " + e.owner
                    + "; it cannot also be a " + kind + " job of " + owner);
        }
    }

    private static void checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("job names are lower-case letters, digits and dashes: " + name);
        }
        if (OUTSIDE_JOBS.contains(name)) {
            throw new IllegalArgumentException(name + " runs outside Jobs: its flush comes after the jobs budget (D-52)");
        }
    }

    private static String threadName(String name) {
        return THREAD_PREFIX + name;
    }

    private static String describe(Throwable t) {
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }

    private JobStatus statusOf(Entry e) {
        JobStatus.State state;
        if (isStopped(e.owner) || e.leftOver) {
            state = JobStatus.State.STOPPED;
        } else if (e.running > 0 || e.flight != null) {
            state = JobStatus.State.RUNNING;
        } else {
            state = JobStatus.State.WAITING;
        }
        return new JobStatus(e.name, e.owner, e.kind, state, e.lastOkAt, e.lastErrorAt, e.lastError, e.runs, e.failures);
    }

    /** One job's line. Every field is guarded by {@link #lock}. */
    private static final class Entry {
        final String name;
        final Owner owner;
        final JobStatus.Kind kind;
        final long order;
        final List<JobExecutorFactory.Running> tasks = new ArrayList<>();
        int running;
        long runs;
        long failures;
        Instant lastOkAt;
        Instant lastErrorAt;
        String lastError;
        /** True after a failure until the next good run, so repeats log at DEBUG. */
        boolean failing;
        boolean removed;
        /** Set when a stop's wait ran out with a run still going; the line stays until it ends. */
        boolean leftOver;
        SingleFlight<?> flightHandle;
        /** The running single-flight's result, or null when no flight is up. */
        CompletableFuture<Object> flight;

        Entry(String name, Owner owner, JobStatus.Kind kind, long order) {
            this.name = name;
            this.owner = owner;
            this.kind = kind;
            this.order = order;
        }

        void prune() {
            tasks.removeIf(JobExecutorFactory.Running::isDone);
        }

        void resetCounts() {
            runs = 0;
            failures = 0;
            lastOkAt = null;
            lastErrorAt = null;
            lastError = null;
            failing = false;
        }
    }

    /** One {@link #onServerThread} call. {@code settled} makes the run and the refusal exclude each other. */
    private static final class Handoff {
        final String name;
        final Runnable work;
        final Runnable onRefused;
        final AtomicBoolean settled = new AtomicBoolean();
        /** Set (before settling is seen) when this handoff was refused rather than run. */
        volatile boolean refused;

        Handoff(String name, Runnable work, Runnable onRefused) {
            this.name = name;
            this.work = work;
            this.onRefused = onRefused;
        }
    }

    /** A registered executor: cancel is {@code shutdownNow()}, done is terminated. */
    private record ServiceRunning(ExecutorService service) implements JobExecutorFactory.Running {
        @Override
        public void cancel() {
            service.shutdownNow();
        }

        @Override
        public boolean awaitDone(Duration wait) throws InterruptedException {
            return service.awaitTermination(Math.max(0L, wait.toNanos()), TimeUnit.NANOSECONDS);
        }

        @Override
        public boolean isDone() {
            return service.isTerminated();
        }
    }

    /** What a faulted run throws in a test build. */
    private static final class JobFault extends RuntimeException {
        JobFault(String name) {
            super("fault switch -Dwatchtower.fault.job=" + name);
        }
    }
}
