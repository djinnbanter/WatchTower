package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.time.Clock;

/**
 * The one lookup from a server directory to its {@link StorageHandle} (D-72).
 *
 * <p>The key is {@code serverDir.toAbsolutePath().normalize()} (D16). A second {@link #of} on the same key
 * returns the handle that is already there and never makes a second one. A second world is a second key and a
 * second handle. {@link StorageHandle#close} removes the key.
 *
 * <p>The older path-keyed registries ({@code OpsStores}, {@code StateStores}, {@code AuditStores},
 * {@code IncidentStores}, {@code ReportStores}, {@code SnapshotStores}, {@code MetricsStores}) still exist as thin
 * delegates of the handle. Main code that still calls one is listed, with a reason, in {@code NoStaticStoresArchTest}.
 *
 * <p><b>When a world is stopped (D34).</b> Two shapes, one rule:
 * <ul>
 *   <li>A view that is held or returned ({@code ops()}, {@code reportStore}, {@code snapshotStore},
 *       {@code incidentStore}, {@code rollupSource}, {@code stateView}) throws an unchecked
 *       {@link IllegalStateException} whose message is {@link SwappableStores#STOPPED_MESSAGE}. The store
 *       interfaces do not declare a checked exception on every method, so a checked refusal would turn into an
 *       {@code UndeclaredThrowableException}.</li>
 *   <li>A call that resolves a store at the moment of use and may throw {@link java.io.IOException}
 *       ({@link #stateStore}) throws {@link StorageStoppedException}.</li>
 *   <li>A caller that can meet either degrades the way it does for an I/O failure. A thread or route entry point
 *       keeps a {@code catch (RuntimeException)} at the top and answers with the stopped sentence.</li>
 * </ul> Each asks {@link #bound}, {@link #install} and {@link #unbind}
 * here first, with the path it was given. A path that is not one of a handle's own files is not found here, and
 * the registry keeps its own binding for it, as before.
 */
public final class StorageHandles {

    private static final Map<String, StorageHandle> OPEN = new ConcurrentHashMap<>();
    /** Per kind: the normalised path of that kind's file or folder, to the handle that owns it. */
    private static final Map<Kind, Map<String, StorageHandle>> OWNERS = new EnumMap<>(Kind.class);
    /** Normalised state-file keys of handles that were closed and not made again; see {@link #stateStore}. */
    private static final java.util.Set<String> CLOSED_STATE = ConcurrentHashMap.newKeySet();
    /**
     * Every file or folder a closed handle owned (all seven kinds), to that handle. Set by {@link #remove}, cleared by
     * {@link #of} when a new handle for the same world is made. A record lookup for such a path gets the closed handle's
     * view, which refuses, instead of a fresh JSON store (D33).
     */
    private static final Map<String, StorageHandle> CLOSED_BY_PATH = new ConcurrentHashMap<>();
    /** The one registry for a bind no handle owns (tests, ad-hoc paths): {@code kind|path} to the store. */
    private static final Map<String, Object> STANDALONE = new ConcurrentHashMap<>();
    /** Keys that got a JSON store while nothing was bound; a later bind means those callers hold a stale store. */
    private static final java.util.Set<String> HANDED_OUT_UNBOUND = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger THREAD_NUMBER = new AtomicInteger();

    static {
        for (Kind kind : Kind.values()) {
            OWNERS.put(kind, new ConcurrentHashMap<>());
        }
    }

    private StorageHandles() {
    }

    /** The handle for {@code serverDir}, made on first use with a plain daemon thread factory. */
    public static StorageHandle of(Path serverDir) {
        return of(serverDir, null);
    }

