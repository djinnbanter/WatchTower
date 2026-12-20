package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStore;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Everything storage-shaped for one world, found by {@link StorageHandles#of}. It holds the seven store
 * references ({@link SwappableStores}) and the {@link ThreadFactory} storage threads are made with (D12: core
 * takes a plain factory and never calls {@code Jobs.threadFactory}).
 *
 * <p>Two ways to read a store, on purpose:
 * <ul>
 *   <li>{@link #ops()} and the other six accessors give the stable <em>view</em>. A caller that keeps it keeps
 *       working across {@link #rebindToMemory}: writes after the rebind go to memory.</li>
 *   <li>{@link #current} gives the raw installed store. The old path-keyed registries ({@code OpsStores.at} and
 *       the six like it) read this, so their callers see exactly what they saw before, including
 *       {@code instanceof} checks. Most callers use the views; the few that must see the real store use this.</li>
 * </ul>
 *
 * <p>Nothing here takes the ops or state path locks (I8). A swap is one atomic set under the slot's own monitor.
 * A rebind never waits for an open {@code StateManager.batch}; the batch reads the state slot's sequence lock
 * (D22) and waits for, or re-runs after, the move instead.
 *
 * <p>This class names neither engine's store classes: SQLite stores are copied through {@link CopiesToMemory},
 * and the JSON defaults live in {@link JsonDefaultStores}.
 */
public final class StorageHandle {

    /** What a caller of {@link #rebindToMemory} can hook into. All defaults do nothing. */
    public interface RebindListener {
        /** Called before each store is copied; a test can throw here to fail that store's copy. */
        default void beforeCopy(String name) {
        }

        /** Called after a store was copied and before its slot is swapped; a test holds the window open here. */
        default void afterCopy(String name) {
        }

        /** Called when a store's copy threw. That store starts empty in memory; the rest still switch. */
        default void copyFailed(String name, Throwable cause) {
        }

        /**
         * True when the handle should also move the rollup slot, using {@link #rollupsToMemory}. False (the
         * default) leaves rollups alone: the live metrics service owns them and swaps them itself through
         * {@code MetricsStores.bind}.
         */
        default boolean movesRollups() {
            return false;
        }

        /** The in-memory twin of the current rollup source. Null keeps the current one. */
        default RollupSource rollupsToMemory(RollupSource current) {
            return null;
        }
    }

    /**
     * What the live metrics service gives the handle so the charts follow a move to memory. {@code copy} true asks
     * for the current points and rollups to be copied; false starts the charts empty. The handle calls it with
     * true first and, if that throws, with false.
     */
    public interface MemoryObserver {
        void movedToMemory(boolean copy);
    }

    private final Path serverDir;
    private final String key;
    private final ThreadFactory threadFactory;
    private final SwappableStores stores;
    private volatile boolean closed;
    private volatile Duration moveWait = Duration.ofSeconds(10);

    StorageHandle(Path serverDir, String key, ThreadFactory threadFactory) {
        this.serverDir = serverDir;
        this.key = key;
        this.threadFactory = threadFactory;
        this.stores = new SwappableStores(serverDir, new JsonDefaultStores(), () -> engine != Engine.JSON);
        this.metricsView = newMetricsView();
    }

    /** Which engine this world's stores are on (D29). MEMORY is a degraded world: nothing reaches a file or a database. */
    public enum Engine { JSON, SQLITE, MEMORY }

    private volatile Engine engine = Engine.JSON;
    private volatile StorageHealth health = new StorageHealth();
    private volatile SqliteEngine sqliteEngine;
    private final MetricsStore metricsView;
    private final StorageFacts facts = new StorageFacts(this);
    private volatile MemoryObserver memoryObserver;

    private MetricsStore newMetricsView() {
        return (MetricsStore) java.lang.reflect.Proxy.newProxyInstance(
            MetricsStore.class.getClassLoader(), new Class<?>[] {MetricsStore.class}, (proxy, method, args) -> {
                // The view is one object for as long as the handle lives: equality, hash and text do not
                // follow the store it reads, which changes at a rebind.
                if (method.getDeclaringClass() == Object.class) {
                    switch (method.getName()) {
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            Object now = stores.current(Kind.ROLLUPS);
                            return "metrics view over "
                                    + (now == null ? "none installed" : now.getClass().getSimpleName());
                        default:
                            break;
                    }
                }
                Object cur = stores.current(Kind.ROLLUPS);
                if (!(cur instanceof MetricsStore store)) {
                    if (closed) {
                        // a stopped world says so in the one sentence callers tell apart from other faults (D33, D34)
                        throw new IllegalStateException(SwappableStores.STOPPED_MESSAGE);
                    }
                    throw new IllegalStateException("The live metrics store is not installed yet.");
                }
                try {
                    return method.invoke(store, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }

    /**
     * The engine this handle is on. A new handle starts on JSON. The kind leads the slots during a rebind:
     * {@link #rebindToMemory} sets MEMORY before the first slot moves, so for a moment the kind says MEMORY while a
     * slot still holds its SQLite or JSON store. A reader that needs the store itself asks the slot.
     */
    public Engine engine() {
        return engine;
    }

    /** Set by the code that opens the engine (SQLITE) once its stores are installed. */
    public void engine(Engine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** Sets the kind and the SQLite engine behind it in one call; the engine is null for JSON and memory worlds. */
    public void engine(Engine engine, SqliteEngine sqlite) {
        this.sqliteEngine = sqlite;
        engine(engine);
    }

    /** The open SQLite engine, or null. It stays set after a rebind to memory (the engine is still open then). */
    public SqliteEngine sqliteEngine() {
        return sqliteEngine;
    }

    /** Forgets the SQLite engine, as a stop does. The kind is left alone. */
    public void detachSqlite() {
        this.sqliteEngine = null;
    }

    /** True when the database is open and saving but its start-up check ran out of time (D15). */
    public boolean healthUnknown() {
        SqliteEngine e = sqliteEngine;
        return e != null && e.quickCheckTimedOut();
    }

    /**
     * Sets who follows a move to memory with the live charts (the live metrics service). The latest caller wins;
     * null clears it. A rebind that moves the rollup slot itself ({@link RebindListener#movesRollups}) does not
     * call it.
     */
    public void memoryObserver(MemoryObserver observer) {
        this.memoryObserver = observer;
    }

    private void chartsToMemory(RebindListener listener) {
        MemoryObserver observer = memoryObserver;
        if (observer == null) {
            return;
        }
        try {
            listener.beforeCopy("live charts");
            observer.movedToMemory(true);
        } catch (Throwable t) {
            try {
                observer.movedToMemory(false);
            } catch (Throwable ignored) {
                // an empty memory store has nothing to fail on
            }
            try {
                listener.copyFailed("live charts", t);
            } catch (Throwable ignored) {
                // reporting must not stop the switch
            }
        }
    }

    /** The last move, skipped files and engine availability for this world. One per handle. */
    public StorageFacts facts() {
        return facts;
    }

    /** Why the SQLite engine is degraded, if it is. One per handle. */
    public StorageHealth health() {
        return health;
    }

    /** Starts a fresh health record, as a new open does, and returns it. */
    public StorageHealth resetHealth() {
        StorageHealth fresh = new StorageHealth();
        this.health = fresh;
        return fresh;
    }

    /**
     * A new live metrics store for what this world is on now: SQLite over the engine's writer, or an in-memory
     * store for a degraded world. Null for a JSON world: its charts live in files and the caller keeps its own
     * file store. Nothing is installed; the caller installs the result with {@link #install}.
     */
    public MetricsStore newMetricsStore() {
        return MetricsStoreMaker.forWorld(engine, sqliteEngine);
    }

    /**
     * The live metrics store, as a stable view: it keeps working across {@link #rebindToMemory}, and reads
     * whichever store the rollups slot holds when the call is made. Calls fail with an IllegalStateException
     * until a store is installed; check {@link #isMetricsBound()} first.
     */
    public MetricsStore metrics() {
        return metricsView;
    }

    public boolean isMetricsBound() {
        return stores.current(Kind.ROLLUPS) instanceof MetricsStore;
    }

    public Path serverDir() {
        return serverDir;
    }

    /** The normalised absolute server directory this handle is registered under (D16). */
    String key() {
        return key;
    }

    /** The slot holder, for tests in this package that compare views. */
    SwappableStores stores() {
        return stores;
    }

    /** The plain factory storage threads are made with (D12). */
    public ThreadFactory threadFactory() {
        return threadFactory;
    }

    public OpsStore ops() {
        return stores.ops();
    }

    public StateStore state() {
        return stores.state();
    }

    public AuditStore audit() {
        return stores.audit();
    }

    public IncidentStore incidents() {
        return stores.incidents();
    }

    public ReportStore reports() {
        return stores.reports();
    }

    public SnapshotStore snapshots() {
        return stores.snapshots();
    }

    public RollupSource rollups() {
        return stores.rollups();
    }

    /** The raw installed store for {@code kind}, or null while that slot is unbound. */
    public Object current(Kind kind) {
        return stores.current(kind);
    }

    public boolean isBound(Kind kind) {
        return stores.isBound(kind);
    }

    /** The state slot's sequence-lock generation: odd while a move runs, even when settled (D22). */
    public long stateGeneration() {
        return stores.generation(Kind.STATE);
    }

    /** How long a state batch waits for a rebind that is moving the state slot (D21). Ten seconds by default. */
    public Duration moveWait() {
        return moveWait;
    }

    /** Changes the wait in {@link #moveWait()}. Tests in this package use a short one (M8). */
    void moveWait(Duration wait) {
        this.moveWait = Objects.requireNonNull(wait, "wait");
    }

    /** Installs {@code store} in {@code kind}'s slot. The views follow at once. */
    public void install(Kind kind, Object store) {
        Objects.requireNonNull(store, "store");
        stores.swap(kind, store);
    }

    /** Empties {@code kind}'s slot. */
    public void unbind(Kind kind) {
        stores.unbind(kind);
    }

    public void unbindAll() {
        for (Kind kind : Kind.values()) {
            stores.unbind(kind);
        }
    }

    /**
     * Copies each installed store to memory and swaps its slot straight after its copy. State goes first, so the
     * ops counter, which counts through the state store, keeps counting from the copied value. Each store has
     * its own guard: a copy that throws installs an empty memory store for that slot, reports it to
     * {@code listener} and does not stop the others (Ruling 45). A slot that is not bound stays unbound.
     */
    public void rebindToMemory(RebindListener listener) {
        Objects.requireNonNull(listener, "listener");
        engine = Engine.MEMORY;
        Path statePath = WatchtowerFiles.state(serverDir);
        move(Kind.STATE, "state", listener,
                cur -> copyOrKeep(cur, InMemoryStateStore.seeded(new JsonObject())),
                () -> InMemoryStateStore.seeded(new JsonObject()));
        move(Kind.OPS, "the ops data", listener,
                cur -> copyOrKeep(cur, emptyOps(statePath)),
                () -> emptyOps(statePath));
        move(Kind.AUDIT, "the audit log", listener,
                cur -> copyOrKeep(cur, InMemoryAuditStore.seeded(List.of())),
                () -> InMemoryAuditStore.seeded(List.of()));
        move(Kind.INCIDENTS, "incidents", listener,
                cur -> copyOrKeep(cur, InMemoryIncidentStore.seeded(Map.of(), Map.of())),
                () -> InMemoryIncidentStore.seeded(Map.of(), Map.of()));
        move(Kind.REPORTS, "reports", listener,
                cur -> copyOrKeep(cur, InMemoryReportStore.seeded(List.of())),
                () -> InMemoryReportStore.seeded(List.of()));
        move(Kind.SNAPSHOTS, "snapshots", listener,
                cur -> copyOrKeep(cur, InMemorySnapshotStore.seeded(Map.of(), Map.of())),
                () -> InMemorySnapshotStore.seeded(Map.of(), Map.of()));
        if (listener.movesRollups() && stores.isBound(Kind.ROLLUPS)) {
            move(Kind.ROLLUPS, "live charts", listener,
                    cur -> {
                        RollupSource twin = listener.rollupsToMemory((RollupSource) cur);
                        return twin == null ? (RollupSource) cur : twin;
                    },
                    () -> (RollupSource) stores.current(Kind.ROLLUPS));
        } else if (!listener.movesRollups()) {
            chartsToMemory(listener);
        }
    }

    /**
     * A boot that went straight to degraded mode: nothing was read from the database, so the six record slots
     * start empty in memory. Rollups are left to the live metrics service.
     */
    public void bindEmptyMemory() {
        bindEmptyMemory(new RebindListener() {
        });
    }

    /** As {@link #bindEmptyMemory()}; {@code listener} sees the live charts' copy, as in {@link #rebindToMemory}. */
    public void bindEmptyMemory(RebindListener listener) {
        Objects.requireNonNull(listener, "listener");
        // First: a reader that arrives while the slots fill gets the stopped answer, never a JSON store (R65 T10).
        engine = Engine.MEMORY;
        Path statePath = WatchtowerFiles.state(serverDir);
        stores.swap(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        stores.swap(Kind.OPS, emptyOps(statePath));
        stores.swap(Kind.AUDIT, InMemoryAuditStore.seeded(List.of()));
        stores.swap(Kind.INCIDENTS, InMemoryIncidentStore.seeded(Map.of(), Map.of()));
        stores.swap(Kind.REPORTS, InMemoryReportStore.seeded(List.of()));
        stores.swap(Kind.SNAPSHOTS, InMemorySnapshotStore.seeded(Map.of(), Map.of()));
        chartsToMemory(listener);
    }

    private static OpsStore emptyOps(Path statePath) {
        return InMemoryOpsStore.seeded(OpsCacheReader.empty(), statePath);
    }

    /**
     * A store that can copy itself (SQLite) gives its memory copy; a store that is already in memory stays as it
     * is; anything else (a JSON store) starts empty.
     */
    @SuppressWarnings("unchecked")
    private static <T> T copyOrKeep(Object current, T empty) {
        if (current instanceof CopiesToMemory copies) {
            return (T) copies.toMemory();
        }
        return current instanceof MemoryBacked ? (T) current : empty;
    }

    private <T> void move(Kind kind, String name, RebindListener listener, Function<Object, T> copy,
            Supplier<T> empty) {
        if (stores.current(kind) == null) {
            return;
        }
        stores.beginMove(kind);
        try {
            // Read after beginMove: a second rebind of the same slot waits there and must copy what the first left.
            Object cur = stores.current(kind);
            if (cur == null) {
                return;
            }
            T next;
            try {
                listener.beforeCopy(name);
                next = copy.apply(cur);
                listener.afterCopy(name);
            } catch (Throwable t) {
                next = empty.get();
                try {
                    listener.copyFailed(name, t);
                } catch (Throwable ignored) {
                    // reporting must not stop the switch
                }
            }
            stores.moveSwap(kind, next); // dropped when an unbind, close or newer install landed meanwhile (M2)
        } finally {
            stores.endMove(kind);
        }
    }

    /** What {@link #awaitStateSettled} returns when {@link #moveWait()} ran out while state was still moving. */
    public static final long STILL_MOVING = SwappableStores.STILL_MOVING;

    /**
     * Waits until the state slot is settled and returns its even generation (D22), until {@link System#nanoTime}
     * passes {@code deadlineNanos} (a batch sets it from {@link #moveWait()}). Returns at once when nothing is
     * moving. Also returns when the slot is emptied or this handle is closed, so check for a stop straight after.
     * Returns {@link #STILL_MOVING} when the deadline passes first.
     *
     * @throws InterruptedException when interrupted while waiting
     */
    public long awaitStateSettled(long deadlineNanos) throws InterruptedException {
        return stores.awaitEven(Kind.STATE, deadlineNanos);
    }

    /**
     * Waits until the state slot's generation is no longer {@code from}, the slot is emptied or this handle is
     * closed, until {@code deadlineNanos}; returns the generation then, or {@link #STILL_MOVING} (N3).
     *
     * @throws InterruptedException when interrupted while waiting
     */
    public long awaitStateChange(long from, long deadlineNanos) throws InterruptedException {
        return stores.awaitChange(Kind.STATE, from, deadlineNanos);
    }

    /** How many threads wait for the state slot to settle; a probe for tests in this package. */
    int stateWaiters() {
        return stores.waiters(Kind.STATE);
    }

    /** True once {@link #close} ran. */
    public boolean isClosed() {
        return closed;
    }

    /**
     * Empties every slot and removes this handle's key, so the next {@link StorageHandles#of} for the same
     * directory makes a new handle. A view held from before the close refuses calls (it never falls back to a fresh
     * JSON store). It does not stop an engine or a writer: whoever opened those stops them.
     */
    public void close() {
        closed = true;
        facts.probe(null); // the tombstone must not keep what the open gave the probe
        sqliteEngine = null;
        memoryObserver = null;
        unbindAll();
        stores.markClosed();
        StorageHandles.remove(this);
    }
}
