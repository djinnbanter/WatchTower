package dev.mcstatus.watchtower.core.ops;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Discovery and report finishes call reconcileFromFacts on the Server thread in SQLite mode. */
class ReconcileOnServerThreadSqliteTest {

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

    private SqliteOpsStore ops;
    private Path statePath;
    private JsonObject facts;

    private SqliteMetricsStore openMetrics(boolean withRows) throws Exception {
        SqliteMetricsStore metrics = new SqliteMetricsStore(writer);
        metrics.configureLive(1, 24, 30, null);
        metrics.configureRollups(null, 90, true);
        if (withRows) {
            metrics.appendRollup(lowTpsRow(600));
            metrics.appendRollup(lowTpsRow(1200));
            metrics.flushRollups();
        }
        return metrics;
    }

    private void setUp() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        rollupsPath = dir.resolve("watchtower").resolve("performance-rollups.json");
        statePath = dir.resolve("state.json");
        ops = SqliteOpsStore.open(writer, statePath);
        Path serverDir = Files.createDirectories(dir.resolve("server"));
        facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        facts.add("meta", meta);
    }

    private JsonObject reconcile(boolean onServerThread) throws Exception {
        AtomicReference<JsonObject> saved = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        Runnable body = () -> {
            try {
                saved.set(OpsCacheWriter.reconcileFromFacts(ops, statePath, rollupsPath, facts, 72));
            } catch (Throwable t) {
                err.set(t);
            }
        };
        Thread t = new Thread(() -> {
            if (onServerThread) {
                ServerThread.bind(Thread.currentThread());
            }
            try {
                body.run();
            } finally {
                if (onServerThread) {
                    ServerThread.unbind();
                }
            }
        }, onServerThread ? "Server thread" : "Other thread");
        t.start();
        t.join();
        assertNull(err.get());
        return saved.get().getAsJsonObject(OpsCacheSchema.SCORECARD);
    }

    /** Boot: discovery finishes on the server thread with a cold rollup cache. The last good scorecard stays. */
    @Test
    void coldCacheOnTheServerThreadKeepsThePriorScorecard() throws Exception {
        setUp();
        MetricsStores.bind(rollupsPath, openMetrics(true));
        JsonObject prior = reconcile(false);
        assertEquals(2, prior.get("low_tps_minutes_24h").getAsInt());
        assertTrue(prior.get("sample_minutes_24h").getAsInt() > 0);

        MetricsStores.unbind(rollupsPath);
        MetricsStores.bind(rollupsPath, openMetrics(false));
        JsonObject after = reconcile(true);
        assertEquals(prior, after);
        assertEquals(prior, ops.readDocument().getAsJsonObject(OpsCacheSchema.SCORECARD));
    }

    /** No prior scorecard and a cold cache: no 0 is written, so the status reads it as unknown, not as empty data. */
    @Test
    void coldCacheWithNoPriorScorecardWritesNoPerformanceKeys() throws Exception {
        setUp();
        MetricsStores.bind(rollupsPath, openMetrics(true));
        JsonObject scorecard = reconcile(true);
        assertFalse(scorecard.has("sample_minutes_24h"), scorecard.toString());
        assertFalse(scorecard.has("low_tps_minutes_24h"), scorecard.toString());
        assertFalse(scorecard.has("mspt_p95_24h"), scorecard.toString());
    }

    /** Once the cache is warm, the server thread writes real figures. */
    @Test
    void warmCacheOnTheServerThreadWritesTheScorecard() throws Exception {
        setUp();
        SqliteMetricsStore metrics = openMetrics(true);
        MetricsStores.bind(rollupsPath, metrics);
        metrics.rollupSummary(24);
        metrics.rollupSummary(24 * 7);
        JsonObject scorecard = reconcile(true);
        assertEquals(2, scorecard.get("low_tps_minutes_24h").getAsInt());
        assertEquals(scorecard, ops.readDocument().getAsJsonObject(OpsCacheSchema.SCORECARD));
    }

    private static JsonObject lowTpsRow(long agoSec) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(12.0, 20.0, 3, 2.0, 6.0, 30.0, 19.5);
        return acc.finalizeRow(minute);
    }
}