    /**
     * The handle for {@code serverDir}. {@code threadFactory} is used only when this call makes the handle; an
     * existing handle keeps the factory it was made with. Null means a daemon factory that names threads
     * {@code watchtower-storage-N}.
     */
    public static StorageHandle of(Path serverDir, ThreadFactory threadFactory) {
        Objects.requireNonNull(serverDir, "serverDir");
        String key = key(serverDir);
        return OPEN.computeIfAbsent(key, k -> {
            StorageHandle made = new StorageHandle(Path.of(k), k, threadFactory != null ? threadFactory : defaultFactory());
            Path dir = made.serverDir();
            OWNERS.get(Kind.OPS).put(key(OpsStores.serverFile(dir)), made);
            OWNERS.get(Kind.STATE).put(key(WatchtowerFiles.state(dir)), made);
            OWNERS.get(Kind.AUDIT).put(key(WatchtowerFiles.auditLog(dir)), made);
            OWNERS.get(Kind.INCIDENTS).put(key(WatchtowerFiles.incidentsDir(dir)), made);
            OWNERS.get(Kind.REPORTS).put(key(WatchtowerFiles.reportDir(dir)), made);
            OWNERS.get(Kind.SNAPSHOTS).put(key(WatchtowerFiles.root(dir)), made);
            OWNERS.get(Kind.ROLLUPS).put(key(WatchtowerFiles.performanceRollups(dir)), made);
            // A standalone binding for a path this handle now owns must not come back when it closes (M4).
            for (Kind kind : Kind.values()) {
                for (Map.Entry<String, StorageHandle> e : OWNERS.get(kind).entrySet()) {
                    if (e.getValue() == made) {
                        STANDALONE.remove(kind + "|" + e.getKey());
                    }
                }
            }
            // Last: a lookup between the two steps finds the new owner or the tombstone, never neither (M3).
            CLOSED_STATE.remove(key(WatchtowerFiles.state(dir)));
            CLOSED_BY_PATH.values().removeIf(h -> h != made && h.key().equals(k));
            return made;
        });
    }

    /**
     * What {@link #open} produced. {@code engine} is null in memory mode (the open failed; {@code failure} says why).
     * A database made by a newer WatchTower is refused (D-68): memory mode with a notice, never opened read-only.
     * {@code notice} is the plain sentence for the dashboard when the open failed, or null. A start-up check that
     * ran out of time is not a notice: it is {@link #healthNote} on Settings > Storage only.
     */
    public static final class Opened implements AutoCloseable {
        private final StorageHandle handle;
        private final SqliteEngine engine;
        private final String notice;
        private final SqliteStartException.Reason failure;
        private final long holderPid;

        Opened(StorageHandle handle, SqliteEngine engine, String notice, SqliteStartException.Reason failure,
                long holderPid) {
            this.handle = handle;
            this.engine = engine;
            this.notice = notice;
            this.failure = failure;
            this.holderPid = holderPid;
        }

        public StorageHandle handle() {
            return handle;
        }

        /** The open engine, or null in memory mode. */
        public SqliteEngine engine() {
            return engine;
        }

        public boolean memory() {
            return engine == null;
        }

        /** True when the open-time check ran out of time (D15): the database is open and writable, health unknown. */
        public boolean healthUnknown() {
            return engine != null && engine.quickCheckTimedOut();
        }

        public String notice() {
            return notice;
        }

        /** The calm Settings > Storage line when {@link #healthUnknown}, else null. */
        public String healthNote() {
            return healthUnknown() ? StorageOpenSentences.healthUnknown() : null;
        }

        /** Why the open fell back to memory, or null. */
        public SqliteStartException.Reason failure() {
            return failure;
        }

        public long holderPid() {
            return holderPid;
        }

        /** Stops the engine this open made, then closes the handle. Safe to call twice. */
        @Override
        public void close() {
            if (engine != null) {
                engine.close();
            }
            handle.close();
        }
    }

    /**
     * Opens the database for {@code req} in the order of spec 3.2 (lock, check, backup, migrate) and returns the
     * handle with the outcome. A failed open binds memory stores to the handle and returns the reason and a
     * notice; it never throws and never writes a JSON substitute. The mod layer wires the SQLite stores and the
     * writer into the handle; {@code onServerThread} is kept for that.
     */
    public static Opened open(SqliteOpenRequest req, ThreadFactory writerThreads, BooleanSupplier onServerThread,
            Clock clock) {
        return open(req, writerThreads, onServerThread, clock, SqliteEngine.REAL_CHECK);
    }

    static Opened open(SqliteOpenRequest req, ThreadFactory writerThreads, BooleanSupplier onServerThread,
            Clock clock, SqliteEngine.CheckRunner check) {
        Objects.requireNonNull(req, "req");
        Path serverDir = req.watchtowerDir().toAbsolutePath().normalize().getParent();
        StorageOpenResult res = SqliteEngine.open(req, SqliteDriverLoader::isLoaded, check,
                clock != null ? clock : Clock.systemUTC(), writerThreads);
        StorageHandle handle = of(serverDir, writerThreads);
        if (!res.isOpen()) {
            handle.bindEmptyMemory();
            String notice = StorageOpenSentences.forFailure(res.reason(), res.message(), res.holderPid());
            StorageNotices.set(notice);
            return new Opened(handle, null, notice, res.reason(), res.holderPid());
        }
        SqliteEngine engine = res.engine();
        handle.engine(StorageHandle.Engine.SQLITE, engine);
        String notice = null;
        return new Opened(handle, engine, notice, null, SqliteLockFile.UNKNOWN_PID);
    }

