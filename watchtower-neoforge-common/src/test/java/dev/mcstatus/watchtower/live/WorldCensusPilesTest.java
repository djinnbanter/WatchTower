package dev.mcstatus.watchtower.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B11: the item pile table the world census builds on the server thread. */
class WorldCensusPilesTest {
    private static final String COBBLE = "minecraft:cobblestone";
    private static final String WHEAT = "minecraft:wheat";

    private static void drop(PileCounter c, int cx, int cz, int n, Object type) {
        for (int i = 0; i < n; i++) {
            c.add(cx, cz, cx * 16 + 8.5, 70.0, cz * 16 + 8.5, type);
        }
    }

    @Test
    void topFiveInCountOrder() {
        PileCounter c = new PileCounter();
        for (int i = 1; i <= 8; i++) {
            drop(c, i, 0, i * 10, COBBLE);
        }
        c.finishDimension("minecraft:overworld", Object::toString);
        List<WatchtowerSample.Pile> top = c.top();
        assertEquals(5, top.size());
        assertEquals(List.of(80, 70, 60, 50, 40), top.stream().map(WatchtowerSample.Pile::count).toList());
        assertEquals(8, top.get(0).chunkX());
        assertEquals("items", top.get(0).kind());
        assertEquals("minecraft:overworld", top.get(0).dimension());
        assertFalse(c.truncated());
    }

    @Test
    void positionIsTheCentreOfThePile() {
        PileCounter c = new PileCounter();
        c.add(-22, 73, -345.0, 70.0, 1178.0, COBBLE);
        c.add(-22, 73, -335.0, 72.0, 1182.0, COBBLE);
        c.finishDimension("minecraft:overworld", Object::toString);
        WatchtowerSample.Pile p = c.top().get(0);
        assertEquals(-22, p.chunkX());
        assertEquals(73, p.chunkZ());
        assertEquals(-340, p.x());
        assertEquals(71, p.y());
        assertEquals(1180, p.z());
        assertEquals(2, p.count());
    }

    @Test
    void typeIsTheMajorityItemOrNull() {
        PileCounter c = new PileCounter();
        drop(c, 1, 1, 7, WHEAT);
        drop(c, 1, 1, 2, COBBLE);
        drop(c, 2, 2, 3, null);
        c.finishDimension("minecraft:overworld", o -> o == null ? null : o.toString());
        List<WatchtowerSample.Pile> top = c.top();
        assertEquals(WHEAT, top.get(0).type());
        assertNull(top.get(1).type());
    }

    @Test
    void threeEvenTypesGiveOneOfThemNotAMajority() {
        String bone = "minecraft:bone";
        PileCounter c = new PileCounter();
        drop(c, 1, 1, 3, WHEAT);
        drop(c, 1, 1, 3, COBBLE);
        drop(c, 1, 1, 3, bone);
        c.finishDimension("minecraft:overworld", Object::toString);
        String type = c.top().get(0).type();
        assertNotNull(type, "block order leaves a candidate, not a null");
        assertTrue(List.of(WHEAT, COBBLE, bone).contains(type), "got " + type);
        assertEquals(9, c.top().get(0).count());
    }

    @Test
    void theSharedCounterReusesItsArraysAcrossCensuses() {
        PileCounter first = PileCounter.startIfAffordable();
        assertNotNull(first);
        drop(first, 1, 1, 5, WHEAT);
        first.finishDimension("minecraft:overworld", Object::toString);
        long[] table = first.tableIdentity();
        assertNotNull(table);

        PileCounter second = PileCounter.startIfAffordable();
        assertSame(first, second, "one instance serves every census");
        drop(second, 7, 7, 3, COBBLE);
        assertSame(table, second.tableIdentity(), "the second census allocates no new table");
        second.finishDimension("minecraft:overworld", Object::toString);
        assertSame(table, second.tableIdentity());
    }

    @Test
    void nothingFromOneCensusLeaksIntoTheNext() {
        PileCounter first = PileCounter.startIfAffordable();
        for (int i = 0; i < PileCounter.MAX_BUCKETS + 5; i++) {
            first.add(i, 0, 1.0, 64.0, 1.0, WHEAT);
        }
        first.finishDimension("minecraft:overworld", Object::toString);
        // an unfinished dimension: items counted, finishDimension never called
        drop(first, 3, 3, 40, WHEAT);
        List<WatchtowerSample.Pile> firstTop = first.top();
        assertTrue(first.truncated());
        assertEquals(5, firstTop.size());

        PileCounter second = PileCounter.startIfAffordable();
        assertFalse(second.truncated(), "the flag starts false");
        assertTrue(second.top().isEmpty(), "kept rows start empty");
        drop(second, 3, 3, 2, COBBLE);
        second.finishDimension("minecraft:overworld", Object::toString);
        List<WatchtowerSample.Pile> top = second.top();
        assertEquals(1, top.size());
        assertEquals(2, top.get(0).count(), "chunk 3,3 starts from zero");
        assertEquals(COBBLE, top.get(0).type());
        assertEquals(3 * 16 + 8, top.get(0).x());
        assertEquals(5, firstTop.size(), "the first census's copy is untouched");
    }

