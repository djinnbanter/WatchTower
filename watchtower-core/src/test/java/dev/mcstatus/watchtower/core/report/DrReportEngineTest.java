package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.*;

class DrReportEngineTest {

    private static final DateTimeFormatter LOG_TS =
            DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS");

    @TempDir
    Path serverDir;

    @TempDir
    Path outDir;

    @Test
    void drModeProducesTaggedFactsAndBriefWithoutMutatingState() throws Exception {
        buildCrashLoopFixture(serverDir);

        Path statePath = serverDir.resolve("watchtower/" + WatchtowerFiles.STATE_FILENAME);
        Files.createDirectories(statePath.getParent());
        String stateBefore = "{\"last_run\":\"2026-06-16T10:00:00+01:00\",\"mod_count\":42}";
        Files.writeString(statePath, stateBefore, StandardCharsets.UTF_8);

        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(statePath.toAbsolutePath().toString())
                .reportMode("dr")
                .lookbackMinutes(30)
                .lookbackHours(0)
                .incremental(false)
                .javaRunning(false)
                .panelRunning(false)
                .loader("neoforge")
                .build();

        ReportEngine.ReportResult result = ReportEngine.run(config, outDir);

        assertTrue(result.success(), result.message());
        assertNotNull(result.factsPath());
        assertTrue(Files.isRegularFile(result.factsPath()));
        assertTrue(Files.isRegularFile(result.briefPath()));

        JsonObject facts = result.facts();
        assertNotNull(facts);
        JsonObject meta = facts.getAsJsonObject("meta");
        assertEquals("dr", meta.get("report_mode").getAsString());
        assertEquals(30, meta.get("lookback_minutes").getAsInt());

        JsonObject health = facts.getAsJsonObject("health");
        assertFalse(health.get("java_running").getAsBoolean());

        String brief = Files.readString(result.briefPath(), StandardCharsets.UTF_8);
        assertTrue(brief.contains("TL;DR"), "brief should contain TL;DR");
        assertTrue(brief.contains("pride") || brief.contains("Mod") || brief.contains("CRITICAL"),
                "brief should mention mod/crash signal");

        String stateAfter = Files.readString(statePath, StandardCharsets.UTF_8);
        assertEquals(stateBefore, stateAfter, "DR run must not mutate server state file");
    }

