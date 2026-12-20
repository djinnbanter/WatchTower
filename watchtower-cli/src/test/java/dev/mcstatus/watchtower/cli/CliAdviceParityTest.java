package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.ConfigLaunchAdvisor;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code dr} runs the same {@code ReportEngine} the mod runs. This pins the advice it writes to the verdicts the core
 * advisors give for the same input, so a change to one advisor path cannot leave the CLI behind.
 *
 * <p>Covered, through {@code DrCliMain.run} on a seeded server folder and then through the core advisor:
 * config audit ({@code advice.properties.audit.*}, the view-distance and similar rows) on the two
 * {@code config-audit} fixtures, and disk projection ({@code advice.disk.*}) on the three {@code performance-insights}
 * rollup fixtures.
 *
 * <p>Not covered, and why:
 * <ul>
 *   <li>GC ({@code advice.gc.*}): the report samples the running JVM ({@code JvmHealthCollector.sampleReport}), and no
 *       input reaches it from a server folder, so a fixture cannot be fed through the CLI. The test only pins that the
 *       CLI facts carry a {@code jvm_health} with a known verdict. Fixture verdicts are pinned by core
 *       {@code GcAdvisorTest} and {@code RulebookGoldenTest}.</li>
 *   <li>RAM sizing ({@code advice.ram.*}): {@code RamSizingAdvisor} runs only in {@code PerformanceDashboardBuilder}
 *       (live heap rollups), never in the report. The test fails if a CLI source starts to reach it.</li>
 *   <li>{@code advice.properties.settings.*} ({@code ServerPropertiesAdvisor}): runs only when a Spark profile is
 *       attached ({@code SparkRecommendationBuilder}); a CLI report on a server folder has no profile to attach to.</li>
 * </ul>
 */
class CliAdviceParityTest {

    @TempDir
    Path work;

    @Test
    void sameAdviceIdsAsMod() throws Exception {
        int compared = 0;

        for (String name : List.of("server-properties-default.properties", "server-properties-hot.properties")) {
            Path server = Files.createDirectories(work.resolve("cfg-" + name));
            Files.copy(repoPath("samples/fixtures/config-audit/" + name), server.resolve("server.properties"));
            JsonObject facts = runDr(server);
            JsonObject optional = facts.getAsJsonObject("optional");
            JsonObject cli = optional.getAsJsonObject("config_launch_audit");
            assertNotNull(cli, name + ": CLI facts carry no config_launch_audit");
            JsonObject jvm = optional.has("jvm_health") && optional.get("jvm_health").isJsonObject()
                    ? optional.getAsJsonObject("jvm_health") : null;
            JsonObject core = ConfigLaunchAdvisor.build(ServerPropertiesReader.read(server), jvm);
            assertEquals(configVerdicts(core), configVerdicts(cli), name);
            assertFalse(configVerdicts(cli).isEmpty(), name + ": no property rows were compared");
            compared += configVerdicts(cli).size();
        }

        for (String name : DISK_FIXTURES) {
            compared += compareDisk(name, shiftedRows(repoPath("samples/fixtures/performance-insights/" + name + ".json")));
        }
        compared += compareDisk("synthetic-jump", syntheticJumpRows());
        assertTrue(compared >= 9, "expected rows compared, got " + compared);
    }