    @Test
    void tiesBreakByChunkSoTheOrderIsStable() {
        PileCounter c = new PileCounter();
        drop(c, 5, 5, 10, COBBLE);
        drop(c, 2, 9, 10, COBBLE);
        drop(c, 2, 3, 10, COBBLE);
        c.finishDimension("minecraft:overworld", Object::toString);
        List<WatchtowerSample.Pile> top = c.top();
        assertEquals(List.of(2, 2, 5), top.stream().map(WatchtowerSample.Pile::chunkX).toList());
        assertEquals(List.of(3, 9, 5), top.stream().map(WatchtowerSample.Pile::chunkZ).toList());
    }

    @Test
    void hardCapIgnoresNewChunksAndSetsTheFlag() {
        PileCounter c = new PileCounter();
        for (int i = 0; i < PileCounter.MAX_BUCKETS; i++) {
            c.add(i, 0, i * 16 + 1.0, 64.0, 1.0, COBBLE);
        }
        assertFalse(c.truncated());
        // chunk 0 is already counted, so it keeps counting past the cap
        c.add(0, 0, 1.0, 64.0, 1.0, COBBLE);
        assertFalse(c.truncated());
        c.add(PileCounter.MAX_BUCKETS + 10, 0, 1.0, 64.0, 1.0, COBBLE);
        assertTrue(c.truncated());
        c.finishDimension("minecraft:overworld", Object::toString);
        List<WatchtowerSample.Pile> top = c.top();
        assertEquals(5, top.size());
        assertEquals(0, top.get(0).chunkX());
        assertEquals(2, top.get(0).count());
        assertTrue(top.stream().noneMatch(p -> p.chunkX() == PileCounter.MAX_BUCKETS + 10));
    }

    @Test
    void theCapStartsFreshForTheNextDimension() {
        PileCounter c = new PileCounter();
        for (int i = 0; i < PileCounter.MAX_BUCKETS + 5; i++) {
            c.add(i, 0, 1.0, 64.0, 1.0, COBBLE);
        }
        c.finishDimension("minecraft:overworld", Object::toString);
        drop(c, 900, 900, 50, COBBLE);
        c.finishDimension("minecraft:the_nether", Object::toString);
        List<WatchtowerSample.Pile> top = c.top();
        assertEquals("minecraft:the_nether", top.get(0).dimension());
        assertEquals(50, top.get(0).count());
        assertTrue(c.truncated(), "the flag stays set for the whole census");
    }

    @Test
    void anEmptyCensusHasNoPiles() {
        PileCounter c = new PileCounter();
        c.finishDimension("minecraft:overworld", Object::toString);
        assertTrue(c.top().isEmpty());
        assertFalse(c.truncated());
    }

    @Test
    void anOverBudgetCensusSkipsPiles() {
        WatchtowerSelfCost cost = WatchtowerSelfCost.get();
        cost.reset();
        try {
            assertNotNull(PileCounter.startIfAffordable(), "within budget the piles are counted");
            for (int i = 0; i < WatchtowerSelfCost.WINDOW; i++) {
                cost.record(5_000_000L);
            }
            assertTrue(cost.isOverBudget());
            assertNull(PileCounter.startIfAffordable(), "over budget the census skips the piles");
        } finally {
            cost.reset();
        }
    }

    @Test
    void censusJsonCarriesPilesAndTheTruncatedFlag() {
        WatchtowerSample.Pile pile = new WatchtowerSample.Pile(
                "minecraft:overworld", "items", WHEAT, -22, 73, -340, 70, 1180, 812);
        WatchtowerSample.DimensionCensus dim = new WatchtowerSample.DimensionCensus(
                "minecraft:overworld", 5116, 2200, 2640, 1420, 24, 361, 18, 24, List.of());
        WatchtowerSample.WorldCensus census = new WatchtowerSample.WorldCensus(
                Instant.parse("2026-10-31T21:45:30Z"), List.of(dim), List.of(pile), true);
        JsonObject json = LiveCensus.worldCensusToJson(census);
        assertEquals("2026-10-31T21:45:30Z", json.get("piles_at").getAsString());
        assertTrue(json.get("piles_truncated").getAsBoolean());
        JsonArray piles = json.getAsJsonArray("piles");
        assertEquals(1, piles.size());
        JsonObject row = piles.get(0).getAsJsonObject();
        assertEquals("minecraft:overworld", row.get("dimension").getAsString());
        assertEquals("items", row.get("kind").getAsString());
        assertEquals(WHEAT, row.get("type").getAsString());
        assertEquals(-22, row.get("chunk_x").getAsInt());
        assertEquals(73, row.get("chunk_z").getAsInt());
        assertEquals(-340, row.get("x").getAsInt());
        assertEquals(70, row.get("y").getAsInt());
        assertEquals(1180, row.get("z").getAsInt());
        assertEquals(812, row.get("count").getAsInt());
    }