    /** The handle for {@code serverDir} if it was closed and no new one was made since, else empty. D33. */
    public static Optional<StorageHandle> closed(Path serverDir) {
        Objects.requireNonNull(serverDir, "serverDir");
        StorageHandle gone = CLOSED_BY_PATH.get(key(WatchtowerFiles.state(serverDir)));
        return Optional.ofNullable(gone);
    }

    /** The open handle for {@code serverDir}, else the closed one (D33), else empty. Never makes one. */
    public static Optional<StorageHandle> existing(Path serverDir) {
        Optional<StorageHandle> open = find(serverDir);
        return open.isPresent() ? open : closed(serverDir);
    }

    /** The handle for {@code serverDir} if one is open. Never makes one. */
    public static Optional<StorageHandle> find(Path serverDir) {
        Objects.requireNonNull(serverDir, "serverDir");
        return Optional.ofNullable(OPEN.get(key(serverDir)));
    }

    /** Called by {@link StorageHandle#close}. Removes the key only if it still names {@code handle}. */
    static void remove(StorageHandle handle) {
        if (OPEN.get(handle.key()) == handle) {
            // Tombstones first, then the key: a lookup in between finds the owner or the tombstone (m2).
            CLOSED_STATE.add(key(WatchtowerFiles.state(handle.serverDir())));
            Path dir = handle.serverDir();
            for (Path p : List.of(OpsStores.serverFile(dir), WatchtowerFiles.state(dir), WatchtowerFiles.auditLog(dir),
                    WatchtowerFiles.incidentsDir(dir), WatchtowerFiles.reportDir(dir), WatchtowerFiles.root(dir),
                    WatchtowerFiles.performanceRollups(dir))) {
                CLOSED_BY_PATH.put(key(p), handle);
            }
            OPEN.remove(handle.key(), handle);
        }
        for (Map<String, StorageHandle> owners : OWNERS.values()) {
            owners.values().removeIf(h -> h == handle);
        }
    }

    /**
     * The raw store a handle has installed for {@code kind}, for the registry that was asked about {@code path};
     * null when no handle owns that path or its slot is not bound.
     */
    public static <T> T bound(Kind kind, Path path, Class<T> type) {
        StorageHandle owner = ownerOf(kind, path);
        if (owner == null) {
            return path == null ? null : type.cast(STANDALONE.get(slotKey(kind, path)));
        }
        return type.cast(owner.current(kind));
    }

    /**
     * What the seven path registries ({@code OpsStores} and the rest) call for a lookup. The store a handle or the
     * standalone registry holds for {@code path}, or null when the caller must build its JSON default. A null also
     * records the hand-out, so a later {@link #bind} can say that caller holds a stale store. In a SQLite world, a
     * handle that owns {@code path} with its slot empty throws {@link SwappableStores#STOPPED_MESSAGE}: nothing may
     * build a JSON store beside the database (rollups bind late and keep the lazy default).
     */
    public static <T> T at(Kind kind, Path path, Class<T> type) {
        StorageHandle owner = ownerOf(kind, path);
        T found = owner == null
                ? (path == null ? null : type.cast(STANDALONE.get(slotKey(kind, path))))
                : type.cast(owner.current(kind));
        if (found != null) {
            return found;
        }
        if (owner != null && kind.refusesWhenEmpty() && owner.engine() != StorageHandle.Engine.JSON) {
            throw new IllegalStateException(SwappableStores.STOPPED_MESSAGE);
        }
        if (kind != Kind.ROLLUPS) {
            HANDED_OUT_UNBOUND.add(slotKey(kind, path));
        }
        return null;
    }

