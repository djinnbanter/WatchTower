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
import java.nio.file.Files;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Old reports are not part of the grade (maintainer, 21 Nov). The latest report says health warning or critical, the
 * ops cache keeps no report_health word (or a stale one), live inputs are calm and two warning issues are open.
 * /api/overview/meta must give one grade for its status block and its scorecard, every reader of the stored status
 * must give the same one, and the report word must not move it.
 */
class OverviewGradeAgreementTest {

    @TempDir
    Path dir;

    private static final String ISSUES = "{\"issues_live\":["
            + "{\"id\":\"issue.a\",\"severity\":\"warning\",\"status\":\"open\"},"
            + "{\"id\":\"issue.b\",\"severity\":\"warning\",\"status\":\"open\"}],"
            + "\"crashes\":{\"unreviewed\":0},"
            + "\"scorecard\":{\"low_tps_minutes_24h\":0,\"mspt_p95_24h\":21.0,\"sample_minutes_24h\":2}}";

    private static JsonObject latestReportFacts() {
        return JsonParser.parseString("{\"health\":{\"status\":\"warning\"}}").getAsJsonObject();
    }

    /** An ops cache as the live writers leave it: stamped from the cache alone, no report_health. */
    private static void seed(OpsStore store) throws Exception {
        JsonObject seed = JsonParser.parseString(ISSUES).getAsJsonObject();
        StatusStamp.save(store, save -> {
            for (String key : seed.keySet()) {
                save.document().add(key, seed.get(key).deepCopy());
            }
        });
    }

    /** Two calm minutes of rollups, so the scorecard side sees history like the real server did. */
    private Path calmRollups() throws Exception {
        Instant recent = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Path p = dir.resolve("rollups.json");
        Files.writeString(p, "{\"retention_days\":90,\"rows\":["
                + "{\"ts\":\"" + recent.minus(30, ChronoUnit.MINUTES) + "\",\"mspt_p95\":20},"
                + "{\"ts\":\"" + recent.minus(29, ChronoUnit.MINUTES) + "\",\"mspt_p95\":22}]}");
        return p;
    }

    private JsonObject meta(OpsStore store, JsonObject facts) throws Exception {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, facts, store.readDocument(), calmRollups(), null,
                ReportConfig.fromMap(Map.of()), 8, false, false, false, null, null);
        return meta;
    }

    private static String statusGrade(JsonObject meta) {
        return meta.getAsJsonObject("status").get("grade").getAsString();
    }

    private static String scorecardGrade(JsonObject meta) {
        return meta.getAsJsonObject("scorecard").get("grade").getAsString();
    }

    private void checkAgreement(OpsStore store, String reportWord, String plantedCacheWord) throws Exception {
        seed(store);
        if (plantedCacheWord != null) {
            // A leftover word from an older build: data only, it must not grade.
            StatusStamp.save(store, save -> save.document().addProperty(OpsCacheSchema.REPORT_HEALTH, plantedCacheWord));
        }
        JsonObject facts = JsonParser.parseString("{\"health\":{\"status\":\"" + reportWord + "\"}}").getAsJsonObject();

        JsonObject withFacts = meta(store, facts);
        JsonObject noFacts = meta(store, null);
        // Calm live inputs, open warnings do not change the grade: healthy whatever the last report said.
        assertEquals("healthy", scorecardGrade(withFacts), "scorecard ignores the report word");
        assertEquals("healthy", statusGrade(withFacts), "status ignores the report word");
        assertEquals(scorecardGrade(withFacts), statusGrade(withFacts), "meta status vs meta scorecard");
        assertEquals(scorecardGrade(noFacts), statusGrade(noFacts));
        assertEquals(0, withFacts.getAsJsonObject("scorecard").getAsJsonArray("grade_reasons").size());
        assertEquals(0, withFacts.getAsJsonObject("status").getAsJsonArray("reasons").size());

        // Readers that get no facts (Issues peek, brief, status route, support pack) read the stored block.
        String stored = StatusStamp.readOrCompute(store.readDocument(), null, StatusLimits.live(), Instant.EPOCH)
                .get("grade").getAsString();
        assertEquals("healthy", stored);
        String withReport = StatusStamp.readOrCompute(store.readDocument(), facts, StatusLimits.live(), Instant.EPOCH)
                .get("grade").getAsString();
        assertEquals("healthy", withReport);

        // An unreviewed crash still makes it critical, with or without a report word.
        StatusStamp.save(store, save -> {
            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
            save.document().add(OpsCacheSchema.CRASHES, crashes);
        });
        JsonObject crash = meta(store, facts);
        assertEquals("critical", statusGrade(crash));
        assertEquals("critical", scorecardGrade(crash));
    }

    @Test
    void jsonEngine() throws Exception {
        for (String word : new String[] {"warning", "critical"}) {
            Path sub = Files.createDirectories(dir.resolve("j-" + word));
            checkAgreement(new JsonOpsStore(sub.resolve("ops-cache.json"), sub.resolve("state.json")), word, null);
        }
        Path planted = Files.createDirectories(dir.resolve("j-planted"));
        checkAgreement(new JsonOpsStore(planted.resolve("ops-cache.json"), planted.resolve("state.json")), "ok", "critical");
    }

    @Test
    void sqliteEngine() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        try {
            checkAgreement(SqliteOpsStore.open(writer, dir.resolve("state.json")), "warning", null);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }
}