    /**
     * D18 (R13): the restart verdict and its reason ids, the {@code mod_recommendations} ids and the Spark finding and
     * recommendation ids that {@code dr} writes equal the ones the report engine gives for the same server folder when
     * it runs the way the mod runs it (no {@code REPORT_MODE=dr}, same limits and rulebook). Each branch is named in the
     * assertion message. Not covered: restart hygiene is Overview-only and the DR carries no restart advice, so there
     * is no CLI side to compare for hygiene.
     */
    @Test
    void sameRestartModAndSparkIdsAsMod() throws Exception {
        int compared = 0;

        // restart + mod advice: one crash report naming a mod, fresh mtime, so a restart reason and a mod row both exist
        Path crashServer = Files.createDirectories(work.resolve("crash-case"));
        Path crashDir = Files.createDirectories(crashServer.resolve("crash-reports"));
        Path crashFile = crashDir.resolve("create-npe.txt");
        Files.copy(repoPath("samples/fixtures/crash-intelligence/create-npe.txt"), crashFile);
        Files.setLastModifiedTime(crashFile, FileTime.from(Instant.now()));
        writeShiftedLog(repoPath("samples/fixtures/crash-intelligence/fml-multiblock.log"),
                Files.createDirectories(crashServer.resolve("logs")).resolve("latest.log"));
        JsonObject cli = runDr(crashServer);
        JsonObject mod = runAsMod(crashServer);
        TreeSet<String> cliRestart = restartIds(cli);
        assertFalse(cliRestart.isEmpty(), "restart [crash case]: the CLI facts carry no safe_restart reasons");
        assertEquals(restartIds(mod), cliRestart, "restart [crash case]");
        compared += cliRestart.size();
        TreeSet<String> cliMods = modRecIds(cli);
        assertFalse(cliMods.isEmpty(), "mod advice [crash case]: the CLI facts carry no mod_recommendations");
        assertEquals(modRecIds(mod), cliMods, "mod advice [crash case]");
        compared += cliMods.size();

        // Spark: a recorded profile dropped in watchtower/spark-upload
        Path sparkServer = Files.createDirectories(work.resolve("spark-case"));
        Path upload = Files.createDirectories(sparkServer.resolve("watchtower/spark-upload"));
        Path profile = upload.resolve("homestead-staging.sparkprofile");
        Files.copy(repoPath("samples/fixtures/spark/homestead-staging_profile-2026-07-13_07.25.40.sparkprofile"), profile);
        Files.setLastModifiedTime(profile, FileTime.from(Instant.now()));
        JsonObject cliSpark = runDr(sparkServer);
        JsonObject modSpark = runAsMod(sparkServer);
        TreeSet<String> cliFindings = sparkIds(cliSpark, "key_findings");
        assertFalse(cliFindings.isEmpty(), "spark findings [spark case]: the CLI facts carry no spark_profile findings");
        assertEquals(sparkIds(modSpark, "key_findings"), cliFindings, "spark findings [spark case]");
        TreeSet<String> cliRecs = sparkIds(cliSpark, "recommendations");
        assertFalse(cliRecs.isEmpty(), "spark recommendations [spark case]: the CLI facts carry none");
        assertEquals(sparkIds(modSpark, "recommendations"), cliRecs, "spark recommendations [spark case]");
        compared += cliFindings.size() + cliRecs.size();

        assertTrue(compared >= 5, "expected ids compared, got " + compared);
    }

    private static final java.util.regex.Pattern STAMP = java.util.regex.Pattern.compile("^\\[(\\d{2}\\w{3}\\d{4} \\d{2}:\\d{2}:\\d{2})");
    private static final java.time.format.DateTimeFormatter STAMP_FORMAT =
            java.time.format.DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss", java.util.Locale.ENGLISH);

