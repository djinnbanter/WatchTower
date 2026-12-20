package dev.mcstatus.watchtower.core.report.engine;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.DiskJumpCheck;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DiskJumpChainTest {

    @TempDir
    Path serverDir;
    @TempDir
    Path outDir;

    private Path statePath() throws Exception {
        Path statePath = serverDir.resolve("watchtower").resolve(WatchtowerFiles.STATE_FILENAME);
        Files.createDirectories(statePath.getParent());
        return statePath;
    }

    private ReportConfig config(Path statePath) {
        return ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(statePath.toAbsolutePath().toString())
                .lookbackHours(24)
                .incremental(false)
                .javaRunning(false)
                .panelRunning(false)
                .loader("neoforge")
                .build();
    }

    /** A baseline from before the disk grew: almost empty, so the real disk now looks like a big jump. */
    private void seedOldBaseline(Path statePath) throws Exception {
        JsonObject sys = new JsonObject();
        sys.addProperty("disk_use_pct", 0.0);
        sys.addProperty("disk_free_gb", 1.0e9);
        JsonObject state = new JsonObject();
        state.add("disk_baseline", DiskJumpEvaluator.baselineFromSystem(sys, Instant.now().minusSeconds(3600)));
        StateManager.writeStateObject(statePath, state);
    }

    private JsonObject jumpBlock(Path statePath) throws Exception {
        OpsStore ops = OpsStores.forServer(serverDir, statePath);
        return ops.readSection(OpsCacheSchema.DISK_JUMP).getAsJsonObject();
    }

    private static JsonObject sys(double pct, double free) {
        JsonObject o = new JsonObject();
        o.addProperty("disk_use_pct", pct);
        o.addProperty("disk_free_gb", free);
        return o;
    }

    private void report(Path statePath, JsonObject system, Instant now) throws Exception {
        DiskJumpCheck.run(OpsStores.forServer(serverDir, statePath), statePath, system, 5.0, 10.0, true, now);
        JsonObject facts = new JsonObject();
        facts.add("system", system);
        StateManager.updateAfterReport(statePath, "w", facts, 24);
    }

    private void scan(Path statePath, JsonObject system, Instant now) throws Exception {
        DiskJumpCheck.run(OpsStores.forServer(serverDir, statePath), statePath, system, 5.0, 10.0, false, now);
    }

    /** Baseline 40%, then a report at 70% raises the jump and moves the baseline. */
    private Instant jumpedByReport(Path statePath) throws Exception {
        Instant t0 = Instant.now();
        JsonObject first = new JsonObject();
        first.add("system", sys(40.0, 100.0));
        StateManager.updateAfterReport(statePath, "w", first, 24);
        report(statePath, sys(70.0, 70.0), t0);
        return t0;
    }

    @Test
    void growthThenReportThenScanKeepsTheJump() throws Exception {
        Path statePath = statePath();
        Instant t0 = jumpedByReport(statePath);
        assertTrue(jumpBlock(statePath).get("active").getAsBoolean(), "the report raises the jump");
        scan(statePath, sys(70.0, 70.0), t0.plusSeconds(60));
        assertTrue(jumpBlock(statePath).get("active").getAsBoolean(), "a scan one minute later does not clear it");
        scan(statePath, sys(70.0, 70.0), t0.plusSeconds(3600));
        assertTrue(jumpBlock(statePath).get("active").getAsBoolean(), "still active one scan later, nothing freed");
    }

    @Test
    void scanWithNoDiskSampleKeepsTheReportJump() throws Exception {
        Path statePath = statePath();
        Instant t0 = jumpedByReport(statePath);
        scan(statePath, new JsonObject(), t0.plusSeconds(60));
        JsonObject block = jumpBlock(statePath);
        assertTrue(block.get("active").getAsBoolean(), "a scan that could not read the disk must not clear the jump");
        assertTrue(block.has(DiskJumpCheck.FROM_REPORT));
    }

    @Test
    void scanClearsTheReportJumpWhenSpaceIsFreed() throws Exception {
        Path statePath = statePath();
        Instant t0 = jumpedByReport(statePath);
        scan(statePath, sys(41.0, 99.0), t0.plusSeconds(3600));
        JsonObject block = jumpBlock(statePath);
        assertFalse(block.get("active").getAsBoolean(), "growth from the pre-jump sample is under the threshold");
        assertFalse(block.has(DiskJumpCheck.FROM_REPORT));
    }

    @Test
    void scanClearsTheReportJumpAfterTwentyFourHours() throws Exception {
        Path statePath = statePath();
        Instant t0 = jumpedByReport(statePath);
        scan(statePath, sys(70.0, 70.0), t0.plus(DiskJumpCheck.REPORT_JUMP_MAX_AGE).minusSeconds(60));
        assertTrue(jumpBlock(statePath).get("active").getAsBoolean(), "just under 24 h still holds");
        scan(statePath, sys(70.0, 70.0), t0.plus(DiskJumpCheck.REPORT_JUMP_MAX_AGE).plusSeconds(60));
        assertFalse(jumpBlock(statePath).get("active").getAsBoolean(), "over 24 h clears with nothing freed");
    }

    @Test
    void nextFlatReportClearsTheJump() throws Exception {
        Path statePath = statePath();
        Instant t0 = jumpedByReport(statePath);
        report(statePath, sys(70.0, 70.0), t0.plusSeconds(7200));
        assertFalse(jumpBlock(statePath).get("active").getAsBoolean(), "the disk is flat since the last report");
    }

    /** True when the host can run {@code df}, which is how the report reads the disk. PowerShell has none. */
    private static boolean dfRuns() {
        try {
            Process p = new ProcessBuilder("df", "-P", ".").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The report path on every shell: it compares against the old baseline first, and only then moves the
     * baseline. The disk sample is fed in, so this does not need {@code df}.
     */
    @Test
    void reportComparesBeforeTheBaselineMoves() throws Exception {
        Path statePath = statePath();
        seedOldBaseline(statePath);
        JsonObject facts = new JsonObject();
        facts.add("system", sys(70.0, 70.0));
        ReportEngine.compareDiskJump(facts, config(statePath), statePath);
        StateManager.updateAfterReport(statePath, "w", facts, 24);
        JsonObject block = jumpBlock(statePath);
        assertTrue(block.get("active").getAsBoolean(), "the compare saw the old baseline");
        assertTrue(block.has(DiskJumpCheck.FROM_REPORT));
        assertTrue(block.get("message").getAsString().contains("Disk use rose"));
        JsonObject moved = StateManager.loadStateObject(statePath).getAsJsonObject("disk_baseline");
        assertEquals(70.0, moved.get("disk_use_pct").getAsDouble(), 0.001, "the baseline moved after the compare");
    }

    @Test
    void scanWaitsWhileTheReportHoldsTheDiskJumpLock() throws Exception {
        Path statePath = statePath();
        seedOldBaseline(statePath);
        java.util.concurrent.atomic.AtomicBoolean scanned = new java.util.concurrent.atomic.AtomicBoolean();
        Thread scanner = new Thread(() -> {
            try {
                scan(statePath, sys(70.0, 70.0), Instant.now());
                scanned.set(true);
            } catch (Exception ignored) {
                // the assertion below fails when the scan did not finish
            }
        });
        synchronized (DiskJumpCheck.LOCK) {
            scanner.start();
            scanner.join(300);
            assertFalse(scanned.get(), "a scan must wait while the report holds the lock");
        }
        scanner.join(10_000);
        assertTrue(scanned.get(), "the scan runs once the report lets go");
    }

    @Test
    void badSampledAtMeansStaleAndNeverThrows() throws Exception {
        Path statePath = statePath();
        JsonObject baseline = new JsonObject();
        baseline.addProperty("sampled_at", "not-a-number");
        baseline.addProperty("disk_use_pct", 0.0);
        JsonObject state = new JsonObject();
        state.add("disk_baseline", baseline);
        StateManager.writeStateObject(statePath, state);
        scan(statePath, sys(70.0, 70.0), Instant.now());
        assertFalse(jumpBlock(statePath).get("active").getAsBoolean(), "a damaged baseline is not compared");

        JsonObject objectValue = new JsonObject();
        objectValue.add("sampled_at", new JsonObject());
        objectValue.addProperty("disk_use_pct", 0.0);
        assertFalse(DiskJumpEvaluator.evaluate(sys(70.0, 70.0), objectValue, 5.0, 10.0, Instant.now())
                .get("active").getAsBoolean());
    }

    @Test
    void reportAloneRaisesTheJumpWithNoScan() throws Exception {
        assumeTrue(dfRuns(), "df not on PATH (PowerShell); reportComparesBeforeTheBaselineMoves covers the report path");
        Path statePath = statePath();
        seedOldBaseline(statePath);
        assertTrue(ReportEngine.run(config(statePath), outDir).success());
        JsonObject block = jumpBlock(statePath);
        assertTrue(block.get("active").getAsBoolean());
        assertTrue(block.get("message").getAsString().contains("Disk use rose"));
    }

    @Test
    void scanWithNoReportJumpStillWritesItsOwnResult() throws Exception {
        Path statePath = statePath();
        seedOldBaseline(statePath);
        JsonObject sample = new JsonObject();
        sample.addProperty("disk_use_pct", 50.0);
        sample.addProperty("disk_free_gb", 100.0);
        DiskJumpCheck.run(OpsStores.forServer(serverDir, statePath), statePath, sample, 5.0, 10.0, false, Instant.now());
        assertTrue(jumpBlock(statePath).get("active").getAsBoolean());
        sample.addProperty("disk_use_pct", 0.0);
        sample.addProperty("disk_free_gb", 1.0e9);
        DiskJumpCheck.run(OpsStores.forServer(serverDir, statePath), statePath, sample, 5.0, 10.0, false, Instant.now());
        assertFalse(jumpBlock(statePath).get("active").getAsBoolean(), "a scan's own jump clears on the next scan");
    }

    @Test
    void legacyBaselineWithoutSampledAtStillCompares() {
        JsonObject base = new JsonObject();
        base.addProperty("disk_use_pct", 40.0);
        JsonObject cur = new JsonObject();
        cur.addProperty("disk_use_pct", 60.0);
        JsonObject out = DiskJumpEvaluator.evaluate(cur, base, 5.0, 10.0, Instant.now());
        assertTrue(out.get("active").getAsBoolean());
    }

    @Test
    void exactlySevenDaysOldIsNotStaleButOneSecondMoreIs() {
        Instant now = Instant.parse("2026-11-02T12:00:00Z");
        JsonObject sys = new JsonObject();
        sys.addProperty("disk_use_pct", 40.0);
        JsonObject cur = new JsonObject();
        cur.addProperty("disk_use_pct", 60.0);
        JsonObject exact = DiskJumpEvaluator.baselineFromSystem(sys, now.minusSeconds(7L * 86400L));
        assertTrue(DiskJumpEvaluator.evaluate(cur, exact, 5.0, 10.0, now).get("active").getAsBoolean(),
                "exactly 7 days still compares (stale means strictly older than 7 days)");
        JsonObject older = DiskJumpEvaluator.baselineFromSystem(sys, now.minusSeconds(7L * 86400L + 1));
        assertFalse(DiskJumpEvaluator.evaluate(cur, older, 5.0, 10.0, now).get("active").getAsBoolean());
        assertEquals(7L * 86400L, DiskJumpEvaluator.STALE_BASELINE_SECONDS);
    }
}