    /** R46 T4 (review M3): the report engine's status step puts the one block into the facts it writes. */
    @Test
    void factsCarryTheStatusBlockTheEngineStamped() throws Exception {
        buildCrashLoopFixture(serverDir);
        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .reportMode("dr").lookbackMinutes(30).lookbackHours(0).incremental(false)
                .javaRunning(false).panelRunning(false).loader("neoforge").build();

        ReportEngine.ReportResult result = ReportEngine.run(config, outDir);

        assertTrue(result.success(), result.message());
        JsonObject block = result.facts().getAsJsonObject("status");
        assertNotNull(block, "facts must carry a status block");
        for (String key : new String[] {"status", "grade", "grade_word", "reasons", "open_issue_count",
                "unreviewed_crashes", "computed_at"}) {
            assertTrue(block.has(key), "status block lacks " + key + ": " + block);
        }
        assertTrue(block.get("computed_at").getAsString().length() > 10, block.toString());
        JsonObject written = com.google.gson.JsonParser.parseString(
                Files.readString(result.factsPath(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(block, written.getAsJsonObject("status"), "the file on disk holds the same block");
    }

    @Test
    void aBrokenFindingsStepStillWritesFactsAndBrief() throws Exception {
        buildCrashLoopFixture(serverDir);
        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .reportMode("dr").lookbackMinutes(30).lookbackHours(0).incremental(false)
                .javaRunning(false).panelRunning(false).loader("neoforge").build();
        dev.mcstatus.watchtower.core.analyze.ReportPipeline broken = new dev.mcstatus.watchtower.core.analyze.ReportPipeline(
                new dev.mcstatus.watchtower.core.findings.Findings(
                        new dev.mcstatus.watchtower.core.rulebook.RulebookService(
                                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook()), System::nanoTime),
                in -> {
                    throw new IllegalStateException("supply broke");
                });

        ReportEngine.ReportResult result = ReportEngine.run(config, outDir, ReportProgress.NOOP,
                dev.mcstatus.watchtower.core.rulebook.LimitResolver.bookOnly(
                        dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook()), broken);

        assertTrue(result.success(), result.message());
        assertTrue(Files.isRegularFile(result.factsPath()));
        assertTrue(Files.isRegularFile(result.briefPath()));
        assertEquals(dev.mcstatus.watchtower.core.analyze.FindingsState.FAILED, result.findingsState());
        assertEquals("IllegalStateException: supply broke", result.findingsError());
    }

    @Test
    void lookbackMinutesOverridesHoursForWindow() {
        ReportConfig minutesConfig = ReportConfig.builder()
                .lookbackMinutes(30)
                .lookbackHours(24)
                .build();
        ReportConfig hoursConfig = ReportConfig.builder()
                .lookbackHours(24)
                .build();

        double minutesEpoch = minutesConfig.windowStartEpoch();
        double hoursEpoch = hoursConfig.windowStartEpoch();

        assertTrue(minutesEpoch > hoursEpoch,
                "30-minute window should start more recently than 24-hour window");
    }

    @Test
    void drModeHonorsExplicitWindowStartOverLookbackMinutes() throws Exception {
        buildCrashLoopFixture(serverDir);

        Path statePath = serverDir.resolve("watchtower/" + WatchtowerFiles.STATE_FILENAME);
        Files.createDirectories(statePath.getParent());
        Files.writeString(statePath, "{}", StandardCharsets.UTF_8);

        String explicitStart = ZonedDateTime.now()
                .minusHours(2)
                .withNano(0)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(statePath.toAbsolutePath().toString())
                .reportMode("dr")
                .lookbackMinutes(30)
                .lookbackHours(0)
                .windowStart(explicitStart)
                .incremental(false)
                .javaRunning(false)
                .panelRunning(false)
                .loader("neoforge")
                .build();

        ReportEngine.ReportResult result = ReportEngine.run(config, outDir);
        assertTrue(result.success(), result.message());

        JsonObject meta = result.facts().getAsJsonObject("meta");
        String windowStart = meta.get("window_start").getAsString();
        assertNotNull(windowStart);

        java.time.Instant expected = ZonedDateTime.parse(explicitStart).toInstant();
        java.time.Instant actual = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(windowStart);
        assertNotNull(actual, "window_start should parse: " + windowStart);
        long deltaSec = Math.abs(actual.getEpochSecond() - expected.getEpochSecond());
        assertTrue(deltaSec <= 120,
                "DR must honor WINDOW_START (~2h ago), not lookbackMinutes=30; got " + windowStart);

        java.time.Instant lookbackOnly = java.time.Instant.now().minusSeconds(30 * 60L);
        long vsLookback = Math.abs(actual.getEpochSecond() - lookbackOnly.getEpochSecond());
        assertTrue(vsLookback > 30 * 60L,
                "window_start must not collapse to now-30m lookback; got " + windowStart);
    }

    @Test
    void windowStartEpochPrefersExplicitWindowStartOverLookback() {
        String explicit = ZonedDateTime.now().minusHours(3).withNano(0)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        ReportConfig config = ReportConfig.builder()
                .windowStart(explicit)
                .lookbackMinutes(15)
                .lookbackHours(24)
                .build();
        double epoch = config.windowStartEpoch();
        double expected = ZonedDateTime.parse(explicit).toInstant().getEpochSecond();
        assertEquals(expected, epoch, 2.0);
    }

    private static void buildCrashLoopFixture(Path serverDir) throws Exception {
        Path logsDir = serverDir.resolve("logs");
        Path crashDir = serverDir.resolve("crash-reports");
        Files.createDirectories(logsDir);
        Files.createDirectories(crashDir);

        String now = ZonedDateTime.now().format(LOG_TS);
        String log = """
                [%s] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: NeoForge 21.1.0 loading
                [%s] [main/INFO] [net.minecraft.server.Main/]: Starting minecraft server version 1.21.1
                [%s] [modloading-worker-0/INFO] [pride/]: Initializing pride mod
                [%s] [main/ERROR] [net.neoforged.fml.ModLoader/]: File provided by mod pride does not exist!
                [%s] [main/ERROR] [net.neoforged.fml.ModLoader/]: Mod loading has failed
                [%s] [main/FATAL] [net.neoforged.fml.ModLoader/]: Mod (pride) failed to load correctly
                net.neoforged.fml.ModLoadingException: Mod pride has failed to load correctly
                [%s] [main/ERROR] [net.minecraft.server.Main/]: Failed to start the minecraft server
                """.formatted(now, now, now, now, now, now, now);
        Files.writeString(logsDir.resolve("latest.log"), log, StandardCharsets.UTF_8);

        String crash = """
                ---- Minecraft Crash Report ----
                // I just want to play!

                Time: %s
                Description: Mod loading error has occurred

                java.lang.RuntimeException: Mod loading has failed
                Caused by: net.neoforged.fml.ModLoadingException: Mod File pride failed to load

                Failure message: File provided by mod pride does not exist!

                Mod File: pride-1.0.0.jar
                \tMod ID: pride
                \tMod Version: 1.0.0
                """.formatted(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        Files.writeString(crashDir.resolve("crash-test-server.txt"), crash, StandardCharsets.UTF_8);
    }
}
