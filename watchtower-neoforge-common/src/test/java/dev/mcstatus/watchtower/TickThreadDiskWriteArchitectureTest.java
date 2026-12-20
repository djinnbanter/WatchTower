package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Source guards: the server tick thread must never serialize or write Watchtower state itself.
 * See docs/superpowers/plans/2026-08-30-server-thread-overhead-and-self-cost.md.
 */
class TickThreadDiskWriteArchitectureTest {

    private static String read(String relative) throws Exception {
        Path src = Path.of(relative);
        assertTrue(Files.isRegularFile(src), "source present: " + relative);
        return Files.readString(src, StandardCharsets.UTF_8);
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        assertTrue(start >= 0, "marker not found: " + from);
        int end = text.indexOf(to, start + from.length());
        return end < 0 ? text.substring(start) : text.substring(start, end);
    }

    @Test
    void periodicSampleHandsWritesToTheDiskWriter() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java");
        String body = between(text, "private void sample(ServerContext server)", "private void sampleBlocking");

        assertTrue(body.contains("WatchtowerDiskWriter.submit"),
                "60s sample must queue its writes on the disk writer");
        assertFalse(body.contains("SnapshotWriter.write(server, sample);\n            StateSampler"),
                "60s sample must not write inline on the tick thread");
    }

    @Test
    void sampleNowDrainsTheDiskWriterBeforeTheSynchronousPath() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/WatchtowerScheduler.java");
        assertTrue(text.contains("private void sampleBlocking(ServerContext server)"),
                "a synchronous path must remain for boot/stop");
        String body = between(text, "public void sampleNow(ServerContext server)", "\n    private ReportSchedule");
        // R49 T4a (D4): named rewrite. sampleNow drains with flush(Duration), which keeps the writer; stop() now
        // means stop. Same order assertion.
        assertTrue(body.contains("WatchtowerDiskWriter.flush("),
                "sampleNow must drain queued snapshot writes before the synchronous path");
        assertFalse(body.contains("WatchtowerDiskWriter.stop()"), "sampleNow must not stop the writer");
        assertTrue(body.contains("sampleBlocking(server)"),
                "sampleNow must use the synchronous path so files exist at boot and stop");
        int stopIdx = body.indexOf("WatchtowerDiskWriter.flush(");
        int blockIdx = body.indexOf("sampleBlocking(server)");
        assertTrue(stopIdx >= 0 && blockIdx > stopIdx, "the flush must precede sampleBlocking");
    }

    @Test
    void bootstrapStopDrainsDiskWriterBeforeFinalSample() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java");
        String body = between(text, "public static void onServerStopping", "TickMetrics.setPhase");
        int hostStopIdx = body.indexOf("LiveHostSampler.stop()");
        int stopIdx = body.indexOf("WatchtowerDiskWriter.stop()");
        int sampleIdx = body.indexOf("SCHEDULER.sampleNow(ctx)");
        int unbindIdx = body.indexOf("LiveMetricsService.get().unbindServer()");
        assertTrue(hostStopIdx >= 0, "host sampler must stop before the disk writer on shutdown");
        assertTrue(stopIdx > hostStopIdx, "disk writer stop must follow host sampler stop");
        assertTrue(stopIdx >= 0, "stop must drain the disk writer on shutdown");
        assertTrue(sampleIdx > stopIdx, "final sample must run after the writer is drained");
        assertTrue(unbindIdx > sampleIdx, "unbind must run after the final sample");
    }

    @Test
    void buildFastSnapshotReadsCachedHostCpu() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        String body = between(text, "private JsonObject buildFastSnapshot", "static long floorMinuteEpoch");
        assertFalse(body.contains("HostCpuProbe.sample"),
                "buildFastSnapshot must not read /proc or cgroup on the tick thread");
        assertTrue(body.contains("LiveHostSampler.cpu()"),
                "buildFastSnapshot must read the cached host CPU reading");
    }

    @Test
    void stateSamplerReadsCachedHostCpu() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/StateSampler.java");
        String body = between(text, "public static void recordSample", "private static JsonObject loadState");
        assertFalse(body.contains("HostCpuProbe.sample"),
                "state trend samples must not sample host CPU on the disk writer's tick path");
        assertTrue(body.contains("LiveHostSampler.cpu()"),
                "state trend samples must read the cached host CPU reading");
    }

    @Test
    void liveSnapshotUsesCachedSystemBasicsInsteadOfForkingDf() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        String body = between(text, "private JsonObject buildFastSnapshot", "static long floorMinuteEpoch");
        assertFalse(body.contains("HostMetricsCollector.collectSystemBasics"),
                "buildFastSnapshot runs every live tick and must not fork df / read /proc inline");
        assertTrue(body.contains("environment.systemBasics()"),
                "buildFastSnapshot must read the cached host basics");
    }

    @Test
    void modIconRouteReadsTheMetadataCacheNotTheModsFolder() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/http/routes/ModRoutes.java");
        assertTrue(text.contains("\"/api/mods/icon\""),
                "icon route must be registered");
        String body = between(text, "private static void handleModIcon(Request req)", "\n    private static void ");
        assertTrue(body.contains("ModJarMetadataCache.get().entries()"),
                "icon route must use the off-thread metadata cache");
        assertFalse(body.contains("readFromModsDir"), "icon route must not walk mods/");
        assertFalse(body.contains("listModsFromDir"), "icon route must not walk mods/");
    }

    /**
     * Everything the tick runs to refresh the slow readings: the service method and the two live classes it calls
     * (R65 task 19 moved the bodies into them, so each is read whole).
     */
    private static String slowPath() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        String body = between(text, "private void refreshSlowMetrics(ServerContext server, long now)",
                "private JsonObject buildFastSnapshot");
        assertTrue(body.contains("census.refresh(server, now)") && body.contains("environment.refresh("),
                "refreshSlowMetrics must hand off to the live classes this test reads");
        return body + read("src/main/java/dev/mcstatus/watchtower/live/LiveCensus.java")
                + read("src/main/java/dev/mcstatus/watchtower/live/LiveEnvironmentScans.java");
    }

    @Test
    void refreshSlowMetricsDoesNotSampleHostIoOnTheTick() throws Exception {
        String body = slowPath();
        assertFalse(body.contains("readProcNetDev"),
                "refreshSlowMetrics must not read /proc/net/dev");
        assertFalse(body.contains("readServerDiskIo"),
                "refreshSlowMetrics must not read disk counters");
        assertFalse(body.contains("perCoreCpuSampler.sample"),
                "refreshSlowMetrics must not sample per-core CPU");
        assertFalse(body.contains("javaProcessInfo"),
                "refreshSlowMetrics must not run javaProcessInfo");
        assertFalse(body.contains("probeWriteLatency"),
                "refreshSlowMetrics must not fsync");
        assertFalse(body.contains("appendIoMetrics"),
                "refreshSlowMetrics must not append I/O chart points");
    }

    @Test
    void refreshSlowMetricsDoesNotTailPregenOnTheTick() throws Exception {
        String body = slowPath();
        assertFalse(body.contains("pregenTailer.tail"),
                "refreshSlowMetrics must not tail the pregen log on the tick thread");
    }

    @Test
    void modCountReadsTheMetadataCacheNotTheModsFolder() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerSampler.java");
        String body = between(text, "private static int countMods(MinecraftServer server)",
                "public static WatchtowerSample.Sample currentSample()");
        assertFalse(body.contains("Files.list"),
                "countMods runs inside the minute collect and must not list mods/ on the tick");
        assertFalse(body.contains("newDirectoryStream"),
                "countMods runs inside the minute collect and must not list mods/ on the tick");
        assertTrue(body.contains("topLevelJarCount()"),
                "countMods must read the count the off-thread metadata cache published");
        assertTrue(body.contains("jarCountKnown()"),
                "countMods must say when the folder has not been counted yet instead of reporting 0 mods");
    }

    @Test
    void lagDetectorNeverLoadsItsConfigOnTheTick() throws Exception {
        String detector = read("src/main/java/dev/mcstatus/watchtower/LagSpikeDetector.java");
        String accessor = between(detector, "static ReportConfig config(ServerContext server)",
                "static void refreshConfig(ServerContext server)");
        assertFalse(accessor.contains("forServer"),
                "the tick's config accessor reads watchtower.conf and can probe the host panel; it must only read the cached field");
        String tick = between(detector, "public static void onLiveSample", "private static void maybeCapture");
        assertFalse(tick.contains("forServer"), "onLiveSample must not load config");
        assertFalse(tick.contains("refreshConfig"), "onLiveSample must not load config");

        String sampler = read("src/main/java/dev/mcstatus/watchtower/LiveHostSampler.java");
        String loop = between(sampler, "private static void runLoop()", "private static void samplePregen");
        assertTrue(loop.contains("LagSpikeDetector.refreshConfigIfStale("),
                "watchtower-live-host keeps the lag config fresh");
    }

    @Test
    void onlyTheHostSamplerSamplesHostCpu() throws Exception {
        java.util.List<String> callers = new java.util.ArrayList<>();
        int scanned = 0;
        for (String root : java.util.List.of("src/main/java", "../watchtower-core/src/main/java",
                "../mods/neoforge-1.21/src/main/java", "../watchtower-cli/src/main/java")) {
            Path dir = Path.of(root);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    String name = file.getFileName().toString();
                    if (name.equals("HostCpuProbe.java") || name.equals("LiveHostSampler.java")) {
                        continue;
                    }
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    scanned++;
                    if (text.contains("HostCpuProbe.sample(") || text.contains("HostCpuProbe.readHostCpuPct(")) {
                        callers.add(name);
                    }
                }
            }
        }
        assertTrue(scanned > 200, "the scan must have found the source trees, not skipped them: " + scanned);
        assertTrue(callers.isEmpty(),
                "a second caller races the CPU deltas and the number lies; read LiveHostSampler.cpu(): " + callers);
    }

    @Test
    void flushRequestsClearTheirFlagWhenTheWriterRefuses() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        String live = between(text, "private void requestLiveHistoryFlush(Path path)", "public void unbindServer()");
        assertTrue(live.contains("if (!WatchtowerDiskWriter.submit("),
                "a refused submit must not leave the chart flush marked as queued for the session");
        assertTrue(live.contains("WatchtowerDiskWriter.generation()") && rollup(text).contains("WatchtowerDiskWriter.generation()"),
                "a flush dropped by a writer stop must not leave its flag set until restart");
        String rollup = between(text, "private void requestRollupFlush()", "private void maybeRecordStickyLagEpisodes()");
        assertTrue(rollup.contains("if (!WatchtowerDiskWriter.submit("),
                "a refused submit must not leave the rollup flush marked as queued for the session");
    }

    private static String rollup(String text) {
        return between(text, "private void requestRollupFlush()", "private void maybeRecordStickyLagEpisodes()");
    }

    @Test
    void minuteSnapshotKeepsTheThreeVanillaRows() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerSampler.java");
        String body = between(text, "private static List<WatchtowerSample.DimensionSample> dimensionsFromCensus(",
                "public static WatchtowerSample.Sample collectLight(MinecraftServer server)");
        assertTrue(body.contains("DEFAULT_DIMENSIONS.contains("),
                "snapshot.json rows and totals stay the three vanilla dimensions whichever scan ran last");
    }

    @Test
    void minuteModSampleDoesNotTouchTheDisk() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerSampler.java");
        String body = between(text, "private static List<WatchtowerSample.ModSample> sampleMods(Path serverDir)",
                "private static String owningFilePath");
        assertFalse(body.contains("Files."),
                "sampleMods runs on the tick every minute and must not stat a file per mod");
        assertTrue(body.contains("ModNesting.isTopLevelModsFile("));
    }

    @Test
    void hostSamplerLoopSurvivesAnErrorAndASecondStart() throws Exception {
        String sampler = read("src/main/java/dev/mcstatus/watchtower/LiveHostSampler.java");
        String loop = between(sampler, "private static void runLoop()", "private static void samplePregen");
        assertTrue(loop.contains("catch (Throwable"),
                "one bad sample must not end the thread and freeze every host reading");
        assertTrue(loop.contains("Thread.currentThread() == worker"),
                "a loop left over from an earlier start must stop instead of sampling CPU twice");
    }

    @Test
    void pinCommandCopiesOnTheServerThreadAndWritesOnTheDiskWriter() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java");
        String body = between(text, "private static int executePin(", "private static String resolvePublicHost");
        int copy = body.indexOf("captureIncidentInputs(");
        int submit = body.indexOf("WatchtowerDiskWriter.submit(");
        int write = body.indexOf("OpsScanService.writeIncident(");
        assertTrue(copy >= 0 && submit > copy && write > submit,
                "/watchtower pin must not tail the log or write the incident on the server thread");
        assertTrue(body.contains("server.execute("), "the reply goes back through the server thread");
    }

    @Test
    void hostSamplerKeepsTheConfiguredCpuWindowAndTheJarCountFresh() throws Exception {
        String sampler = read("src/main/java/dev/mcstatus/watchtower/LiveHostSampler.java");
        String loop = between(sampler, "private static void runLoop()", "private static int cpuSampleIntervalSec()");
        assertTrue(loop.contains("cpuSampleIntervalSec()") && loop.contains("checkModsFolder(now)"),
                "the loop must use the CPU window and run the mods folder check");
        String window = between(sampler, "private static int cpuSampleIntervalSec()", "private static void checkModsFolder");
        assertTrue(window.contains("liveSampleIntervalSeconds()"),
                "host CPU is measured over the live sample interval, as it was on the tick");
        String check = between(sampler, "private static void checkModsFolder(long now)", "private static void logLoopFailure");
        assertTrue(check.contains("ModJarMetadataCacheScheduler.checkFingerprint("),
                "the jar count must refresh even when the ops log scan is switched off");

        String boot = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java");
        String stop = between(boot, "public static void onServerStopping", "TickMetrics.setPhase");
        assertTrue(stop.indexOf("LiveHostSampler.stop()") >= 0
                        && stop.indexOf("LiveHostSampler.stop()") < stop.indexOf("ModJarMetadataCacheScheduler.stop()"),
                "the host sampler stops first so it cannot start a jar rebuild during shutdown");
    }

    @Test
    void aFailedCensusDoesNotStampTheScanTime() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/live/LiveCensus.java");
        String body = between(text, "if (censusDue) {", "Live world census failed");
        int walk = body.indexOf("server.collectWorldCensus()");
        int stamp = body.indexOf("lastEntityScanEpoch = now");
        assertTrue(walk >= 0 && stamp > walk,
                "a census that throws must not make the previous scan look fresh");
    }

    @Test
    void bindPassesTheProbeSwitchToTheHostSampler() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        String bind = between(text, "public void bindServer(ServerContext server)", "private void loadRollupConfig");
        assertTrue(bind.contains("LiveHostSampler.start(server, handle.metrics(), diskIoProbeEnabled)"),
                "DISK_IO_PROBE_ENABLED must still switch the fsync probe off");
    }

    @Test
    void jarCountIsPublishedBeforeTheSlowUnzip() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/ModJarMetadataCacheScheduler.java");
        String body = between(text, "private static void runRebuild(ServerContext server, String reason)",
                "public static boolean isRunning()");
        int count = body.indexOf("publishJarCount(");
        int unzip = body.indexOf("readFromModsDir(");
        assertTrue(count >= 0 && unzip > count,
                "the jar count must not wait for, or fail with, the jar metadata read");
    }

    @Test
    void closingARollupMinuteNeverWritesOrReadsTheRollupFileInline() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        // recordTick -> recordRollupSample -> LiveRollups.flushOpenMinute all run on the server tick thread.
        String tickPath = between(text, "public void recordTick(ServerContext server)", "private void requestRollupFlush()");
        // The old tokens rollupWriter.flushToDisk() and loadRowsFromFile are gone from the code (the writer lives
        // behind the MetricsStore), so these are the names that exist now: the store's flush and rollup readers.
        for (String token : new String[] {".flushToDisk(", "new PerformanceRollupWriter(", "rollupsForHours(",
                "rollupSummary(", "MetricsStores.rollupsAt("}) {
            assertFalse(tickPath.contains(token), "the tick path must not write or re-read performance-rollups.json: " + token);
        }
        for (String token : new String[] {"OpsCacheWriter.", "OpsCacheSave.", "DiskWriters.", "IssueWriters.",
                "LagWriters.", "ModWriters.", "ReviewWriters.", "ScanWriters.", "BackupWriters.", "ReconcileWriters."}) {
            assertFalse(tickPath.contains(token), "the tick path must not write ops-cache: " + token);
        }
        // The minute is closed in LiveRollups now. It gets the same forbidden-token check, and its only way to a
        // write is the callback the service builds it with.
        String rollups = read("src/main/java/dev/mcstatus/watchtower/live/LiveRollups.java");
        for (String token : new String[] {".flushToDisk(", "new PerformanceRollupWriter(", "rollupsForHours(",
                "rollupSummary(", "MetricsStores.rollupsAt(", "OpsCacheWriter.", "OpsCacheSave.", "Writers."}) {
            assertFalse(rollups.contains(token), "LiveRollups must not write or re-read the rollup file or ops-cache: " + token);
        }
        assertTrue(rollups.contains("requestFlush.run()"),
                "closing a minute must hand the periodic write to the disk writer");
        assertTrue(text.contains("new LiveRollups(sink, this::requestRollupFlush)"),
                "the service must build the rollups with the disk-writer hand-off");

        String handoff = between(text, "private void requestRollupFlush()", "private void maybeRecordStickyLagEpisodes()");
        assertTrue(handoff.contains("WatchtowerDiskWriter.submit"),
                "the rollup flush must run on watchtower-disk-writer");
    }

    @Test
    void urlCommandNeverLooksUpTheLocalHostOnTheServerThread() throws Exception {
        String text = read("../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java");
        assertFalse(text.contains("getLocalHost"), "the name lookup can block on DNS; PublicHostResolver runs it on a job");
        assertFalse(text.contains("System.getenv"), "the host name comes from PublicHostResolver");
    }

    @Test
    void discoveryFinishOnTheServerThreadWritesNoFiles() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/InitialDiscoveryRunner.java");
        String body = between(text, "state.handOff(JOB, () -> {", "// Refused (no server");
        for (String call : new String[] {"writeAfterSuccessfulReport", "reconcileFromFacts", "prune(", "persistStatus("}) {
            assertFalse(body.contains(call), "finishOnServerThread must not call " + call);
        }
    }

    @Test
    void pinRouteDoesNotReadLiveValuesOnTheHandlerThread() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/http/routes/IncidentRoutes.java");
        assertFalse(text.contains("buildManualIncident(server, note, \"manual\")"),
                "the pin route must capture players and MSPT on the server thread, not call the 3-argument build");
    }

    @Test
    void backupVerifySchedulerDoesNotHoldThePathLockAroundABatch() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/BackupVerifyScheduler.java");
        assertFalse(text.contains("WatchtowerPathLocks.lockFor"),
                "the state batch takes its own lock, so the scheduler must not hold the path lock around it");
    }

    @Test
    void rulebookSwitchWritesThroughTheStateBatch() throws Exception {
        String text = read("src/main/java/dev/mcstatus/watchtower/RulebookRoutes.java");
        String write = between(text, "private static boolean write(Context ctx", "private static void rebuild");
        assertTrue(write.contains("StateManager.batch("), "the switch write is one batch");
        assertFalse(write.contains("ctx.state().write("), "no whole-document write outside the batch");
    }
}
