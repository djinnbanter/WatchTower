package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R46 T3: the ops cache keeps one {@code status} block, stamped by every save and never written on a read. */
class OpsCacheStatusTest {

    @TempDir
    Path temp;

    @AfterEach
    void clearHook() {
        OpsCacheWriter.duringEvalForTest = null;
    }

    private static JsonObject status(OpsStore store) throws Exception {
        JsonObject doc = store.readDocument();
        assertTrue(doc.has(OpsCacheSchema.STATUS), "the saved document carries a status block");
        return doc.getAsJsonObject(OpsCacheSchema.STATUS);
    }

    private static void setUnreviewed(OpsStore store, int n) throws Exception {
        OpsCacheWriter.mutate(store, doc -> {
            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, n);
            doc.add(OpsCacheSchema.CRASHES, crashes);
        });
    }

    private static void setScorecard(OpsStore store, int sampleMinutes, int lowTps) throws Exception {
        OpsCacheWriter.mutate(store, doc -> {
            JsonObject sc = new JsonObject();
            sc.addProperty("sample_minutes_24h", sampleMinutes);
            sc.addProperty("low_tps_minutes_24h", lowTps);
            doc.add(OpsCacheSchema.SCORECARD, sc);
        });
    }

    @Test
    void writeStoresStatus() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();

        setUnreviewed(store, 2);
        JsonObject s = status(store);
        assertEquals("critical", s.get("grade").getAsString());
        assertEquals("Critical", s.get("grade_word").getAsString());
        assertEquals("critical", s.get("status").getAsString());
        assertEquals(2, s.get("unreviewed_crashes").getAsInt());
        assertEquals("unreviewed_crashes", s.getAsJsonArray("reasons").get(0).getAsJsonObject().get("code").getAsString());

        // Another save site: the block follows the new document, not the old one.
        setUnreviewed(store, 0);
        s = status(store);
        assertEquals("degraded", s.get("grade").getAsString(), "no performance block yet reads as an empty rollup");
        assertEquals(0, s.get("unreviewed_crashes").getAsInt());

        setScorecard(store, 1440, 0);
        s = status(store);
        assertEquals("healthy", s.get("grade").getAsString());
        assertEquals("ok", s.get("status").getAsString());
        assertEquals(0, s.getAsJsonArray("reasons").size());

        setScorecard(store, 1440, 60);
        assertEquals("degraded", status(store).get("grade").getAsString(), "many low-TPS minutes degrade the grade");

        // A save through a different writer method stamps too.
        OpsCacheWriter.applyRunningMods(store, new JsonArray());
        assertTrue(store.readDocument().has(OpsCacheSchema.STATUS));
        assertTrue(status(store).has("computed_at"));
    }

    @Test
    void aSkippedSaveIsNotStamped() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        setUnreviewed(store, 1);
        JsonObject before = status(store);
        StatusStamp.save(store, save -> {
            save.document().add(OpsCacheSchema.CRASHES, new JsonObject());
            save.skipWrite();
        });
        assertEquals(before, status(store), "a save that writes nothing leaves the block alone");
    }

    @Test
    void blockFollowsLatestWrite() throws Exception {
        IssueSuppressionStore none = IssueSuppressionStore.load(temp.resolve("s.json"), "", "");

        // The evaluated copy swaps in: the block matches the document the swap wrote.
        InMemoryOpsStore plain = new InMemoryOpsStore();
        setUnreviewed(plain, 1);
        OpsCacheWriter.refreshIssuesLive(plain, true, 7.0, null, 48.0, none, null);
        assertEquals(1, status(plain).get("unreviewed_crashes").getAsInt());

        // A lost swap: another writer saves while the pass runs, the pass runs again, and the block follows the last write.
        InMemoryOpsStore lost = new InMemoryOpsStore();
        setUnreviewed(lost, 1);
        AtomicInteger runs = new AtomicInteger();
        OpsCacheWriter.duringEvalForTest = () -> {
            if (runs.incrementAndGet() == 1) {
                try {
                    setUnreviewed(lost, 5);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        OpsCacheWriter.refreshIssuesLive(lost, true, 7.0, null, 48.0, none, null);
        assertEquals(2, runs.get(), "the first pass lost its swap");
        assertEquals(5, status(lost).get("unreviewed_crashes").getAsInt());
        assertEquals("critical", status(lost).get("grade").getAsString());

        // The locked fallback: three passes lose, the fourth runs inside the lock.
        InMemoryOpsStore busy = new InMemoryOpsStore();
        setUnreviewed(busy, 1);
        AtomicInteger busyRuns = new AtomicInteger();
        OpsCacheWriter.duringEvalForTest = () -> {
            int n = busyRuns.incrementAndGet();
            if (n <= 3) {
                try {
                    setUnreviewed(busy, 10 + n);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        OpsCacheWriter.refreshIssuesLive(busy, true, 7.0, null, 48.0, none, null);
        assertEquals(4, busyRuns.get(), "three lost swaps, then the locked pass");
        assertEquals(13, status(busy).get("unreviewed_crashes").getAsInt());
        assertEquals(13, busy.readDocument().getAsJsonObject(OpsCacheSchema.CRASHES)
                .get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt());
    }

    @Test
    void oldCacheComputesOnRead() throws Exception {
        // An old cache: crashes and a scorecard, no status key. The seed goes in through a raw store save.
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> {
            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 3);
            save.document().add(OpsCacheSchema.CRASHES, crashes);
        });
        JsonObject old = store.readDocument();
        assertFalse(old.has(OpsCacheSchema.STATUS));

        StatusLimits limits = StatusLimits.live();
        JsonObject read = StatusStamp.readOrCompute(old, null, limits, Instant.EPOCH);
        assertEquals("critical", read.get("grade").getAsString());
        assertEquals(3, read.get("unreviewed_crashes").getAsInt());

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), old, temp.resolve("rollups.json"), null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, null);
        assertEquals("Critical", meta.getAsJsonObject("status").get("grade_word").getAsString(),
                "Overview computes at read time for an old cache");
        assertEquals(3, meta.getAsJsonObject("status").get("unreviewed_crashes").getAsInt());

        assertFalse(store.readDocument().has(OpsCacheSchema.STATUS), "a read never writes the block back");
        assertFalse(old.has(OpsCacheSchema.STATUS), "and never edits the document it was given");
    }

    @Test
    void aStoredBlockBeatsAComputedOne() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        setUnreviewed(store, 4);
        JsonObject doc = store.readDocument();
        doc.getAsJsonObject(OpsCacheSchema.STATUS).addProperty("grade_word", "Stored");
        JsonObject read = StatusStamp.readOrCompute(doc, null, StatusLimits.live(), Instant.EPOCH);
        assertEquals("Stored", read.get("grade_word").getAsString());
    }
}
