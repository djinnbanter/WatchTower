package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The early crash scan after boot (21 Nov) stamps the status once, before any periodic run. On a server that has
 * rollup history, that stamp must grade the same as the scorecard built from the same rollups: "no performance
 * history yet" is for a server that really has none, not for a cache that has not been filled yet.
 */
class EarlyScanStatusAgreementTest {

    @TempDir
    Path dir;

    private SqliteWriter writer;
    private Path rollupsPath;

    @AfterEach
    void close() throws Exception {
        if (rollupsPath != null) {
            MetricsStores.unbind(rollupsPath);
        }
        if (writer != null) {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static JsonObject calmRow(long agoSec) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(20.0, 20.0, 3, 2.0, 6.0, 30.0, 19.5);
        return acc.finalizeRow(minute);
    }

    private OpsStore openJsonOps(long[] agesSec) throws Exception {
        rollupsPath = dir.resolve("watchtower").resolve("performance-rollups.json");
        Files.createDirectories(rollupsPath.getParent());
        JsonMetricsStore metrics = new JsonMetricsStore();
        metrics.configureRollups(rollupsPath, 90, true);
        for (long age : agesSec) {
            metrics.appendRollup(calmRow(age));
        }
        if (agesSec.length > 0) {
            metrics.flushRollups();
        }
        MetricsStores.bind(rollupsPath, metrics);
        return new JsonOpsStore(dir.resolve("ops-cache.json"), dir.resolve("state.json"));
    }

    private SqliteOpsStore openOps(boolean withRows) throws Exception {
        return openSqliteOps(withRows ? new long[] {600, 1200} : new long[0]);
    }

    private SqliteOpsStore openSqliteOps(long[] agesSec) throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        rollupsPath = dir.resolve("watchtower").resolve("performance-rollups.json");
        SqliteMetricsStore metrics = new SqliteMetricsStore(writer);
        metrics.configureLive(1, 24, 30, null);
        metrics.configureRollups(null, 90, true);
        for (long age : agesSec) {
            metrics.appendRollup(calmRow(age));
        }
        if (agesSec.length > 0) {
            metrics.flushRollups();
        }
        MetricsStores.bind(rollupsPath, metrics);
        return SqliteOpsStore.open(writer, dir.resolve("state.json"));
    }

    /** The early scan: an empty crash scan on a store with no scorecard block yet, run off the server thread. */
    private JsonObject earlyScan(OpsStore ops, boolean onServerThread) throws Exception {
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(() -> {
            if (onServerThread) {
                ServerThread.bind(Thread.currentThread());
            }
            try {
                CrashMtimeScanner.ScanResult scan = new CrashMtimeScanner.ScanResult(
                        Instant.now(), 0, 0, List.of(), new LinkedHashMap<>(), new LinkedHashMap<>());
                OpsCacheWriter.applyScanResult(ops, dir.resolve("state.json"), rollupsPath, scan, OpsCacheSchema.SOURCE_SCAN);
            } catch (Throwable e) {
                err.set(e);
            } finally {
                if (onServerThread) {
                    ServerThread.unbind();
                }
            }
        }, onServerThread ? "Server thread" : "Job thread");
        t.start();
        t.join();
        assertNull(err.get());
        return ops.readDocument();
    }

    private String liveScorecardGrade(JsonObject doc) {
        return ScorecardBuilder.build(doc, rollupsPath, 19.0, 50.0, 30).get("grade").getAsString();
    }

    @Test
    void earlyScanOffTheServerThreadGradesLikeTheScorecard() throws Exception {
        SqliteOpsStore ops = openOps(true);
        JsonObject doc = earlyScan(ops, false);
        assertEquals("healthy", liveScorecardGrade(doc));
        assertEquals(liveScorecardGrade(doc), doc.getAsJsonObject(OpsCacheSchema.STATUS).get("grade").getAsString(),
                doc.getAsJsonObject(OpsCacheSchema.STATUS).toString());
    }

    @Test
    void aColdCacheNeverStampsNoHistoryOverRealHistory() throws Exception {
        SqliteOpsStore ops = openOps(true);
        JsonObject doc = earlyScan(ops, true);
        assertEquals(liveScorecardGrade(doc), doc.getAsJsonObject(OpsCacheSchema.STATUS).get("grade").getAsString(),
                doc.getAsJsonObject(OpsCacheSchema.STATUS).toString());
    }

    /** Seven-day history, nothing in the last 24 hours (a restart after a quiet day): not "no history". */
    private static final long[] OLD_ONLY = {3L * 86400, 4L * 86400, 5L * 86400};

    @Test
    void jsonWithSevenDayHistoryAndNoRecentSamplesGradesLikeTheScorecard() throws Exception {
        OpsStore ops = openJsonOps(OLD_ONLY);
        JsonObject doc = earlyScan(ops, false);
        JsonObject status = doc.getAsJsonObject(OpsCacheSchema.STATUS);
        assertEquals("healthy", liveScorecardGrade(doc), doc.toString());
        assertEquals(liveScorecardGrade(doc), status.get("grade").getAsString(), status.toString());
    }

    @Test
    void sqliteWithSevenDayHistoryAndNoRecentSamplesGradesLikeTheScorecard() throws Exception {
        SqliteOpsStore ops = openSqliteOps(OLD_ONLY);
        JsonObject doc = earlyScan(ops, false);
        JsonObject status = doc.getAsJsonObject(OpsCacheSchema.STATUS);
        assertEquals("healthy", liveScorecardGrade(doc), doc.toString());
        assertEquals(liveScorecardGrade(doc), status.get("grade").getAsString(), status.toString());
    }

    @Test
    void jsonWithNoRowsAtAllStillSaysNoHistory() throws Exception {
        OpsStore ops = openJsonOps(new long[0]);
        JsonObject doc = earlyScan(ops, false);
        assertEquals("degraded", doc.getAsJsonObject(OpsCacheSchema.STATUS).get("grade").getAsString());
        assertEquals("degraded", liveScorecardGrade(doc));
    }

    @Test
    void aMarkerBlockIsRebuiltByTheOpsLogPathOnceTheRollupsAreReadable() throws Exception {
        SqliteOpsStore ops = openOps(true);
        JsonObject cold = earlyScan(ops, true);
        assertEquals(true, cold.getAsJsonObject(OpsCacheSchema.SCORECARD).has(OpsCacheSchema.ROLLUPS_PENDING),
                cold.getAsJsonObject(OpsCacheSchema.SCORECARD).toString());
        JsonObject warm = earlyScan(ops, false);
        assertEquals(false, warm.getAsJsonObject(OpsCacheSchema.SCORECARD).has(OpsCacheSchema.ROLLUPS_PENDING));
    }

    @Test
    void aServerWithNoHistoryStillSaysSo() throws Exception {
        SqliteOpsStore ops = openOps(false);
        JsonObject doc = earlyScan(ops, false);
        JsonObject status = doc.getAsJsonObject(OpsCacheSchema.STATUS);
        assertEquals("degraded", status.get("grade").getAsString());
        assertEquals("no_rollup_history", status.getAsJsonArray("reasons").get(0).getAsJsonObject().get("code").getAsString());
    }
}