    /** Copies a recorded log with every stamp moved so the last line is five minutes old (the report reads the last day). */
    private static void writeShiftedLog(Path from, Path to) throws Exception {
        List<String> lines = Files.readAllLines(from, StandardCharsets.UTF_8);
        java.time.LocalDateTime last = null;
        for (String line : lines) {
            java.util.regex.Matcher m = STAMP.matcher(line);
            if (m.find()) {
                last = java.time.LocalDateTime.parse(m.group(1), STAMP_FORMAT);
            }
        }
        long shift = last == null ? 0 : Duration.between(last, java.time.LocalDateTime.now().minusMinutes(5)).getSeconds();
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            java.util.regex.Matcher m = STAMP.matcher(line);
            if (m.find()) {
                String moved = java.time.LocalDateTime.parse(m.group(1), STAMP_FORMAT).plusSeconds(shift).format(STAMP_FORMAT);
                line = "[" + moved + line.substring(m.end());
            }
            out.add(line);
        }
        Files.write(to, out, StandardCharsets.UTF_8);
    }

    /** The report engine configured the way a mod report is: not a disaster-recovery run, the built-in rulebook. */
    private JsonObject runAsMod(Path server) throws Exception {
        Map<String, String> map = new HashMap<>();
        map.put("SERVER_DIR", server.toAbsolutePath().toString());
        map.put("STATE_FILE", work.resolve("mod-state-" + server.getFileName() + ".json").toAbsolutePath().toString());
        map.put("LOOKBACK_MINUTES", "1440");
        map.put("INCREMENTAL", "false");
        map.put("JAVA_RUNNING", "false");
        map.put("PANEL_RUNNING", "false");
        map.put("LOADER", "neoforge");
        Path reportDir = Files.createDirectories(work.resolve("mod-report-" + server.getFileName()));
        ReportEngine.ReportResult result = ReportEngine.run(ReportConfig.fromMap(map), reportDir, ReportProgress.NOOP,
                LimitResolver.bookOnly(RulebookService.builtinBook()), ReportEngine.builtinPipeline());
        assertTrue(result.success(), String.valueOf(result.message()));
        return result.facts();
    }

    private static TreeSet<String> restartIds(JsonObject facts) {
        TreeSet<String> out = new TreeSet<>();
        JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();
        if (!optional.has("safe_restart") || !optional.get("safe_restart").isJsonObject()) {
            return out;
        }
        JsonObject restart = optional.getAsJsonObject("safe_restart");
        out.add("verdict=" + restart.get("verdict").getAsString());
        if (restart.has("reasons")) {
            for (JsonElement e : restart.getAsJsonArray("reasons")) {
                out.add(e.getAsJsonObject().get("id").getAsString());
            }
        }
        return out;
    }

    private static TreeSet<String> modRecIds(JsonObject facts) {
        TreeSet<String> out = new TreeSet<>();
        JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();
        if (optional.has("mod_recommendations")) {
            for (JsonElement e : optional.getAsJsonArray("mod_recommendations")) {
                JsonObject r = e.getAsJsonObject();
                String id = r.has("id") ? r.get("id").getAsString() : "";
                out.add(r.get("mod_id").getAsString() + "|" + r.get("category").getAsString() + "|" + id);
            }
        }
        return out;
    }

    private static TreeSet<String> sparkIds(JsonObject facts, String array) {
        TreeSet<String> out = new TreeSet<>();
        JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();
        if (optional.has("spark_profile") && optional.getAsJsonObject("spark_profile").has(array)) {
            for (JsonElement e : optional.getAsJsonObject("spark_profile").getAsJsonArray(array)) {
                JsonObject r = e.getAsJsonObject();
                out.add(r.has("id") ? r.get("id").getAsString() : r.get("title").getAsString());
            }
        }
        return out;
    }

    private static final List<String> DISK_FIXTURES = List.of("l1-disk-fill-creeping", "l1-sticky-lag", "l1-week-normal");

    /** The numbers the CLI report path uses, read from the same {@code ReportConfig} defaults it builds on. */
    private static final ReportConfig DEFAULTS = ReportConfig.fromMap(Map.of());

    /**
     * Runs the CLI on a server folder holding these rollup rows, then the core analyzer with the inputs the CLI fed it:
     * the same lookback, span, outlier limit and {@code optional.storage}, and the free and used space the CLI facts
     * report. Returns 1 for the one comparison made.
     *
     * <p>Free and used space come from {@code df -P} and no input reaches them, so the branch depends on the host. The
     * assertion messages name it: {@code with-free-space} or {@code rows-only} (no {@code df}, both sides get null).
     * {@link #rowsOnlyDiskVerdictsArePinned} covers the rows-only path with fixed expectations.
     */
    private int compareDisk(String name, List<JsonObject> rows) throws Exception {
        Path server = Files.createDirectories(work.resolve("disk-" + name));
        Path rollups = WatchtowerFiles.performanceRollups(server);
        MetricsStores.bind(rollups, new FixedRollups(rows));
        JsonObject facts;
        try {
            facts = runDr(server);
        } finally {
            MetricsStores.unbind(rollups);
        }
        JsonObject optional = facts.getAsJsonObject("optional");
        JsonObject cli = optional.getAsJsonObject("disk_projection");
        assertNotNull(cli, name + ": CLI facts carry no disk_projection");
        JsonObject system = facts.getAsJsonObject("system");
        Double free = num(system, "disk_free_gb");
        Double use = num(system, "disk_use_pct");
        String branch = free != null ? "with-free-space" : "rows-only";
        JsonObject storage = optional.has("storage") && optional.get("storage").isJsonObject()
                ? optional.getAsJsonObject("storage") : null;
        JsonObject core = DiskProjectionAnalyzer.analyze(rows, free, use, DEFAULTS.diskFillLookbackHours(),
                DEFAULTS.diskFillMinSpanHours(), DEFAULTS.diskFillOutlierGb(), storage, Instant.now());
        assertEquals(core.get("verdict"), cli.get("verdict"), name + " verdict [" + branch + "]");
        assertEquals(core.get("confidence"), cli.get("confidence"), name + " confidence [" + branch + "]");
        return 1;
    }

    /**
     * Twelve hourly rows, free space falling 0.5 GB an hour, then a 20 GB jump in the last four hours. With the real
     * outlier limit (5 GB) the jump hours are dropped and the disk reads as filling. With a limit above 20 they stay and
     * the trend flips, so a core side fed a different limit than the CLI cannot match.
     */
    private static List<JsonObject> syntheticJumpRows() {
        Instant newest = Instant.now().minusSeconds(60);
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", newest.minus(Duration.ofHours(11 - i)).toString());
            row.addProperty("disk_free_gb_avg", i < 8 ? 100.0 - 0.5 * i : 120.0);
            row.addProperty("disk_use_pct_avg", 50.0);
            rows.add(row);
        }
        return rows;
    }

    /** Rows-only path (no free or used space): fixed, host-independent verdicts, so both sides drifting together is caught. */
    @Test
    void rowsOnlyDiskVerdictsArePinned() throws Exception {
        Map<String, String> expected = new TreeMap<>();
        expected.put("l1-disk-fill-creeping", "filling");
        expected.put("l1-sticky-lag", "insufficient");
        expected.put("l1-week-normal", "insufficient");
        expected.put("synthetic-jump", "filling");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            List<JsonObject> rows = e.getKey().equals("synthetic-jump") ? syntheticJumpRows()
                    : shiftedRows(repoPath("samples/fixtures/performance-insights/" + e.getKey() + ".json"));
            JsonObject core = DiskProjectionAnalyzer.analyze(rows, null, null, DEFAULTS.diskFillLookbackHours(),
                    DEFAULTS.diskFillMinSpanHours(), DEFAULTS.diskFillOutlierGb(), null, Instant.now());
            assertEquals(e.getValue(), core.get("verdict").getAsString(), e.getKey() + " [rows-only]");
        }
    }

    @Test
    void gcFactReachesCliWithAKnownVerdict() throws Exception {
        Path server = Files.createDirectories(work.resolve("gc"));
        JsonObject jvm = runDr(server).getAsJsonObject("optional").getAsJsonObject("jvm_health");
        assertNotNull(jvm, "CLI facts carry no jvm_health");
        assertTrue(List.of("healthy", "heap_bound", "pause_bound", "single_thread", "unknown")
                .contains(jvm.get("verdict").getAsString()), "verdict " + jvm.get("verdict"));
    }

    @Test
    void cliSourcesStillDoNotReachRamSizing() throws Exception {
        Path main = repoPath("watchtower-cli/src/main/java");
        try (Stream<Path> files = Files.walk(main)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                assertFalse(text.contains("RamSizingAdvisor") || text.contains("PerformanceDashboardBuilder"),
                        f + " now reaches RAM sizing: add a RAM case to CliAdviceParityTest");
            }
        }
    }

    private static TreeMap<String, String> configVerdicts(JsonObject audit) {
        TreeMap<String, String> out = new TreeMap<>();
        JsonObject body = audit.has("audit") && audit.get("audit").isJsonObject() ? audit.getAsJsonObject("audit") : audit;
        JsonArray props = body.has("properties") ? body.getAsJsonArray("properties") : new JsonArray();
        for (JsonElement e : props) {
            JsonObject row = e.getAsJsonObject();
            out.put(row.get("key").getAsString(), row.get("verdict").getAsString());
        }
        JsonObject jvm = body.has("jvm") && body.get("jvm").isJsonObject() ? body.getAsJsonObject("jvm") : null;
        if (jvm != null && jvm.has("flags_profile")) {
            out.put("jvm.flags_profile", jvm.get("flags_profile").getAsString());
        }
        return out;
    }

    private static Double num(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsDouble() : null;
    }

    /** Fixture rows with every stamp moved so the newest row is one minute old, whatever day the test runs. */
    private static List<JsonObject> shiftedRows(Path fixture) throws Exception {
        JsonArray rows = JsonParser.parseString(Files.readString(fixture, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("rows");
        Instant newest = Instant.MIN;
        for (JsonElement e : rows) {
            Instant t = Instant.parse(e.getAsJsonObject().get("ts").getAsString());
            if (t.isAfter(newest)) {
                newest = t;
            }
        }
        Duration shift = Duration.between(newest, Instant.now().minusSeconds(60));
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement e : rows) {
            JsonObject row = e.getAsJsonObject().deepCopy();
            row.addProperty("ts", Instant.parse(row.get("ts").getAsString()).plus(shift).toString());
            out.add(row);
        }
        return out;
    }

    private record FixedRollups(List<JsonObject> rows) implements RollupSource {
        @Override
        public List<JsonObject> rollupsForHours(int hours) {
            return rows;
        }

        @Override
        public JsonObject rollupSummary(int hours) {
            return new JsonObject();
        }
    }

    private JsonObject runDr(Path server) throws Exception {
        Files.createDirectories(server.resolve("logs"));
        Files.createDirectories(server.resolve("crash-reports"));
        if (!Files.exists(server.resolve("logs/latest.log"))) {
            Files.writeString(server.resolve("logs/latest.log"), "", StandardCharsets.UTF_8);
        }
        Path zip = work.resolve(server.getFileName() + ".zip");
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(new String[] {"dr", "--server", server.toString(), "--out", zip.toString(),
                    "--minutes", "1440"}, p -> ServerLiveness.Liveness.STOPPED);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        assertEquals(0, exit, err.toString(StandardCharsets.UTF_8));
        try (ZipFile z = new ZipFile(zip.toFile())) {
            ZipEntry facts = z.stream().filter(e -> e.getName().startsWith("watchtower-facts-")).findFirst().orElseThrow();
            return JsonParser.parseString(new String(z.getInputStream(facts).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    private static Path repoPath(String rel) {
        Path fromModule = Path.of("..").resolve(rel);
        return Files.exists(fromModule) ? fromModule : Path.of(rel);
    }
}