    @Test
    void aCensusThatSkippedPilesSendsNoPileFields() {
        WatchtowerSample.DimensionCensus dim = new WatchtowerSample.DimensionCensus(
                "minecraft:overworld", 10, 2, 5, 40, 0, 0, 0, 1, List.of());
        JsonObject json = LiveCensus.worldCensusToJson(
                new WatchtowerSample.WorldCensus(Instant.parse("2026-10-31T21:45:30Z"), List.of(dim)));
        assertFalse(json.has("piles"));
        assertFalse(json.has("piles_at"));
        assertFalse(json.has("piles_truncated"));
    }

    // ---- main thread cost -------------------------------------------------------------------

    private static final int ENTITIES = 20_000;
    private static final int RUNS = 21;
    private static final int WARMUPS = 8;
    private static final double LIMIT_MS = 1.0;

    /** One item entity per slot: where it sits, so the timed loop does no random number work. */
    private static double[][] entities(int chunks, long seed) {
        Random r = new Random(seed);
        double[][] pos = new double[ENTITIES][3];
        for (int i = 0; i < ENTITIES; i++) {
            int chunk = r.nextInt(chunks);
            pos[i][0] = (chunk % 400) * 16 + r.nextInt(16) + 0.5;
            pos[i][1] = 60 + r.nextInt(30);
            pos[i][2] = (chunk / 400) * 16 + r.nextInt(16) + 0.5;
        }
        return pos;
    }

    private static double[] timeRuns(double[][] pos) {
        Object[] kinds = {COBBLE, WHEAT, "minecraft:bone"};
        PileCounter c = new PileCounter();
        double[] ms = new double[RUNS];
        for (int run = -WARMUPS; run < RUNS; run++) {
            c.reset();
            long t0 = System.nanoTime();
            for (int i = 0; i < ENTITIES; i++) {
                double[] p = pos[i];
                c.add((int) Math.floor(p[0]) >> 4, (int) Math.floor(p[2]) >> 4, p[0], p[1], p[2], kinds[i % 3]);
            }
            long took = System.nanoTime() - t0;
            if (run == -WARMUPS) {
                // Logged, not asserted: the very first pass runs before the JIT has compiled anything.
                System.out.printf("pile timing, cold first pass: %.3f ms%n", took / 1_000_000.0);
            }
            if (run >= 0) {
                ms[run] = took / 1_000_000.0;
            }
        }
        return ms;
    }

    private static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        return s[s.length / 2];
    }

    @Test
    void twentyThousandEntitiesAddUnderOneMillisecond() {
        double[][] pos = entities(3000, 11L);
        double[] ms = timeRuns(pos);
        double med = median(ms);
        System.out.printf("pile timing, 3000 chunks: median %.3f ms, min %.3f ms, max %.3f ms%n",
                med, Arrays.stream(ms).min().getAsDouble(), Arrays.stream(ms).max().getAsDouble());
        assertTrue(med < LIMIT_MS, "median of " + RUNS + " runs was " + med + " ms");
    }

    private static final int COLD_RUNS = 15;
    private static final double COLD_LIMIT_MS = 3.0;

    /**
     * The first census on a fresh counter, allocation of the table included. Robustness: median of
     * {@value #COLD_RUNS} fresh counters (not the max, so one GC pause or scheduler hiccup is dropped),
     * after the warm tests' JIT state is whatever the class already reached (not forced), and the bound is
     * three times the warm one. The first fresh run is logged apart because it can be interpreted.
     */
    @Test
    void aFreshCounterFirstCensusStaysUnderThreeMilliseconds() {
        double[][] pos = entities(3000, 31L);
        Object[] kinds = {COBBLE, WHEAT, "minecraft:bone"};
        double[] ms = new double[COLD_RUNS];
        for (int run = 0; run < COLD_RUNS; run++) {
            PileCounter c = new PileCounter();
            long t0 = System.nanoTime();
            for (int i = 0; i < ENTITIES; i++) {
                double[] p = pos[i];
                c.add((int) Math.floor(p[0]) >> 4, (int) Math.floor(p[2]) >> 4, p[0], p[1], p[2], kinds[i % 3]);
            }
            ms[run] = (System.nanoTime() - t0) / 1_000_000.0;
        }
        System.out.printf("pile timing, fresh counter first census: first %.3f ms%n", ms[0]);
        double med = median(ms);
        System.out.printf("pile timing, fresh counters: median %.3f ms, min %.3f ms, max %.3f ms%n",
                med, Arrays.stream(ms).min().getAsDouble(), Arrays.stream(ms).max().getAsDouble());
        assertTrue(med < COLD_LIMIT_MS, "median of " + COLD_RUNS + " fresh counters was " + med + " ms");
    }

    @Test
    void twentyThousandEntitiesPastTheCapStayUnderOneMillisecond() {
        double[][] pos = entities(12_000, 23L);
        double[] ms = timeRuns(pos);
        double med = median(ms);
        System.out.printf("pile timing, 12000 chunks (past cap): median %.3f ms, min %.3f ms, max %.3f ms%n",
                med, Arrays.stream(ms).min().getAsDouble(), Arrays.stream(ms).max().getAsDouble());
        assertTrue(med < LIMIT_MS, "median of " + RUNS + " runs was " + med + " ms");
    }
}
