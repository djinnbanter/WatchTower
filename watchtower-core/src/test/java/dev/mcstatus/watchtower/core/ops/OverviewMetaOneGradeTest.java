package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * One grade per reader (21 Nov). Inside one /api/overview/meta answer the scorecard grade is the status block's
 * grade, and an answer the dashboard cache kept is brought up to the stored status block at read time, so meta,
 * the Issues peek and the status route never show two grades at the same moment.
 */
class OverviewMetaOneGradeTest {

    @TempDir
    Path dir;

    private static final String CALM = "{\"crashes\":{\"unreviewed\":0},"
            + "\"scorecard\":{\"low_tps_minutes_24h\":0,\"mspt_p95_24h\":21.0,\"sample_minutes_24h\":2}}";

    private static void seed(OpsStore store) throws Exception {
        JsonObject seed = JsonParser.parseString(CALM).getAsJsonObject();
        StatusStamp.save(store, save -> {
            for (String key : seed.keySet()) {
                save.document().add(key, seed.get(key).deepCopy());
            }
        });
    }

    /** The meta as the builder makes it. The rollup file does not exist, so the scorecard finds no history. */
    private JsonObject meta(OpsStore store) throws Exception {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, null, store.readDocument(), dir.resolve("none.json"), null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, null);
        return meta;
    }

    private static String grade(JsonObject block) {
        return block.get("grade").getAsString();
    }

    /** The grade the peek and the status route show: the stored block, read with no facts. */
    private static String stored(OpsStore store) throws Exception {
        return grade(StatusStamp.readOrCompute(store.readDocument(), null, StatusLimits.live(), Instant.EPOCH));
    }

    private void check(OpsStore store) throws Exception {
        seed(store);
        // (a) one answer: the stored status says healthy, the scorecard read no rollup history. One grade.
        JsonObject first = meta(store);
        assertEquals(grade(first.getAsJsonObject("status")), grade(first.getAsJsonObject("scorecard")), first.toString());
        assertEquals(stored(store), grade(first.getAsJsonObject("status")));

        // (b) the stored block moves on (an unreviewed crash) while the cache still holds the older answer.
        StatusStamp.save(store, save -> {
            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
            save.document().add(OpsCacheSchema.CRASHES, crashes);
        });
        assertEquals("critical", stored(store));
        JsonObject kept = OverviewMetaBuilder.withCurrentStatus(first, store.readDocument().getAsJsonObject("status"));
        assertEquals("critical", grade(kept.getAsJsonObject("status")), "meta.status follows the stored block");
        assertEquals("critical", grade(kept.getAsJsonObject("scorecard")), "meta.scorecard follows meta.status");
        assertEquals(stored(store), grade(kept.getAsJsonObject("status")));
        assertEquals(kept.getAsJsonObject("status").get("grade_word").getAsString(),
                kept.getAsJsonObject("scorecard").get("grade_word").getAsString());
        assertEquals(kept.getAsJsonObject("status").getAsJsonArray("reasons").toString(),
                kept.getAsJsonObject("scorecard").getAsJsonArray("grade_reasons").toString());
    }

    /** A cached answer is rebuilt, not overlaid, when the stored grade or unreviewed crash count moved. */
    private void checkMoved(OpsStore store) throws Exception {
        seed(store);
        JsonObject cached = meta(store);
        JsonObject same = store.readDocument().getAsJsonObject("status");
        assertEquals(false, OverviewMetaBuilder.statusMoved(cached, same));
        StatusStamp.save(store, save -> {
            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
            save.document().add(OpsCacheSchema.CRASHES, crashes);
        });
        JsonObject moved = store.readDocument().getAsJsonObject("status");
        assertEquals(true, OverviewMetaBuilder.statusMoved(cached, moved));
        JsonObject onlyCount = same.deepCopy();
        onlyCount.addProperty("unreviewed_crashes", 2);
        assertEquals(true, OverviewMetaBuilder.statusMoved(cached, onlyCount));
        JsonObject onlyOpen = same.deepCopy();
        onlyOpen.addProperty("open_issue_count", 7);
        assertEquals(true, OverviewMetaBuilder.statusMoved(cached, onlyOpen), "a changed open count is a move");
        JsonObject onlyBadge = same.deepCopy();
        onlyBadge.addProperty("issues_badge_count", 9);
        assertEquals(true, OverviewMetaBuilder.statusMoved(cached, onlyBadge));
        assertEquals(false, OverviewMetaBuilder.statusMoved(cached, null));
    }

    @Test
    void aMovedStoredStatusAsksForARebuildJson() throws Exception {
        checkMoved(new JsonOpsStore(dir.resolve("m-ops.json"), dir.resolve("m-state.json")));
    }

    @Test
    void aMovedStoredStatusAsksForARebuildSqlite() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("m.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        try {
            checkMoved(SqliteOpsStore.open(writer, dir.resolve("m-state.json")));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void jsonEngine() throws Exception {
        check(new JsonOpsStore(dir.resolve("ops-cache.json"), dir.resolve("state.json")));
    }

    @Test
    void sqliteEngine() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        try {
            check(SqliteOpsStore.open(writer, dir.resolve("state.json")));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }
}
