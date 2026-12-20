package dev.mcstatus.watchtower.core.report.engine;

import dev.mcstatus.watchtower.core.collect.ToldErrors;
import dev.mcstatus.watchtower.core.report.DiskJumpCheck;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.FactsContributor;
import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.analyze.FactsDocument;
import dev.mcstatus.watchtower.core.analyze.ReportInputs;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.collect.SparkCollector;
import dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder;
import dev.mcstatus.watchtower.core.incident.IncidentReader;
import dev.mcstatus.watchtower.core.ops.LagIssueBuilder;
import dev.mcstatus.watchtower.core.ops.IncidentStoryBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pure-Java health report: staging → facts → brief (no subprocess).
 */
public final class ReportEngine {

    public static final String ENGINE_ID = "java";
    public static final String ENGINE_VERSION = "4.0.6";

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(ReportEngine.class.getName());
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter WINDOW_FMT = Times.pattern("yyyy-MM-dd HH:mm:ss");

    private static final Set<String> ENGINE_META_PATHS = Set.of("meta.engine", "meta.engine_version", "meta.source_paths");
    private static final Set<String> INCIDENT_PATHS =
            Set.of("optional.recent_incidents", "optional.lag_incidents", "optional.incident_stories");

    private record Step(String name, Set<String> ownedPaths, Consumer<FactsDocument.Writer> body)
            implements FactsContributor {
        @Override
        public void contribute(FactsDocument.Writer out) {
            body.accept(out);
        }
    }

    private ReportEngine() {
    }

    public record ReportResult(
            boolean success,
            String message,
            Path briefPath,
            Path factsPath,
            JsonObject facts,
            FindingSet findings,
            FindingsState findingsState,
            String findingsError
    ) {
        public ReportResult {
            findingsError = findingsError == null ? "" : findingsError;
        }

        public ReportResult(boolean success, String message, Path briefPath, Path factsPath, JsonObject facts,
                FindingSet findings, FindingsState findingsState) {
            this(success, message, briefPath, factsPath, facts, findings, findingsState, "");
        }

        public ReportResult(boolean success, String message, Path briefPath, Path factsPath, JsonObject facts) {
            this(success, message, briefPath, factsPath, facts, null, FindingsState.CHECKED, "");
        }

        public ReportResult(boolean success, String message, Path briefPath, Path factsPath, JsonObject facts,
                FindingSet findings) {
            this(success, message, briefPath, factsPath, facts, findings, FindingsState.CHECKED, "");
        }

        public static ReportResult failure(String message) {
            return new ReportResult(false, message, null, null, null, null, FindingsState.CHECKED, "");
        }
    }

    /** A pipeline over the built-in book, for callers that have no rulebook service of their own. */
    public static ReportPipeline builtinPipeline() {
        return new ReportPipeline(Findings.live(new RulebookService(RulebookService.builtinBook())));
    }

