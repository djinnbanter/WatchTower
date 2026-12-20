package dev.mcstatus.watchtower.live;

import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Counts loose item entities per chunk while the world census walks the entities on the server thread.
 * It has no Minecraft types, so it can be tested and timed on its own.
 *
 * <p>This runs on the tick thread, so it is built to cost almost nothing per entity: one open-addressing
 * table of primitive arrays, a long key per chunk, no boxing and no allocation in {@link #add}. The arrays
 * are allocated once, on the first item the shared instance ever sees, and reused by every later census, so
 * a census allocates nothing after that. The shared instance is for the server thread only; {@link #top()}
 * returns copies, so nothing mutable reaches the HTTP thread.
 *
 * <p>At most {@link #MAX_BUCKETS} chunks are tracked per dimension. Past that, a chunk that is not already
 * counted is ignored and {@link #truncated()} turns true. Which chunks are ignored depends on the order the
 * entities are met in, so the biggest pile can be one of them: when the flag is true the top rows may be
 * missing a pile, not only the small ones. There is no eviction, on purpose: it would add work to the hot
 * path, and main thread safety comes first.
 *
 * <p>The top five are chosen once per dimension in {@link #finishDimension}, never per entity. The pile
 * type is a Boyer-Moore candidate per chunk, so it needs no per-type map: it is the leading type when one
 * type has more than half the items, and otherwise any one of the most common types (or null). Nothing here
 * changes or removes an entity.
 */
public final class PileCounter {
    /** Chunks tracked per dimension. */
    public static final int MAX_BUCKETS = 4096;
    /** Rows kept for the whole census. */
    public static final int TOP = 5;
    /** Table size: a power of two at least four times the cap, so probes stay short. */
    private static final int CAPACITY = 16384;
    private static final int MASK = CAPACITY - 1;
    private static final String KIND_ITEMS = "items";

    private long[] keys;
    private int[] counts;
    private double[] sumX;
    private double[] sumY;
    private double[] sumZ;
    private Object[] lead;
    private int[] leadVotes;
    private int[] used;
    private int usedCount;
    private boolean truncated;
    private final List<WatchtowerSample.Pile> kept = new ArrayList<>();

    /** The one instance the census reuses. Tick thread only. */
    private static final PileCounter SHARED = new PileCounter();

    /**
     * The shared counter, cleared for a new census, or null when WatchTower is over its own tick budget. An
     * over-budget census skips the pile table; it is not delayed. Call from the server thread only.
     */
    public static PileCounter startIfAffordable() {
        return WatchtowerSelfCost.get().isOverBudget() ? null : SHARED.begin();
    }

    /** Clears every trace of the last census (table, kept rows, flag) and keeps the arrays. */
    PileCounter begin() {
        reset();
        return this;
    }

    /** The key array, so a test can prove it is reused. Null until the first item. */
    long[] tableIdentity() {
        return keys;
    }

    /** Counts one item entity. {@code type} is compared by identity; items are singletons. */
    public void add(int chunkX, int chunkZ, double x, double y, double z, Object type) {
        if (keys == null) {
            keys = new long[CAPACITY];
            counts = new int[CAPACITY];
            sumX = new double[CAPACITY];
            sumY = new double[CAPACITY];
            sumZ = new double[CAPACITY];
            lead = new Object[CAPACITY];
            leadVotes = new int[CAPACITY];
            used = new int[MAX_BUCKETS];
        }
        long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
        int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 50) & MASK;
        while (counts[slot] != 0) {
            if (keys[slot] == key) {
                break;
            }
            slot = (slot + 1) & MASK;
        }
        if (counts[slot] == 0) {
            if (usedCount >= MAX_BUCKETS) {
                truncated = true;
                return;
            }
            keys[slot] = key;
            used[usedCount++] = slot;
        }
        counts[slot]++;
        sumX[slot] += x;
        sumY[slot] += y;
        sumZ[slot] += z;
        if (lead[slot] == null) {
            lead[slot] = type;
            leadVotes[slot] = type == null ? 0 : 1;
        } else if (lead[slot] == type) {
            leadVotes[slot]++;
        } else if (--leadVotes[slot] == 0) {
            lead[slot] = null;
        }
    }

    /**
     * Ends one dimension: picks its top rows, keeps them, and clears the table for the next dimension.
     * {@code typeName} turns a type object into text and runs at most {@link #TOP} times.
     */
    public void finishDimension(String dimensionId, Function<Object, String> typeName) {
        if (usedCount == 0) {
            return;
        }
        int[] best = new int[TOP];
        int found = 0;
        for (int u = 0; u < usedCount; u++) {
            int slot = used[u];
            int at = found;
            while (at > 0 && ranksAbove(slot, best[at - 1])) {
                at--;
            }
            if (at >= TOP) {
                continue;
            }
            int last = Math.min(found, TOP - 1);
            for (int i = last; i > at; i--) {
                best[i] = best[i - 1];
            }
            best[at] = slot;
            if (found < TOP) {
                found++;
            }
        }
        for (int i = 0; i < found; i++) {
            int slot = best[i];
            int n = counts[slot];
            long key = keys[slot];
            Object t = lead[slot];
            kept.add(new WatchtowerSample.Pile(
                    dimensionId,
                    KIND_ITEMS,
                    t == null ? null : typeName.apply(t),
                    (int) (key >> 32),
                    (int) key,
                    (int) Math.floor(sumX[slot] / n),
                    (int) Math.floor(sumY[slot] / n),
                    (int) Math.floor(sumZ[slot] / n),
                    n));
        }
        clearTable();
    }

    /** True when any dimension went past the bucket cap. */
    public boolean truncated() {
        return truncated;
    }

    /** The biggest piles of the whole census, at most {@link #TOP}, biggest first. */
    public List<WatchtowerSample.Pile> top() {
        List<WatchtowerSample.Pile> out = new ArrayList<>(kept);
        out.sort(Comparator.comparingInt(WatchtowerSample.Pile::count).reversed()
                .thenComparingInt(WatchtowerSample.Pile::chunkX)
                .thenComparingInt(WatchtowerSample.Pile::chunkZ)
                .thenComparing(WatchtowerSample.Pile::dimension));
        return out.size() > TOP ? List.copyOf(out.subList(0, TOP)) : List.copyOf(out);
    }

    /** Forgets everything, as a fresh counter would. Test and timing use. */
    public void reset() {
        clearTable();
        kept.clear();
        truncated = false;
    }

    /** True when {@code a} belongs ahead of {@code b}: more items, then the lower chunk. */
    private boolean ranksAbove(int a, int b) {
        if (counts[a] != counts[b]) {
            return counts[a] > counts[b];
        }
        long ka = keys[a];
        long kb = keys[b];
        int ax = (int) (ka >> 32);
        int bx = (int) (kb >> 32);
        if (ax != bx) {
            return ax < bx;
        }
        return (int) ka < (int) kb;
    }

    private void clearTable() {
        for (int u = 0; u < usedCount; u++) {
            int slot = used[u];
            counts[slot] = 0;
            sumX[slot] = 0;
            sumY[slot] = 0;
            sumZ[slot] = 0;
            lead[slot] = null;
            leadVotes[slot] = 0;
        }
        usedCount = 0;
    }
}