    /**
     * What the seven registries call for a bind: installs {@code store} in the handle that owns {@code path}, else in
     * the one standalone registry (tests, and paths no handle owns). The "handed out before bound" warning lives here,
     * once: {@code log} is the registry's own logger and {@code label} its article and word, e.g. {@code "A state"}.
     */
    public static void bind(Kind kind, Path path, Object store, java.util.logging.Logger log, String label) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(store, "store");
        String slotKey = slotKey(kind, path);
        if (HANDED_OUT_UNBOUND.remove(slotKey) && log != null) {
            log.log(java.util.logging.Level.WARNING, label + " store was handed out for {0} before SQLite was bound.",
                    key(path));
        }
        if (!install(kind, path, store)) {
            standalone(kind, path, store);
        }
    }

    /** The one registry for a bind with no owning handle. Replaces an earlier binding for the same kind and path. */
    public static void standalone(Kind kind, Path path, Object store) {
        STANDALONE.put(slotKey(kind, path), kind.type().cast(Objects.requireNonNull(store, "store")));
    }

    /** Installs {@code store} in the handle that owns {@code path}. False when no handle owns it. */
    public static boolean install(Kind kind, Path path, Object store) {
        StorageHandle owner = ownerOf(kind, path);
        if (owner == null) {
            return false;
        }
        owner.install(kind, store);
        return true;
    }

    /**
     * Empties the slot of the handle that owns {@code path}, and drops the standalone binding and the hand-out record
     * for it. False when no handle owns it.
     */
    public static boolean unbind(Kind kind, Path path) {
        String slotKey = slotKey(kind, path);
        STANDALONE.remove(slotKey);
        HANDED_OUT_UNBOUND.remove(slotKey);
        StorageHandle owner = ownerOf(kind, path);
        if (owner == null) {
            return false;
        }
        owner.unbind(kind);
        return true;
    }

    private static String slotKey(Kind kind, Path path) {
        return kind + "|" + key(path);
    }

    /**
     * The state store for {@code statePath}, for the state helpers that keep a Path API (D26).
     * <ul>
     *   <li>A handle owns the path and its state slot is bound: the store installed now. Callers ask on every
     *       call and never keep it (D31), so a call after a rebind to memory reaches the memory store.</li>
     *   <li>The handle was closed and no new one was made for the same world, or a database or memory world has
     *       its state slot emptied (the stop is under way): refuses with {@link StorageStoppedException}. It never
     *       builds a JSON store in a stopped world (M9, M-A).</li>
     *   <li>Otherwise (a path no handle owns, a JSON world whose slot is still unbound, or a path bound through a
     *       registry): what {@code StateStores.at} gives. That registry call stays here for good (D36).</li>
     * </ul>
     */
    public static StateStore stateStore(Path statePath) throws StorageStoppedException {
        Objects.requireNonNull(statePath, "statePath");
        StorageHandle owner = ownerOf(Kind.STATE, statePath);
        if (owner == null) {
            if (CLOSED_STATE.contains(key(statePath))) {
                throw stopped();
            }
        } else {
            if (owner.isClosed()) {
                throw stopped();
            }
            if (owner.isBound(Kind.STATE)) {
                // The store installed now, as StateStores.at gave it. Not held past one helper call: the next call
                // asks again, so it follows a rebind (D31). A write that outlives a stop lands on this store, not on
                // a closed view, which keeps StateManager.batch's stop handling (D21) as it was.
                return StateStore.class.cast(owner.current(Kind.STATE));
            }
            if (owner.engine() != StorageHandle.Engine.JSON) {
                throw stopped(); // a database or memory world with its state slot emptied is stopping (M-A)
            }
        }
        return StateStores.at(statePath);
    }

    /**
     * The record lookups below are what the record readers use in place of the path-keyed registries (R51 T5b).
     * <ul>
     *   <li>A handle owns the path and is open: the handle's stable view of that kind. A caller that keeps it across
     *       a rebind to memory keeps working, and its next call reaches the memory store (D31).</li>
     *   <li>The handle was closed and no new one was made for the world: the closed handle's view, which refuses
     *       every call. It never makes a fresh JSON store in a stopped world (D33).</li>
     *   <li>No handle ever owned the path: what the registry gives, as before. That fallback stays (D36).</li>
     * </ul>
     */
    public static OpsStore opsStore(Path opsFile, Path statePath) {
        if (opsFile != null) {
            StorageHandle owner = ownerOrClosed(Kind.OPS, opsFile);
            if (owner != null) {
                if (owner.isClosed()) {
                    return owner.ops();
                }
                // The view counts through the world's own state file.
                if (statePath != null && key(statePath).equals(key(WatchtowerFiles.state(owner.serverDir())))) {
                    return owner.ops();
                }
                // No counter (D35): a view that takes the no-counter twin of the slot's store on every call, so it
                // follows a rebind too. Another state file still gets the registry's store.
                if (statePath == null) {
                    return noCounterView(owner, opsFile);
                }
            }
        }
        return OpsStores.at(opsFile, statePath);
    }

    private static OpsStore noCounterView(StorageHandle owner, Path opsFile) {
        return (OpsStore) java.lang.reflect.Proxy.newProxyInstance(OpsStore.class.getClassLoader(),
                new Class<?>[] {OpsStore.class}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            default -> "No-counter OpsStore view";
                        };
                    }
                    OpsStore target;
                    if (owner.isClosed()) {
                        target = owner.ops(); // refuses with the stopped sentence
                    } else {
                        Object cur = owner.current(Kind.OPS);
                        target = cur == null ? OpsStores.at(opsFile, null) : OpsStores.withoutCounter((OpsStore) cur);
                    }
                    try {
                        return method.invoke(target, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** {@link #opsStore(Path, Path)} on a server's standard ops-cache file, with its standard state file. */
    public static OpsStore opsStoreForServer(Path serverDir) {
        return opsStoreForServer(serverDir, WatchtowerFiles.state(serverDir));
    }

    /** {@link #opsStore(Path, Path)} on a server's standard ops-cache file; {@code statePath} may be null. */
    public static OpsStore opsStoreForServer(Path serverDir, Path statePath) {
        return opsStore(OpsStores.serverFile(serverDir), statePath);
    }

    public static ReportStore reportStore(Path reportDir) {
        StorageHandle owner = ownerOrClosed(Kind.REPORTS, reportDir);
        return owner != null ? owner.reports() : ReportStores.at(reportDir);
    }

    public static SnapshotStore snapshotStore(Path watchtowerDir) {
        StorageHandle owner = ownerOrClosed(Kind.SNAPSHOTS, watchtowerDir);
        return owner != null ? owner.snapshots() : SnapshotStores.at(watchtowerDir);
    }

    public static IncidentStore incidentStore(Path incidentsDir) {
        StorageHandle owner = ownerOrClosed(Kind.INCIDENTS, incidentsDir);
        return owner != null ? owner.incidents() : IncidentStores.at(incidentsDir);
    }

    /** The rollup source for {@code rollupsPath}; a null path gives a reader that reads empty, as before. */
    public static RollupSource rollupSource(Path rollupsPath) {
        StorageHandle owner = rollupsPath == null ? null : ownerOrClosed(Kind.ROLLUPS, rollupsPath);
        return owner != null ? owner.rollups() : MetricsStores.rollupsAt(rollupsPath);
    }

    /**
     * The state store as the handle's stable view, for a holder that keeps it across calls (D31). Closed world: the
     * view refuses. No handle ever owned the path: what {@code StateStores.at} gives. A one-shot reader that can
     * handle an IOException uses {@link #stateStore} instead.
     */
    public static StateStore stateView(Path statePath) {
        StorageHandle owner = ownerOrClosed(Kind.STATE, statePath);
        return owner != null ? owner.state() : StateStores.at(statePath);
    }

    /** The open handle that owns {@code path} as {@code kind}, else the closed handle that did, else null. */
    private static StorageHandle ownerOrClosed(Kind kind, Path path) {
        Objects.requireNonNull(path, "path");
        StorageHandle owner = ownerOf(kind, path);
        return owner != null ? owner : CLOSED_BY_PATH.get(key(path));
    }

    private static StorageStoppedException stopped() {
        return new StorageStoppedException(SwappableStores.STOPPED_MESSAGE, null);
    }

    /** The handle that owns {@code path} as {@code kind}'s file or folder, or null. */
    public static StorageHandle owner(Kind kind, Path path) {
        return ownerOf(kind, path);
    }

    private static StorageHandle ownerOf(Kind kind, Path path) {
        if (path == null || OPEN.isEmpty()) {
            return null;
        }
        return OWNERS.get(kind).get(key(path));
    }

    private static String key(Path path) {
        return path.toAbsolutePath().normalize().toString();
    }

    private static ThreadFactory defaultFactory() {
        ThreadFactory base = Executors.defaultThreadFactory();
        return runnable -> {
            Thread t = base.newThread(runnable);
            t.setName("watchtower-storage-" + THREAD_NUMBER.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
