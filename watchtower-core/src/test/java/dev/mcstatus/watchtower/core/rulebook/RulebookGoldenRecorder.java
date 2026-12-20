package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ChunkWritePressureAnalyzer;
import dev.mcstatus.watchtower.core.analyze.ConfigLaunchAdvisor;
import dev.mcstatus.watchtower.core.analyze.ConnectorHygieneScanner;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.CrashFingerprintGrouper;
import dev.mcstatus.watchtower.core.analyze.CrashNarrator;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.analyze.ExternalKillDetector;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import dev.mcstatus.watchtower.core.analyze.HangDumpAnalyzer;
import dev.mcstatus.watchtower.core.analyze.JoinClinicAnalyzer;
import dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.analyze.RamSizingAdvisor;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.analyze.RestartHygieneAdvisor;
import dev.mcstatus.watchtower.core.analyze.SafeRestartAdvisor;
import dev.mcstatus.watchtower.core.analyze.ServerPropertiesAdvisor;
import dev.mcstatus.watchtower.core.analyze.WeeklyDigestBuilder;
import dev.mcstatus.watchtower.core.analyze.WorldPressureAnalyzer;
import dev.mcstatus.watchtower.core.brief.TldrBuilder;
import dev.mcstatus.watchtower.core.collect.CorruptedJarScanner;
import dev.mcstatus.watchtower.core.collect.ConfigHealthScanner;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.FmlIssueParser;
import dev.mcstatus.watchtower.core.collect.log.JoinRejectionSignatures;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModSideScorer;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.collect.SparkFixtureAuditor;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.ops.IncidentStoryBuilder;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.storage.StorageNotices;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * Records and replays the golden corpus: today's answers, frozen before any rulebook code exists.
 * <p>
 * One {@link #produce} method runs the old code for a manifest case. The recorder writes its
 * answer into {@code expected/}; {@code RulebookGoldenTest} runs the same method and compares.
 * Nothing is written unless {@code -Drulebook.golden.write=true}.
 */
public final class RulebookGoldenRecorder {

    public static final String SCHEMA = "rulebook-golden-v1";
    public static final String WRITE_PROP = "rulebook.golden.write";
    public static final String DIR_PROP = "rulebook.golden.dir";
    public static final String COMMIT_PROP = "rulebook.golden.commit";

    /** Known, accepted differences between the Java and the disaster-recovery (JS) classifiers. */
    static final List<String> DR_ALLOWED_DIFFS = List.of(
            "external_kill is missing in the DR classifier",
            "ABNORMAL_STOP severity differs between Java and DR",
            "SERVER_DOWN meaning differs between Java and DR",
            "NO_LOG_ACTIVITY exists in DR only",
            "DR has no class index");

    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private RulebookGoldenRecorder() {
    }

    /** One manifest entry. */
    public record GoldenCase(String id, String kind, List<String> inputs, String now,
                             JsonObject params, List<String> masks) {
    }

    // ---------------------------------------------------------------- paths

    public static Path fixturesRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && cur != null; i++) {
            Path c = cur.resolve("samples/fixtures");
            if (Files.isRegularFile(c.resolve("rulebook-golden/manifest.json"))) {
                return c;
            }
            cur = cur.getParent();
        }
        throw new IllegalStateException("samples/fixtures/rulebook-golden/manifest.json not found from "
                + Path.of("").toAbsolutePath());
    }

    public static Path expectedDir() {
        String override = System.getProperty(DIR_PROP);
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        return fixturesRoot().resolve("rulebook-golden/expected");
    }

    public static List<GoldenCase> loadManifest(Path fixtures) throws IOException {
        JsonObject root = JsonParser.parseString(
                Files.readString(fixtures.resolve("rulebook-golden/manifest.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        List<GoldenCase> out = new ArrayList<>();
        for (JsonElement el : root.getAsJsonArray("cases")) {
            JsonObject c = el.getAsJsonObject();
            out.add(new GoldenCase(
                    c.get("id").getAsString(),
                    c.get("kind").getAsString(),
                    strings(c, "inputs"),
                    c.has("now") && !c.get("now").isJsonNull() ? c.get("now").getAsString() : null,
                    c.has("params") && c.get("params").isJsonObject() ? c.getAsJsonObject("params") : new JsonObject(),
                    strings(c, "normalise")));
        }
        return out;
    }

    private static List<String> strings(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- envelope

    /** The full file content for a case, without the commit field (added by the writer). */
    public static JsonObject envelope(GoldenCase c, JsonObject answer, JsonObject staging) {
        JsonObject env = new JsonObject();
        env.addProperty("schema", SCHEMA);
        env.addProperty("case", c.id());
        env.addProperty("kind", c.kind());
        env.addProperty("recorded_at_commit", "");
        env.addProperty("now", c.now());
        env.addProperty("zone", "UTC");
        env.add("limits", limitsFor(c, staging));
        JsonArray masks = new JsonArray();
        c.masks().forEach(masks::add);
        env.add("normalised", masks);
        JsonArray diffs = new JsonArray();
        if (c.kind().startsWith("crash_") || c.kind().equals("staging")) {
            DR_ALLOWED_DIFFS.forEach(diffs::add);
        }
        env.add("allowed_diffs", diffs);
        env.add("answer", answer);
        return env;
    }

    private static JsonObject limitsFor(GoldenCase c, JsonObject staging) {
        if (staging != null && staging.has("thresholds") && staging.get("thresholds").isJsonObject()) {
            return staging.getAsJsonObject("thresholds").deepCopy();
        }
        return c.params().deepCopy();
    }

    /** Pre-read of the staging input, so the writer and the test build the same header. */
    public static JsonObject stagingOf(Path fixtures, GoldenCase c) throws IOException {
        if (!c.kind().equals("staging")) {
            return null;
        }
        return readJson(fixtures.resolve(c.inputs().get(0))).getAsJsonObject();
    }

    // ---------------------------------------------------------------- main

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        Locale.setDefault(Locale.US);
        boolean write = Boolean.getBoolean(WRITE_PROP);
        Path fixtures = fixturesRoot();
        Path out = expectedDir();
        String commit = System.getProperty(COMMIT_PROP, "unknown");
        List<GoldenCase> cases = loadManifest(fixtures);
        if (write) {
            Files.createDirectories(out);
        }
        int n = 0;
        for (GoldenCase c : cases) {
            JsonObject answer = produce(fixtures, c);
            JsonObject env = envelope(c, answer, stagingOf(fixtures, c));
            env.addProperty("recorded_at_commit", commit);
            String text = GoldenNormaliser.normalise(env, c.masks()) + "\n";
            if (write) {
                Files.writeString(out.resolve(c.id() + ".json"), text, StandardCharsets.UTF_8);
            }
            n++;
        }
        System.out.println((write ? "Wrote " : "Dry run (no files written), checked ") + n + " cases"
                + (write ? " to " + out : ". Pass -D" + WRITE_PROP + "=true to write."));
    }

    // ---------------------------------------------------------------- producers

    public static JsonObject produce(Path fixtures, GoldenCase c) throws Exception {
        Instant now = c.now() != null ? Instant.parse(c.now()) : null;
        return switch (c.kind()) {
            case "staging" -> staging(fixtures, c, now);
            case "crash_ca_parity" -> crashCaParity(fixtures, c);
            case "crash_report" -> crashReport(fixtures, c);
            case "crash_log" -> crashLog(fixtures, c);
            case "crash_group" -> crashGroup(fixtures, c);
            case "connector_hygiene" -> connectorHygiene(fixtures, c);
            case "external_kill" -> externalKill(fixtures, c);
            case "soft_hang_dump" -> softHangDump(fixtures, c);
            case "ledger" -> ledger(fixtures, c, now);
            case "join_signature" -> joinSignature(fixtures, c);
            case "join_analyze" -> joinAnalyze(fixtures, c, now);
            case "mod_scoring" -> modScoring(fixtures, c);
            case "spark" -> spark(fixtures, c);
            case "perf_insight" -> perfInsight(fixtures, c, now);
            case "digest" -> digest(fixtures, c, now);
            case "story" -> story(fixtures, c, now);
            case "world_census" -> worldCensus(fixtures, c);
            case "world_signals" -> worldSignals(fixtures, c);
            case "config_audit" -> configAudit(fixtures, c, now);
            case "forensics_jar_log" -> forensicsJarLog(fixtures, c);
            case "forensics_config" -> forensicsConfig(fixtures, c);
            case "ops_log" -> opsLog(fixtures, c, now);
            case "advice" -> advice(fixtures, c);
            default -> throw new IllegalArgumentException("unknown golden kind: " + c.kind());
        };
    }

    // ---- staging: FactsBuilder + brief

    private static JsonObject staging(Path fx, GoldenCase c, Instant now) throws Exception {
        JsonObject staging = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        JsonObject facts = ReportPipeline.buildFacts(staging.deepCopy(), now, limits());
        JsonObject out = new JsonObject();
        out.add("facts", facts);
        out.addProperty("tldr", TldrBuilder.buildTldr(facts));
        out.addProperty("brief", ReportPipeline.writeBrief(facts));
        return out;
    }

    // ---- crash paths

    private static JsonObject crashCaParity(Path fx, GoldenCase c) throws Exception {
        JsonObject p = c.params();
        String text = readText(fx.resolve(c.inputs().get(0)));
        JsonArray mods = new JsonArray();
        if (c.inputs().size() > 1) {
            mods = readJson(fx.resolve(c.inputs().get(1))).getAsJsonObject().getAsJsonArray("mods");
        }
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", p.get("exception").getAsString());
        crash.addProperty("description", text);
        crash.addProperty("summary", text.length() > 80 ? text.substring(0, 80) : text);
        boolean bootFailed = p.has("boot_failed") && p.get("boot_failed").getAsBoolean();
        CrashClassifier.ClassifyContext ctx =
                new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.fromMods(mods), bootFailed);
        JsonObject out = new JsonObject();
        out.add("classification", GSON.toJsonTree(CrashClassifier.classify(crash, ctx)));
        out.add("narrative", GSON.toJsonTree(CrashNarrator.narrate(crash, mods, ctx)));
        return out;
    }

    private static JsonObject crashReport(Path fx, GoldenCase c) throws Exception {
        String text = readText(fx.resolve(c.inputs().get(0)));
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        JsonObject report = new JsonObject();
        parsed.applyTo(report);
        JsonObject out = new JsonObject();
        out.add("parsed_report", report.deepCopy());
        out.add("classification", GSON.toJsonTree(CrashClassifier.classify(report)));
        out.add("narrative", GSON.toJsonTree(CrashNarrator.narrate(report, new JsonArray())));
        return out;
    }

    private static JsonObject crashLog(Path fx, GoldenCase c) throws Exception {
        Path path = fx.resolve(c.inputs().get(0));
        String text = readText(path);
        JsonObject out = new JsonObject();
        out.add("fml_issues", FmlIssueParser.parse(text));
        out.add("fml_known_hits", FmlIssueParser.parseKnownPatternHits(text));
        out.add("startup_profile", StartupProfileScanner.scan(List.of(text.split("\n", -1))));
        return out;
    }

    private static JsonObject crashGroup(Path fx, GoldenCase c) throws Exception {
        JsonArray summaries = readJson(fx.resolve(c.inputs().get(0))).getAsJsonArray();
        JsonObject out = new JsonObject();
        out.add("grouped", CrashFingerprintGrouper.group(summaries, new JsonObject()));
        return out;
    }

    private static JsonObject connectorHygiene(Path fx, GoldenCase c) throws Exception {
        JsonArray mods = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject().getAsJsonArray("mods");
        JsonObject out = new JsonObject();
        out.add("warnings", ConnectorHygieneScanner.scan(mods, limits()));
        return out;
    }

    private static JsonObject externalKill(Path fx, GoldenCase c) throws Exception {
        JsonObject fixture = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        JsonObject session = fixture.getAsJsonObject("prev_session");
        JsonObject kernelObj = fixture.getAsJsonObject("kernel");
        boolean readable = kernelObj.has("readable") && kernelObj.get("readable").getAsBoolean();
        JsonArray evidence = kernelObj.has("evidence") && kernelObj.get("evidence").isJsonArray()
                ? kernelObj.getAsJsonArray("evidence") : new JsonArray();
        long cgroup = fixture.has("cgroup_oom_kill") ? fixture.get("cgroup_oom_kill").getAsLong() : 0;
        JsonArray panel = fixture.has("panel_kill_events") && fixture.get("panel_kill_events").isJsonArray()
                ? fixture.getAsJsonArray("panel_kill_events") : new JsonArray();
        Path serverDir = null;
        Path tmp = null;
        if (c.params().has("crash_report_file")) {
            tmp = Files.createTempDirectory("golden-extkill");
            serverDir = tmp.resolve("server");
            Path crashDir = serverDir.resolve("crash-reports");
            Files.createDirectories(crashDir);
            Path crash = crashDir.resolve(c.params().get("crash_report_file").getAsString());
            Files.writeString(crash, "java.lang.NullPointerException\n", StandardCharsets.UTF_8);
            Files.setLastModifiedTime(crash,
                    FileTime.from(Instant.parse(session.get("last_alive_at").getAsString())));
        }
        try {
            JsonObject verdict = ExternalKillDetector.detect(session, serverDir,
                    new KernelOomProbe.Result(readable, evidence), cgroup, panel,
                    fixture.get("now").getAsString());
            JsonObject out = new JsonObject();
            out.add("verdict", verdict);
            out.addProperty("is_verdict", ExternalKillDetector.isVerdict(verdict));
            return out;
        } finally {
            deleteTree(tmp);
        }
    }

    private static JsonObject softHangDump(Path fx, GoldenCase c) throws Exception {
        String text = readText(fx.resolve(c.inputs().get(0)));
        String phase = c.params().has("phase") ? c.params().get("phase").getAsString() : "ticking";
        JsonObject out = new JsonObject();
        out.addProperty("phase", phase);
        out.add("with_dump", GSON.toJsonTree(HangDumpAnalyzer.analyze(text, phase)));
        out.add("phase_only", GSON.toJsonTree(HangDumpAnalyzer.analyze(null, phase)));
        return out;
    }

    /** The freeze row the soft-hang rule raises on this cache (the old standalone Java check is gone). */
    private static List<IssuesLiveRecord> softHangRows(JsonObject cache, String nowIso) {
        return dev.mcstatus.watchtower.core.ops.LiveRuleSupport.withRules(cache, List.of(), nowIso).stream()
                .filter(r -> "issue.server.soft-hang".equals(r.ruleId())).toList();
    }

    /** One live pass as the scan runs it: the Java evaluators, then the rules. */
    private static List<IssuesLiveRecord> livePass(JsonObject cache, List<IssuesLiveRecord> ledger, String nowIso) {
        return dev.mcstatus.watchtower.core.ops.LiveRuleSupport.withRules(cache,
                IssuesLiveEvaluators.evaluateAndMerge(cache, ledger, true, nowIso, limits()), nowIso);
    }

    // ---- ledger

    private static JsonObject ledger(Path fx, GoldenCase c, Instant now) throws Exception {
        StorageNotices.clear();
        String nowIso = now.toString();
        JsonObject cache = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        List<IssuesLiveRecord> loaded = IssuesLiveStore.readAll(cache);
        JsonObject out = new JsonObject();
        out.add("loaded", recordsJson(loaded));
        out.add("missed_pass", recordsJson(
                IssuesLiveStore.applyPass(loaded, List.of(), Set.of(), false, nowIso)));
        out.add("soft_hang_detected", recordsJson(softHangRows(cache, nowIso)));
        List<IssuesLiveRecord> pass1 = livePass(cache, loaded, nowIso);
        out.add("pass1", recordsJson(pass1));
        // Second pass a day later with the evidence gone: pins the resolve transitions.
        JsonObject cleared = new JsonObject();
        IssuesLiveStore.writeAll(cleared, pass1, nowIso);
        String later = now.plusSeconds(86400).toString();
        List<IssuesLiveRecord> pass2 = livePass(cleared, IssuesLiveStore.readAll(cleared), later);
        out.add("pass2_evidence_gone", recordsJson(pass2));
        // Third pass ten minutes after the second, with every input block the case had kept but empty: the
        // detectors look and find nothing, so the hold-down counts (R44).
        JsonObject emptied = new JsonObject();
        for (String block : INPUT_BLOCKS) {
            if (cache.has(block)) {
                emptied.add(block, new JsonObject());
            }
        }
        IssuesLiveStore.writeAll(emptied, pass2, later);
        String later2 = now.plusSeconds(86400 + 600).toString();
        List<IssuesLiveRecord> pass3 = livePass(emptied, IssuesLiveStore.readAll(emptied), later2);
        out.add("pass3_inputs_cleared", recordsJson(pass3));
        return out;
    }

    /** The ops-cache blocks the live detectors read. */
    private static final List<String> INPUT_BLOCKS = List.of(
            OpsCacheSchema.LAG_ISSUES, OpsCacheSchema.LOG_STALE, OpsCacheSchema.DISK_PROJECTION,
            OpsCacheSchema.DISK_JUMP, OpsCacheSchema.BACKUPS_LIVE, OpsCacheSchema.MOD_ISSUES,
            OpsCacheSchema.MODS_INVENTORY, "mods_light", OpsCacheSchema.EXTERNAL_KILL, OpsCacheSchema.SILENT_FAILS,
            OpsCacheSchema.WORLD_PRESSURE, OpsCacheSchema.JOIN_CLINIC, OpsCacheSchema.SOFT_HANG);

    private static JsonArray recordsJson(List<IssuesLiveRecord> records) {
        JsonArray arr = new JsonArray();
        for (IssuesLiveRecord r : records) {
            arr.add(r.toJson());
        }
        return arr;
    }

    // ---- join clinic

    private static JsonObject joinSignature(Path fx, GoldenCase c) throws Exception {
        String text = readText(fx.resolve(c.inputs().get(0)));
        JsonArray rows = new JsonArray();
        for (String line : text.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("line", line);
            var hit = JoinRejectionSignatures.match(line);
            row.add("hit", hit == null ? JsonNull.INSTANCE : GSON.toJsonTree(hit));
            rows.add(row);
        }
        JsonObject out = new JsonObject();
        out.add("lines", rows);
        return out;
    }

    private static JsonObject joinAnalyze(Path fx, GoldenCase c, Instant now) throws Exception {
        JsonObject fixture = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        JsonObject raw = fixture.getAsJsonObject("raw");
        raw.addProperty("time", c.params().get("raw_time").getAsString());
        JsonObject block = JoinClinicAnalyzer.analyze(
                List.of(raw), fixture.getAsJsonObject("cache"), null, now);
        JsonObject out = new JsonObject();
        out.add("block", block);
        JsonArray entries = block.getAsJsonArray("entries");
        if (entries != null && entries.size() > 0) {
            out.addProperty("player_safe_copy",
                    JoinClinicAnalyzer.buildPlayerSafeCopy(entries.get(0).getAsJsonObject()));
        }
        return out;
    }

    // ---- mods and spark

    private static JsonObject modScoring(Path fx, GoldenCase c) throws Exception {
        JsonObject input = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject().getAsJsonObject("input");
        JsonObject optional = new JsonObject();
        optional.add("mods", input.getAsJsonArray("mods").deepCopy());
        if (input.has("client_class_warnings_by_mod")) {
            optional.add("client_class_warnings_by_mod", input.getAsJsonArray("client_class_warnings_by_mod").deepCopy());
        }
        if (input.has("ignored_client_mods")) {
            optional.add("ignored_client_mods", input.getAsJsonObject("ignored_client_mods").deepCopy());
        }
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "", limits());
        JsonObject out = new JsonObject();
        out.add("optional", optional);
        return out;
    }

    private static JsonObject spark(Path fx, GoldenCase c) throws Exception {
        ReportConfig config = ReportConfig.builder().sparkFreshHours(24 * 365).build();
        JsonObject profile = SparkFixtureAuditor.parseFixture(fx.resolve(c.inputs().get(0)), config);
        JsonObject out = new JsonObject();
        if (profile == null) {
            out.add("profile", JsonNull.INSTANCE);
            return out;
        }
        // The full call tree is large; pin its size and a hash instead.
        if (profile.has("call_tree") && profile.get("call_tree").isJsonObject()) {
            JsonObject tree = profile.getAsJsonObject("call_tree");
            JsonObject summary = new JsonObject();
            if (tree.has("nodes_emitted")) {
                summary.add("nodes_emitted", tree.get("nodes_emitted"));
            }
            summary.addProperty("sha256", sha256(GSON.toJson(tree)));
            profile.add("call_tree", summary);
        }
        out.add("profile", profile);
        return out;
    }

    // ---- performance, digest, story

    private static JsonObject perfInsight(Path fx, GoldenCase c, Instant now) throws Exception {
        JsonObject root = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        List<JsonObject> rows = new ArrayList<>();
        for (JsonElement el : root.getAsJsonArray("rows")) {
            rows.add(el.getAsJsonObject());
        }
        JsonObject out = new JsonObject();
        out.add("insights", PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, now, limits()));
        out.add("dashboard", PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, now, limits()));
        out.add("hour_of_week", PerformanceInsightEngine.buildHourOfWeek(rows));
        JsonObject ramStats = PerformanceInsightEngine.buildRamSizingStats(rows, limits());
        out.add("ram_sizing_stats", ramStats);
        out.add("window_gc_input", PerformanceInsightEngine.buildWindowGcAdvisorInput(ramStats, 50));
        out.add("baseline_metrics", PerformanceInsightEngine.buildBaselineMetrics(rows));
        JsonObject p = c.params();
        if (p.has("disk_free_gb")) {
            out.add("disk_projection", DiskProjectionAnalyzer.analyze(
                    rows, p.get("disk_free_gb").getAsDouble(), p.get("disk_use_pct").getAsDouble(),
                    24, 6, 5.0, null, now));
        }
        return out;
    }

    private static JsonObject digest(Path fx, GoldenCase c, Instant now) throws Exception {
        JsonObject root = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        JsonObject scorecard = root.getAsJsonObject("scorecard");
        List<JsonObject> rows = new ArrayList<>();
        if (root.has("rollup_rows") && root.get("rollup_rows").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("rollup_rows")) {
                rows.add(el.getAsJsonObject());
            }
        }
        JsonArray prior = new JsonArray();
        if (root.has(OpsCacheSchema.WEEKLY_DIGEST) && root.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()) {
            JsonObject block = root.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST);
            if (block.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    && block.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()) {
                prior = block.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
            }
        }
        JsonObject cache = root.deepCopy();
        cache.remove("expected");
        cache.remove("scorecard");
        cache.remove("rollup_rows");
        WeeklyDigestBuilder.Settings settings = new WeeklyDigestBuilder.Settings(true, 7, 8);
        JsonObject out = new JsonObject();
        out.add("auto", orNull(WeeklyDigestBuilder.build(cache, scorecard, rows, prior, "auto", settings, now, limits())));
        out.add("manual", orNull(WeeklyDigestBuilder.build(cache, scorecard, rows, prior, "manual", settings, now, limits())));
        out.add("no_history", orNull(WeeklyDigestBuilder.build(cache, scorecard, rows, null, "auto", settings, now, limits())));
        return out;
    }

    private static JsonObject story(Path fx, GoldenCase c, Instant now) throws Exception {
        JsonObject cache = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        cache.remove("expected");
        JsonObject out = new JsonObject();
        out.add("stories", IncidentStoryBuilder.build(
                cache, null, new IncidentStoryBuilder.Settings(true, 30, 48, 10), now));
        return out;
    }

    // ---- world pressure

    private static JsonObject worldCensus(Path fx, GoldenCase c) throws Exception {
        JsonObject census = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject().getAsJsonObject("census");
        JsonObject rich = new JsonObject();
        rich.addProperty("entities_p50", 1200);
        rich.addProperty("entities_p95", 1900);
        rich.addProperty("chunks_p95", 320);
        rich.addProperty("sample_minutes", 640);
        JsonObject thin = new JsonObject();
        thin.addProperty("entities_p50", 500);
        thin.addProperty("entities_p95", 800);
        thin.addProperty("chunks_p95", 200);
        thin.addProperty("sample_minutes", 40);

        JsonObject out = new JsonObject();
        out.add("rich_baseline_scans", classifyScans(census, rich, false, 5));
        out.add("thin_baseline_learning_scans", classifyScans(census, thin, true, 5));
        out.add("analyze_no_rollups", WorldPressureAnalyzer.analyze(census, List.of(), null, 40.0));
        return out;
    }

    private static JsonArray classifyScans(JsonObject census, JsonObject baseline, boolean learning, int scans) {
        JsonArray arr = new JsonArray();
        JsonObject streaks = new JsonObject();
        for (int i = 0; i < scans; i++) {
            WorldPressureAnalyzer.ClassifyResult r =
                    WorldPressureAnalyzer.classify(census, baseline, streaks, learning, false);
            streaks = r.streaks();
            JsonObject scan = new JsonObject();
            scan.addProperty("scan", i + 1);
            scan.add("classifiers", r.classifiers());
            scan.add("streaks", streaks.deepCopy());
            arr.add(scan);
        }
        return arr;
    }

    private static JsonObject worldSignals(Path fx, GoldenCase c) throws Exception {
        JsonObject fixture = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        JsonObject signals = fixture.getAsJsonObject("signals").deepCopy();
        boolean grows = c.params().has("growth_per_scan");
        long base = fixture.has("prev_loaded_chunks") ? fixture.get("prev_loaded_chunks").getAsLong() : 0;
        JsonObject block = new JsonObject();
        block.add("classifiers", new JsonArray());
        block.add("streaks", new JsonObject());
        JsonObject prev = new JsonObject();
        if (fixture.has("prev_loaded_chunks")) {
            JsonObject prevWp = new JsonObject();
            JsonObject meters = new JsonObject();
            meters.addProperty("prev_loaded_chunks", base);
            prevWp.add("meters", meters);
            prev.add("world_pressure", prevWp);
        }
        JsonArray scans = new JsonArray();
        for (int i = 0; i < 3; i++) {
            if (grows) {
                long chunks = base + c.params().get("growth_per_scan").getAsLong() * (i + 1);
                signals.getAsJsonObject("census").getAsJsonArray("dimensions").get(0)
                        .getAsJsonObject().addProperty("loaded_chunks", chunks);
            }
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            JsonObject wrap = new JsonObject();
            wrap.add("world_pressure", block.deepCopy());
            prev = wrap;
            JsonObject scan = new JsonObject();
            scan.addProperty("scan", i + 1);
            scan.add("block", block.deepCopy());
            scans.add(scan);
        }
        JsonObject out = new JsonObject();
        out.add("scans", scans);
        return out;
    }

    // ---- config audit, forensics, ops log

    private static JsonObject configAudit(Path fx, GoldenCase c, Instant now) throws Exception {
        Path tmp = Files.createTempDirectory("golden-config");
        try {
            Files.writeString(tmp.resolve("server.properties"),
                    readText(fx.resolve(c.inputs().get(0))), StandardCharsets.UTF_8);
            ServerPropertiesReader.Result props = ServerPropertiesReader.read(tmp);
            JsonObject jvm = c.params().has("jvm") ? c.params().getAsJsonObject("jvm") : null;
            JsonObject out = new JsonObject();
            out.add("audit", ConfigLaunchAdvisor.build(props, jvm, now));
            return scrub(out, tmp);
        } finally {
            deleteTree(tmp);
        }
    }

    private static JsonObject forensicsJarLog(Path fx, GoldenCase c) throws Exception {
        JsonObject out = new JsonObject();
        out.add("hits", CorruptedJarScanner.toJson(CorruptedJarScanner.scanLogs(readText(fx.resolve(c.inputs().get(0))))));
        return out;
    }

    private static JsonObject forensicsConfig(Path fx, GoldenCase c) throws Exception {
        Path tmp = Files.createTempDirectory("golden-forensics");
        try {
            Path dir = tmp.resolve("world").resolve("serverconfig");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("bad-server.toml"),
                    readText(fx.resolve(c.inputs().get(0))), StandardCharsets.UTF_8);
            JsonObject out = new JsonObject();
            out.add("issues", ConfigHealthScanner.toJson(ConfigHealthScanner.scan(tmp)));
            return scrub(out, tmp);
        } finally {
            deleteTree(tmp);
        }
    }

    private static JsonObject opsLog(Path fx, GoldenCase c, Instant now) throws Exception {
        Path tmp = Files.createTempDirectory("golden-opslog");
        try {
            Path logs = tmp.resolve("logs");
            Files.createDirectories(logs);
            Files.writeString(logs.resolve("latest.log"),
                    readText(fx.resolve(c.inputs().get(0))), StandardCharsets.UTF_8);
            OpsLogTailScanner.ScanResult r = OpsLogTailScanner.scanTail(tmp.toString(), 200, 5000, now);
            JsonObject out = new JsonObject();
            out.addProperty("scanned_at", r.scannedAt().toString());
            out.addProperty("new_activity_count", r.newActivityCount());
            out.add("activity_events", GSON.toJsonTree(r.activityEvents()));
            out.add("mod_log_errors", r.modLogErrors());
            out.add("kubejs_failures", GSON.toJsonTree(r.kubejsFailures()));
            out.add("silent_fails", GSON.toJsonTree(r.silentFails()));
            out.add("join_rejections", GSON.toJsonTree(r.joinRejections()));
            out.add("background_jobs", GSON.toJsonTree(r.backgroundJobs()));
            out.add("context", r.context());
            out.addProperty("had_new_data", r.hadNewData());
            return scrub(out, tmp);
        } finally {
            deleteTree(tmp);
        }
    }

    // ---- advisors

    private static JsonObject advice(Path fx, GoldenCase c) throws Exception {
        JsonObject in = readJson(fx.resolve(c.inputs().get(0))).getAsJsonObject();
        String advisor = in.get("advisor").getAsString();
        JsonObject out = new JsonObject();
        out.addProperty("advisor", advisor);
        switch (advisor) {
            case "gc" -> out.add("result", GcAdvisor.evaluate(in.getAsJsonObject("input"), limits()));
            case "ram_sizing" -> {
                double host = in.has("host_mem_gb") && !in.get("host_mem_gb").isJsonNull()
                        ? in.get("host_mem_gb").getAsDouble() : Double.NaN;
                String src = in.has("ram_source") && !in.get("ram_source").isJsonNull()
                        ? in.get("ram_source").getAsString() : null;
                out.add("result", RamSizingAdvisor.evaluate(
                        in.get("window").getAsString(), in.getAsJsonObject("stats"),
                        in.get("xmx_gb").getAsDouble(), in.get("xmx_source").getAsString(),
                        in.get("gc_verdict").getAsString(), host, src, limits()));
            }
            case "restart_hygiene" -> out.add("result", RestartHygieneAdvisor.evaluate(in.getAsJsonObject("input"), limits()));
            case "safe_restart" -> out.add("result", SafeRestartAdvisor.evaluate(in.getAsJsonObject("input"), limits()));
            case "server_properties" -> {
                ServerPropertiesAdvisor.HostSignals host = ServerPropertiesAdvisor.HostSignals.empty();
                if (in.has("host") && in.get("host").isJsonObject()) {
                    JsonObject h = in.getAsJsonObject("host");
                    host = new ServerPropertiesAdvisor.HostSignals(
                            h.get("cpuPct").getAsDouble(), h.get("heapPct").getAsDouble(),
                            h.get("ramPct").getAsDouble(), h.get("swapPct").getAsDouble(),
                            h.get("ramTotalGb").getAsDouble(), h.get("players").getAsInt(),
                            h.get("msptP95").getAsDouble(), h.get("tps").getAsDouble());
                }
                out.add("result", ServerPropertiesAdvisor.advise(in.getAsJsonObject("properties"), host));
            }
            default -> throw new IllegalArgumentException("unknown advisor: " + advisor);
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private static JsonElement orNull(JsonElement e) {
        return e == null ? JsonNull.INSTANCE : e;
    }

    static JsonElement readJson(Path p) throws IOException {
        return JsonParser.parseString(readText(p));
    }

    /** Reads text with LF endings so a CRLF checkout gives the same answers. */
    static String readText(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static JsonObject scrub(JsonObject answer, Path tmp) {
        String s = GSON.toJson(answer);
        String raw = tmp.toString();
        s = s.replace(raw.replace("\\", "\\\\"), "<tmp>")
                .replace(raw.replace("\\", "/"), "<tmp>")
                .replace(raw, "<tmp>");
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static String sha256(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Files.delete(f);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                Files.delete(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
