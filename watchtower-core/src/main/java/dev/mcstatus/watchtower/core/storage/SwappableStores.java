package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.audit.AuditStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.StateStore;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The seven store references of one {@link StorageHandle}: ops, state, audit, incidents, reports, snapshots and
 * rollups. Each has one stable view that implements the store interface and forwards every call to whatever the
 * slot holds when the call is made. A caller that keeps a view keeps working across a swap, because the swap
 * changes the slot and never the view.
 *
 * <p>A swap is one atomic reference set under the slot's own monitor. It never takes the ops or state path
 * locks, so a rebind can never join the lock order (ops, then state; not reentrant) that the writers hold.
 *
 * <p>A slot nothing has been installed in is "unbound". In a JSON world its view forwards to a JSON store on the
 * world's files, made on first use. In a SQLite world an unbound slot of the six kinds bound at open (every kind but
 * rollups) throws {@link #STOPPED_MESSAGE} instead, so a reader that runs while the database opens or stops never
 * writes a JSON substitute beside it. Rollups bind later, so that slot keeps the lazy default.
 */
public final class SwappableStores {

    /** What a view over a closed handle says (D34). Plain words: it can reach a user. */
    public static final String STOPPED_MESSAGE = "WatchTower storage for this world has stopped.";

    /** The seven slots. {@link #type} is the interface the slot's view implements. */
    public enum Kind {
        OPS(OpsStore.class),
        STATE(StateStore.class),
        AUDIT(AuditStore.class),
        INCIDENTS(IncidentStore.class),
        REPORTS(ReportStore.class),
        SNAPSHOTS(SnapshotStore.class),
        ROLLUPS(RollupSource.class);

        private final Class<?> type;

        Kind(Class<?> type) {
            this.type = type;
        }

        public Class<?> type() {
            return type;
        }

        /**
         * True when an empty slot of this kind refuses in a world that is not on JSON, so nothing builds a JSON
         * store beside the database or beside the memory copy. Rollups bind late and stay lazy (read only).
         */
        public boolean refusesWhenEmpty() {
            return this != ROLLUPS;
        }
    }

    /** One slot: the installed store (null while unbound) and the stable view over it. */
    private static final class Slot<T> {
        private final Class<T> type;
        private final Supplier<T> jsonDefault;
        /** True while the world is on SQLite and this kind is bound at open; an empty slot then throws. */
        private final BooleanSupplier refuseWhenEmpty;
        private final AtomicReference<T> current = new AtomicReference<>();
        /**
         * A sequence lock (D22). Odd while a rebind move of this slot runs, even when settled. {@link #beginMove}
         * makes it odd; the move's own swap, or {@link #endMove} when the move ended without one, makes it even.
         * Any other swap or unbind adds two, so it never changes the parity. Every change is made while holding
         * {@link #settle}, which is also the monitor waiters sleep on, so no wakeup is lost. Reads need no lock.
         */
        private final AtomicLong generation = new AtomicLong();
        /** Held by the mover thread from {@link #beginMove} to {@link #endMove}, so two moves never overlap. */
        private final ReentrantLock moveLock = new ReentrantLock();
        /** Guards every generation change and the closed flag; batches wait on it in {@link #awaitEven}. */
        private final Object settle = new Object();
        private volatile boolean closed;
        /** Threads asleep in {@link #awaitEven} or {@link #awaitChange} on this slot. Guarded by {@link #settle}. */
        private int waiters;
        /**
         * True when an install, unbind or close landed while a move ran (M2). The move's swap is then dropped, so
         * it can never undo a stop or overwrite a newer store with its older copy. Guarded by {@link #settle}.
         */
        private boolean superseded;
        private volatile T json;
        private final T view;

        Slot(Class<T> type, Supplier<T> jsonDefault, BooleanSupplier refuseWhenEmpty) {
            this.type = type;
            this.jsonDefault = jsonDefault;
            this.refuseWhenEmpty = refuseWhenEmpty;
            this.view = type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler()));
        }

        private InvocationHandler handler() {
            return (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> "Swappable " + type.getSimpleName();
                    };
                }
                try {
                    return method.invoke(target(), args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            };
        }

        private T target() {
            T t = current.get();
            if (t != null) {
                return t;
            }
            if (closed) {
                throw new IllegalStateException(STOPPED_MESSAGE);
            }
            if (refuseWhenEmpty.getAsBoolean()) {
                throw new IllegalStateException(STOPPED_MESSAGE);
            }
            T made = json;
            if (made == null) {
                synchronized (this) {
                    made = json;
                    if (made == null) {
                        made = jsonDefault.get();
                        json = made;
                    }
                }
            }
            return made;
        }
    }

    private final Map<Kind, Slot<?>> slots = new EnumMap<>(Kind.class);

    SwappableStores(Path serverDir, JsonDefaults defaults, BooleanSupplier refusing) {
        slots.put(Kind.OPS, new Slot<>(OpsStore.class, () -> defaults.ops(serverDir), refusingFor(Kind.OPS, refusing)));
        slots.put(Kind.STATE, new Slot<>(StateStore.class, () -> defaults.state(serverDir), refusingFor(Kind.STATE, refusing)));
        slots.put(Kind.AUDIT, new Slot<>(AuditStore.class, () -> defaults.audit(serverDir), refusingFor(Kind.AUDIT, refusing)));
        slots.put(Kind.INCIDENTS, new Slot<>(IncidentStore.class, () -> defaults.incidents(serverDir), refusingFor(Kind.INCIDENTS, refusing)));
        slots.put(Kind.REPORTS, new Slot<>(ReportStore.class, () -> defaults.reports(serverDir), refusingFor(Kind.REPORTS, refusing)));
        slots.put(Kind.SNAPSHOTS, new Slot<>(SnapshotStore.class, () -> defaults.snapshots(serverDir), refusingFor(Kind.SNAPSHOTS, refusing)));
        slots.put(Kind.ROLLUPS, new Slot<>(RollupSource.class, () -> defaults.rollups(serverDir), refusingFor(Kind.ROLLUPS, refusing)));
    }

    private static BooleanSupplier refusingFor(Kind kind, BooleanSupplier refusing) {
        return kind.refusesWhenEmpty() ? refusing : () -> false;
    }

    /** The JSON store a slot forwards to while nothing is installed in it. */
    interface JsonDefaults {
        OpsStore ops(Path serverDir);

        StateStore state(Path serverDir);

        AuditStore audit(Path serverDir);

        IncidentStore incidents(Path serverDir);

        ReportStore reports(Path serverDir);

        SnapshotStore snapshots(Path serverDir);

        RollupSource rollups(Path serverDir);
    }

    @SuppressWarnings("unchecked")
    private <T> Slot<T> slot(Kind kind) {
        return (Slot<T>) slots.get(kind);
    }

    /** The stable view for {@code kind}. Hand this out, never the raw store. */
    public Object view(Kind kind) {
        return slot(kind).view;
    }

    public OpsStore ops() {
        return (OpsStore) view(Kind.OPS);
    }

    public StateStore state() {
        return (StateStore) view(Kind.STATE);
    }

    public AuditStore audit() {
        return (AuditStore) view(Kind.AUDIT);
    }

    public IncidentStore incidents() {
        return (IncidentStore) view(Kind.INCIDENTS);
    }

    public ReportStore reports() {
        return (ReportStore) view(Kind.REPORTS);
    }

    public SnapshotStore snapshots() {
        return (SnapshotStore) view(Kind.SNAPSHOTS);
    }

    public RollupSource rollups() {
        return (RollupSource) view(Kind.ROLLUPS);
    }

    /** The store installed in {@code kind}, or null while the slot is unbound. */
    public Object current(Kind kind) {
        return slot(kind).current.get();
    }

    public boolean isBound(Kind kind) {
        return slot(kind).current.get() != null;
    }

    /** What {@link #awaitEven} returns when its wait ran out while the slot was still moving. */
    public static final long STILL_MOVING = -1L;

    /**
     * Installs {@code store} and returns the one it replaced, or null. It takes only the slot's own monitor, never
     * the ops or state path locks.
     */
    public Object swap(Kind kind, Object store) {
        return set(kind, kind.type().cast(store));
    }

    /** Empties the slot; its view then forwards to the JSON default again. */
    public Object unbind(Kind kind) {
        return set(kind, null);
    }

    private Object set(Kind kind, Object store) {
        Slot<Object> s = slot(kind);
        synchronized (s.settle) {
            Object previous = s.current.getAndSet(store);
            if (isOdd(s.generation.get())) {
                s.superseded = true; // a move is running: its swap must not undo this change (M2)
            }
            s.generation.addAndGet(2L); // a plain change keeps the parity
            s.settle.notifyAll();
            return previous;
        }
    }

    /**
     * The swap that ends a move, on the mover thread between {@link #beginMove} and {@link #endMove}: makes the
     * generation even. It installs {@code store} only when nothing else changed the slot during the move and the
     * handle is not closed (M2: a stop or a newer install wins). Returns whether it installed.
     */
    boolean moveSwap(Kind kind, Object store) {
        Slot<Object> s = slot(kind);
        Object cast = kind.type().cast(store);
        synchronized (s.settle) {
            if (!s.moveLock.isHeldByCurrentThread() || !isOdd(s.generation.get())) {
                throw new IllegalStateException("moveSwap is only for the thread that runs the move");
            }
            boolean install = !s.superseded && !s.closed;
            if (install) {
                s.current.set(cast);
            }
            s.generation.incrementAndGet();
            s.settle.notifyAll();
            return install;
        }
    }

    /**
     * Starts a rebind move of {@code kind}'s slot: makes the generation odd before the copy (D22). The caller must
     * call {@link #endMove} on the same thread in a finally block. A second move of the same slot waits here.
     */
    void beginMove(Kind kind) {
        Slot<?> s = slot(kind);
        s.moveLock.lock();
        synchronized (s.settle) {
            s.superseded = false;
            s.generation.incrementAndGet();
            s.settle.notifyAll();
        }
    }

    /**
     * Ends a {@link #beginMove}. If the move did not reach its swap (it threw), this makes the generation even, so
     * a waiting batch goes on with the store that is still installed. Wakes every waiter.
     */
    void endMove(Kind kind) {
        Slot<?> s = slot(kind);
        try {
            synchronized (s.settle) {
                if (isOdd(s.generation.get())) {
                    s.generation.incrementAndGet();
                }
                s.superseded = false;
                s.settle.notifyAll();
            }
        } finally {
            s.moveLock.unlock();
        }
    }

    /**
     * Waits until {@code kind}'s slot is settled and returns its even generation. Returns at once when it already
     * is. Also returns, with whatever the generation is then, when the slot is emptied or the handle is closed, so
     * the caller must check for a stop straight after. Returns {@link #STILL_MOVING} once {@link System#nanoTime}
     * passes {@code deadlineNanos}.
     *
     * @throws InterruptedException when the thread is interrupted while waiting (the flag is then clear)
     */
    long awaitEven(Kind kind, long deadlineNanos) throws InterruptedException {
        Slot<?> s = slot(kind);
        long g = s.generation.get();
        if (!isOdd(g)) {
            return g;
        }
        long end = deadlineNanos;
        synchronized (s.settle) {
            s.waiters++;
            try {
                while (true) {
                    g = s.generation.get();
                    if (!isOdd(g) || s.closed || s.current.get() == null) {
                        return g;
                    }
                    long left = end - System.nanoTime();
                    if (left <= 0L) {
                        return STILL_MOVING;
                    }
                    TimeUnit.NANOSECONDS.timedWait(s.settle, left);
                }
            } finally {
                s.waiters--;
            }
        }
    }

    /**
     * Waits until {@code kind}'s generation is no longer {@code from}, the slot is emptied or the handle is closed,
     * and returns the generation then. Returns {@link #STILL_MOVING} once {@code deadlineNanos} passes. A batch whose
     * save failed because its store stopped uses it to wait for the switch to memory that follows (N3).
     *
     * @throws InterruptedException when the thread is interrupted while waiting (the flag is then clear)
     */
    long awaitChange(Kind kind, long from, long deadlineNanos) throws InterruptedException {
        Slot<?> s = slot(kind);
        synchronized (s.settle) {
            s.waiters++;
            try {
                while (true) {
                    long g = s.generation.get();
                    if (g != from || s.closed || s.current.get() == null) {
                        return g;
                    }
                    long left = deadlineNanos - System.nanoTime();
                    if (left <= 0L) {
                        return STILL_MOVING;
                    }
                    TimeUnit.NANOSECONDS.timedWait(s.settle, left);
                }
            } finally {
                s.waiters--;
            }
        }
    }

    /** How many threads are asleep in {@link #awaitEven} or {@link #awaitChange} on {@code kind}'s slot (tests). */
    int waiters(Kind kind) {
        Slot<?> s = slot(kind);
        synchronized (s.settle) {
            return s.waiters;
        }
    }

    static boolean isOdd(long generation) {
        return (generation & 1L) != 0L;
    }

    /** The slot's sequence-lock generation (D22): odd while a move runs, even when settled. */
    public long generation(Kind kind) {
        return slot(kind).generation.get();
    }

    /** After this, an empty slot's view throws instead of forwarding to a JSON store. Installing still works. */
    void markClosed() {
        for (Slot<?> s : slots.values()) {
            synchronized (s.settle) {
                s.closed = true;
                s.settle.notifyAll();
            }
        }
    }
}
