package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.status.StatusInputs;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusProjection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Rule: every unreviewed crash counts however old it is, until someone reviews it. That has to hold in the
 * report facts too, not only in the ops cache: facts health, brief, digest, ops cache and the live status
 * all say the same thing.
 */
class OldUnreviewedCrashAgreementTest {

    private static final Path NO_ROLLUPS = Path.of("nonexistent-rollups.json");
    private static final String OLD = "crash-2026-09-08_10.00.00-server.txt";

    @TempDir
    Path tmp;

    /** A real server folder whose only crash file is 60 days old, scanned by the real report scanner. */
    private JsonObject stagingWithOldCrash(Path state) throws Exception {
        Path dir = tmp.resolve("server");
        JsonObject staging = FactsAssemblyCases.serverStaging(dir, false);
        Files.delete(dir.resolve("crash-reports/crash-2026-11-07_10.00.00-server.txt"));
        Path old = dir.resolve("crash-reports").resolve(OLD);
        Files.writeString(old, "---- Minecraft Crash Report ----\nDescription: Ticking entity\n");
        Files.setLastModifiedTime(old, FileTime.from(FactsAssemblyCases.NOW.minusSeconds(60L * 86400)));
        double cutoff = FactsAssemblyCases.NOW.minusSeconds(24L * 3600).getEpochSecond();
        JsonObject acks = StateManager.getAcknowledgedCrashes(state);
        CrashReportScanner.scanCrashReports(dir.toString(), staging, cutoff, ReportProgress.NOOP, acks);
        staging.getAsJsonObject("optional").add("acknowledged_crashes", acks);
        return staging;
    }

    private static JsonObject facts(JsonObject staging) {
        return FactsBuilder.buildFacts(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
    }

    private static int cacheUnreviewed(JsonObject doc) {
        return doc.getAsJsonObject(OpsCacheSchema.CRASHES).get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt();
    }

    private static String live(JsonObject ops, JsonObject facts) {
        return StatusProjection.of(StatusInputs.from(ops, facts, new StatusLimits(50.0, 5), Instant.EPOCH)).grade();
    }

    private static JsonObject scorecard(JsonObject facts, JsonObject ops) {
        return ScorecardBuilder.build(ops, NO_ROLLUPS, 19.5, 50.0, 5);
    }

    @Test
    void oldUnreviewedCrashIsCriticalEverywhereAndReviewingItClearsEverywhere() throws Exception {
        Path state = tmp.resolve("state.json");
        Path rollups = tmp.resolve("rollups.json");

        JsonObject facts = facts(stagingWithOldCrash(state));
        assertEquals("critical", facts.getAsJsonObject("health").get("status").getAsString(), "facts health");
        assertTrue(BriefWriter.writeBrief(facts).contains("CRITICAL"), "brief header");

        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.reconcileFromFacts(store, state, rollups, facts, 24);
        JsonObject ops = store.readDocument();
        assertEquals(1, cacheUnreviewed(ops), "ops cache");
        assertEquals("critical", live(ops, facts), "live status (issues/peek reads this)");
        assertEquals("critical", scorecard(facts, ops).get("grade").getAsString(), "scorecard grade");
        JsonObject entry = WeeklyDigestBuilder.build(ops, scorecard(facts, ops), List.of(), null, "auto",
                new WeeklyDigestBuilder.Settings(true, 7, 8), FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        assertEquals("critical", entry.get("grade").getAsString(), "digest entry");

        // Someone reviews it: no surface says critical any more (the fixture server still has lag and memory noise, so not healthy).
        StateManager.acknowledgeCrash(state, OLD, Instant.now());
        JsonObject clear = facts(stagingWithOldCrash(state));
        assertNotEquals("critical", clear.getAsJsonObject("health").get("status").getAsString(), "facts after review");
        assertFalse(BriefWriter.writeBrief(clear).contains("CRITICAL"), "brief after review");
        OpsCacheWriter.reconcileFromFacts(store, state, rollups, clear, 24);
        JsonObject opsClear = store.readDocument();
        assertEquals(0, cacheUnreviewed(opsClear), "ops cache after review");
        assertNotEquals("critical", live(opsClear, clear), "live status after review");
        assertNotEquals("critical", scorecard(clear, opsClear).get("grade").getAsString(), "scorecard after review");
    }

    @Test
    void oldRowsAreMarkedBeforeWindowSoWindowCountersCanSkipThem() throws Exception {
        JsonObject staging = stagingWithOldCrash(tmp.resolve("state.json"));
        var rows = staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports");
        JsonObject old = null;
        for (var el : rows) {
            if (OLD.equals(el.getAsJsonObject().get("file").getAsString())) {
                old = el.getAsJsonObject();
            }
        }
        assertTrue(old != null, rows.toString());
        assertTrue(old.has("before_window") && old.get("before_window").getAsBoolean(), old.toString());
    }
}