    /**
     * Entry for the DR command line only, which has no rulebook service. Reads the built-in book.
     * Everything else passes its own {@link LimitResolver}.
     */
    public static ReportResult run(ReportConfig baseConfig, Path reportDir) {
        return run(baseConfig, reportDir, ReportProgress.NOOP,
                LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    public static ReportResult run(ReportConfig baseConfig, Path reportDir, ReportProgress progress,
            LimitResolver limits) {
        return run(baseConfig, reportDir, progress, limits, builtinPipeline());
    }

    public static ReportResult run(ReportConfig baseConfig, Path reportDir, ReportProgress progress,
            LimitResolver limits, ReportPipeline pipeline) {
        ReportProgress stages = progress != null ? progress : ReportProgress.NOOP;
        List<String> warnings = new ArrayList<>();
        try {
            Files.createDirectories(reportDir);
            Path statePath = baseConfig.stateFile() != null && !baseConfig.stateFile().isBlank()
                    ? Path.of(baseConfig.stateFile())
                    : reportDir.resolve(WatchtowerFiles.STATE_FILENAME);

            stages.stage("window", "Computing time window");
            stages.detail("Resolving lookback and last report window…");
            Window window = computeWindow(baseConfig, statePath);
            ReportConfig config = ReportConfig.builder()
                    .from(baseConfig)
                    .windowStart(window.windowStart)
                    .since(window.windowStart)
                    .stateFile(statePath.toString())
                    .build();

            stages.stage("collect", "Collecting logs, crashes, mods, host metrics");
            JsonObject staging = StagingBuilder.buildStaging(config, stages, limits);
            JsonObject meta = staging.getAsJsonObject("meta");
            if (meta == null) {
                meta = new JsonObject();
                staging.add("meta", meta);
            }
            meta.addProperty("engine", ENGINE_ID);
            meta.addProperty("engine_version", ENGINE_VERSION);
            addSourcePaths(meta, config, reportDir);

            stages.stage("analyze", "Analyzing health and crashes");
            stages.detail("Building facts from collected data…");
            com.google.gson.JsonElement sourcePaths = meta.has("source_paths") ? meta.get("source_paths") : null;
            FactsContributor engineMeta = new Step("engine-meta", ENGINE_META_PATHS, w -> {
                if (!w.read().has("meta") || !w.read().get("meta").isJsonObject()) {
                    return;
                }
                w.set("meta.engine", new JsonPrimitive(ENGINE_ID));
                w.set("meta.engine_version", new JsonPrimitive(ENGINE_VERSION));
                if (sourcePaths != null) {
                    w.set("meta.source_paths", sourcePaths);
                }
            });
            FactsContributor incidents = new Step("incidents", INCIDENT_PATHS, w -> {
                stages.stage("enrich", "Enriching incidents and scorecard");
                stages.detail("Attaching recent lag incidents…");
                JsonObject copy = w.read();
                enrichRecentIncidents(copy, config.serverDir(), config, limits);
                stages.detail("Attaching incident stories…");
                enrichIncidentStories(copy, config);
                JsonObject opt = copy.has("optional") && copy.get("optional").isJsonObject()
                        ? copy.getAsJsonObject("optional") : null;
                if (opt == null) {
                    return;
                }
                for (String key : new String[] {"recent_incidents", "lag_incidents", "incident_stories"}) {
                    if (opt.has(key)) {
                        w.set("optional." + key, opt.get(key));
                    }
                }
            });
            // The status block, health.status and the safe-restart card come from the pipeline's one status step.
            JsonObject opsForStatus = readOpsCache(config, statePath);
            // Frozen here: nothing below changes the document. Later rewrites of the stored file are listed in
            // ModrinthScanJob and DrCliMain.
            ReportPipeline.ReportResult piped = pipeline.run(new ReportInputs(staging, Instant.now(), limits,
                    List.of(engineMeta, incidents), opsForStatus));
            JsonObject facts = piped.facts().json();

            stages.stage("write", "Writing facts and brief");
            stages.detail("Writing facts JSON…");
            String timestamp = ZonedDateTime.now(Times.displayZone()).format(
                    Times.pattern("yyyy-MM-dd_HH-mm-ss"));
            String factsJson = GSON.toJson(facts) + System.lineSeparator();
            stages.detail("Writing operator brief…");
            String brief = ReportPipeline.writeBrief(facts);
            StorageHandles.reportStore(reportDir).save(ReportKind.REPORT, timestamp, factsJson, brief);
            Path factsPath = reportDir.resolve(ReportNames.factsName(timestamp));
            Path briefPath = reportDir.resolve(ReportNames.briefName(timestamp));

            stages.stage("finalize", "Saving state and ops cache");
            stages.detail("Updating state.json…");
            if (!config.disasterRecovery()) {
                // One lock with the ops scan: no scan can run between the compare and the baseline move.
                synchronized (DiskJumpCheck.LOCK) {
                    compareDiskJump(facts, config, statePath);
                    mergeKnownIssues(staging, config, statePath);
                    StateManager.updateAfterReport(statePath, window.windowStart, facts, config.lookbackHours());
                }
            }

            return new ReportResult(true, "Report completed", briefPath, factsPath, facts, piped.findings(),
                    piped.findingsState(), piped.findingsError());
        } catch (Exception e) {
            LOG.log(java.util.logging.Level.WARNING, "Report failed", e);
            warnings.add(dev.mcstatus.watchtower.core.util.PlainErrors.forBrowser(e, ""));
            return ReportResult.failure("Report error: " + String.join("; ", warnings));
        }
    }

    /** The stored ops cache as it stands before this report, or null when there is none (or it cannot be read). */
    private static JsonObject readOpsCache(ReportConfig config, Path statePath) {
        try {
            if (config.serverDir() == null || config.serverDir().isBlank()) {
                return null;
            }
            OpsStore ops = config.opsCacheFile() != null && !config.opsCacheFile().isBlank()
                    ? StorageHandles.opsStore(Path.of(config.opsCacheFile()), statePath)
                    : StorageHandles.opsStoreForServer(Path.of(config.serverDir()), statePath);
            JsonObject doc = ops.readDocument();
            return OpsCacheSchema.hasScanData(doc) ? doc : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Puts the known-issue rows the full log scan read from {@code latest.log} into the ops cache silent-fail rows,
     * where the Issues list reads them. The scan only reads known issues from the live log, so an archived log
     * never reaches Issues. A failure here never fails the report.
     */
    public static void mergeKnownIssues(JsonObject staging, ReportConfig config, Path statePath) {
        try {
            JsonObject optional = staging.has("optional") && staging.get("optional").isJsonObject()
                    ? staging.getAsJsonObject("optional") : null;
            if (optional == null || !optional.has("silent_fails") || !optional.get("silent_fails").isJsonArray()
                    || config.serverDir() == null || config.serverDir().isBlank()) {
                return;
            }
            java.util.List<JsonObject> rows = new java.util.ArrayList<>();
            for (JsonElement el : optional.getAsJsonArray("silent_fails")) {
                if (el.isJsonObject()) {
                    rows.add(el.getAsJsonObject().deepCopy());
                    ToldErrors.stripRow(el.getAsJsonObject());
                }
            }
            OpsStore ops = config.opsCacheFile() != null && !config.opsCacheFile().isBlank()
                    ? StorageHandles.opsStore(Path.of(config.opsCacheFile()), statePath)
                    : StorageHandles.opsStoreForServer(Path.of(config.serverDir()), statePath);
            OpsCacheWriter.applyFullScanSilentFails(ops, rows);
        } catch (Exception e) {
            LOG.log(java.util.logging.Level.WARNING, "Known issues from the full scan were not kept", e);
        }
    }

    /** Compares the disk with the old baseline before the report moves it, and keeps the result in the ops cache. */
    static void compareDiskJump(JsonObject facts, ReportConfig config, Path statePath) {
        try {
            JsonObject system = facts.has("system") && facts.get("system").isJsonObject()
                    ? facts.getAsJsonObject("system") : null;
            if (system == null || config.serverDir() == null || config.serverDir().isBlank()) {
                return;
            }
            OpsStore ops = config.opsCacheFile() != null && !config.opsCacheFile().isBlank()
                    ? StorageHandles.opsStore(Path.of(config.opsCacheFile()), statePath)
                    : StorageHandles.opsStoreForServer(Path.of(config.serverDir()), statePath);
            DiskJumpCheck.run(ops, statePath, system, config.diskJumpPct(), config.diskJumpGb(),
                    true, java.time.Instant.now());
        } catch (Exception ignored) {
            // the report still saves its state; the next scan compares against the old baseline
        }
    }

    public static JsonObject buildSourcePaths(ReportConfig config, Path reportDir) {
        JsonObject meta = new JsonObject();
        addSourcePaths(meta, config, reportDir);
        return meta.getAsJsonObject("source_paths");
    }

    private static void addSourcePaths(JsonObject meta, ReportConfig config, Path reportDir) {
        if (!config.serverDirValid()) {
            return;
        }
        JsonObject paths = new JsonObject();
        String serverDir = config.serverDir();
        paths.addProperty("server_dir", serverDir);
        paths.addProperty("logs", serverDir + "/logs/latest.log");
        paths.addProperty("crash_reports", serverDir + "/crash-reports/");
        paths.addProperty("snapshot", serverDir + "/watchtower/snapshot.json");
        String statePath = config.stateFile() != null && !config.stateFile().isBlank()
                ? config.stateFile()
                : reportDir.resolve(WatchtowerFiles.STATE_FILENAME).toString();
        paths.addProperty("state", statePath);
        paths.addProperty("reports_dir", WatchtowerFiles.reportDir(Path.of(serverDir)).toString());
        int lookback = config.lookbackMinutes() > 0 ? config.lookbackMinutes() : config.lookbackHours();
        String journalUnit = config.lookbackMinutes() > 0 ? lookback + " minutes ago" : lookback + " hours ago";
        paths.addProperty("journal", "journalctl --since \"" + journalUnit + "\"");
        if (config.craftyApp() != null && !config.craftyApp().isBlank()) {
            paths.addProperty("audit", config.craftyApp() + "/logs/audit.log");
        }
        if (config.backupDir() != null && !config.backupDir().isBlank()) {
            paths.addProperty("backup", config.backupDir());
        }
        paths.addProperty("spark_upload", serverDir + "/watchtower/spark-upload/");
        paths.addProperty("spark_config", serverDir + "/config/spark/");
        try {
            SparkCollector.collect(serverDir, config).ifPresent(result ->
                    paths.addProperty("spark_profile_file", result.sourcePath().toString().replace('\\', '/')));
        } catch (LinkageError ignored) {
            // Spark parse may fail under JPMS conflicts (e.g. another mod shading protobuf);
            // omit spark_profile_file rather than aborting the whole report.
        }
        meta.add("source_paths", paths);
    }

    private record Window(String windowStart) {}

    private static Window computeWindow(ReportConfig config, Path statePath) throws IOException {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        ZonedDateTime lookbackSince = config.lookbackMinutes() > 0
                ? now.minusMinutes(config.lookbackMinutes())
                : now.minusHours(config.lookbackHours());
        String lookbackSinceStr = lookbackSince.format(WINDOW_FMT);

        String explicit = firstNonBlank(config.windowStart(), config.since());
        if (explicit != null) {
            Instant explicitInstant = TimeParse.parseTime(explicit);
            if (explicitInstant != null) {
                return new Window(explicitInstant.atZone(ZoneId.systemDefault()).format(WINDOW_FMT));
            }
            return new Window(explicit);
        }

        if (config.disasterRecovery() || !config.incremental()) {
            return new Window(lookbackSinceStr);
        }

        String lastRun = readLastRun(statePath);
        if (lastRun == null || lastRun.isBlank()) {
            return new Window(lookbackSinceStr);
        }

        Instant lastInstant = TimeParse.parseTime(lastRun);
        if (lastInstant == null) {
            return new Window(lookbackSinceStr);
        }

        ZonedDateTime overlapSince = lastInstant.atZone(ZoneId.systemDefault()).minusMinutes(5);
        ZonedDateTime windowStart = overlapSince.isAfter(lookbackSince) ? overlapSince : lookbackSince;
        return new Window(windowStart.format(WINDOW_FMT));
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        if (b != null && !b.isBlank()) {
            return b;
        }
        return null;
    }

    private static String readLastRun(Path statePath) throws IOException {
        try {
            JsonObject state = StorageHandles.stateStore(statePath).read();
            return state.has("last_run") ? state.get("last_run").getAsString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void enrichRecentIncidents(JsonObject facts, String serverDir, ReportConfig config,
            LimitResolver limits) {
        if (serverDir == null || serverDir.isBlank() || facts == null) {
            return;
        }
        int sparkFreshHours = config != null
                ? config.sparkFreshHours()
                : (int) limits.value("limit.spark.fresh_hours");
        try {
            Path incidentsDir = WatchtowerFiles.incidentsDir(Path.of(serverDir));
            var summaries = StorageHandles.incidentStore(incidentsDir).listSummaries(5);
            if (summaries.isEmpty()) {
                return;
            }
            JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                    ? facts.getAsJsonObject("optional")
                    : new JsonObject();
            JsonObject sparkProfile = optional.has("spark_profile")
                    ? optional.getAsJsonObject("spark_profile") : null;
            optional.add("recent_incidents", IncidentReader.toJsonArray(summaries));

            JsonArray peekEntries = new JsonArray();
            for (JsonObject summary : summaries) {
                if (!summary.has("id")) {
                    continue;
                }
                JsonObject full = StorageHandles.incidentStore(incidentsDir).load(summary.get("id").getAsString());
                if (full != null) {
                    peekEntries.add(LagIssueBuilder.buildPeekEntry(full, sparkProfile, sparkFreshHours, limits));
                }
            }
            int active = 0;
            for (JsonElement el : peekEntries) {
                JsonObject row = el.getAsJsonObject();
                if (!row.has("resolved") || !row.get("resolved").getAsBoolean()) {
                    active++;
                }
            }
            JsonObject lagIncidents = new JsonObject();
            lagIncidents.addProperty("updated_at",
                    ZonedDateTime.now(ZoneId.systemDefault()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            lagIncidents.addProperty("active_count", active);
            lagIncidents.add("entries", peekEntries);
            optional.add("lag_incidents", lagIncidents);

            facts.add("optional", optional);
        } catch (IOException ignored) {
            // optional enrichment
        }
    }

    private static void enrichIncidentStories(JsonObject facts, ReportConfig config) {
        if (facts == null || config == null || config.serverDir() == null || config.serverDir().isBlank()) {
            return;
        }
        try {
            Path statePath = config.stateFile() != null && !config.stateFile().isBlank()
                    ? Path.of(config.stateFile())
                    : WatchtowerFiles.root(Path.of(config.serverDir())).resolve("state.json");
            OpsStore ops = config.opsCacheFile() != null && !config.opsCacheFile().isBlank()
                    ? StorageHandles.opsStore(Path.of(config.opsCacheFile()), statePath)
                    : StorageHandles.opsStoreForServer(Path.of(config.serverDir()), statePath);
            JsonArray factsEvents = facts.has("events") && facts.get("events").isJsonArray()
                    ? facts.getAsJsonArray("events") : null;
            IncidentStoryBuilder.Settings settings = new IncidentStoryBuilder.Settings(
                    config.incidentStoryEnabled(),
                    config.incidentStoryWindowMin(),
                    config.incidentStoryLookbackHours(),
                    config.incidentStoryMax(),
                    config.backupStaleHours()
            );
            // DR mode must not mutate server state (or ops-cache seq mirrored there).
            JsonArray stories;
            if (config.disasterRecovery()) {
                JsonObject cache = ops.readDocument();
                stories = IncidentStoryBuilder.build(cache, factsEvents, settings);
            } else {
                JsonObject updated = OpsCacheWriter.applyIncidentStories(ops, settings, factsEvents);
                stories = updated.has(OpsCacheSchema.INCIDENT_STORIES)
                        && updated.get(OpsCacheSchema.INCIDENT_STORIES).isJsonArray()
                        ? updated.getAsJsonArray(OpsCacheSchema.INCIDENT_STORIES).deepCopy()
                        : new JsonArray();
            }
            JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                    ? facts.getAsJsonObject("optional")
                    : new JsonObject();
            optional.add("incident_stories", stories);
            facts.add("optional", optional);
        } catch (Exception ignored) {
            // optional enrichment
        }
    }
}
