package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.collect.ToldErrors;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.SupportSafePaths;
import dev.mcstatus.watchtower.core.util.LogReader;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.RulebookPackEntries;
import dev.mcstatus.watchtower.core.report.SupportBundleCatalog;
import dev.mcstatus.watchtower.core.report.SupportEnvironmentBuilder;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.report.SupportQualityGate;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.HangDumpWriter;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.JvmFlagsClassifier;
import dev.mcstatus.watchtower.core.collect.SparkPaths;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector.BudgetState;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector.CollectedFile;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector.CollectedText;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector.EvidenceStream;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Composes a support zip from continuous stores plus builder options / evidence collectors.
 */
public final class SupportComposer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /**
     * For text that goes through the redactor. Gson's default replaces the equals sign with an escaped unicode sequence (backslash, u, 0, 0, 3, d), which hides
     * {@code password=...} inside a string value from the assignment pattern.
     */
    private static final Gson REDACTABLE_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Test seam: runs just before the whole chart history is streamed. Null in production. */
    static volatile Runnable beforeWholeHistoryWrite;

    private SupportComposer() {
    }

    public record ComposeRequest(
            Path outDir,
            Path serverDir,
            SupportSources sources,
            String hostname,
            String loader,
            String panel,
            boolean javaRunning,
            int logStaleMinutes,
            SupportComposeOptions options,
            SupportEnvironmentBuilder.Context environment,
            Path sparkUploadDir,
            String modVersion,
            String minecraftVersion,
            Boolean panelRunning,
            String loaderVersion,
            java.util.List<byte[]> rulebookKeys
    ) {
        /**
         * Without {@code rulebookKeys}: the jar's keys check the official rulebook copy the pack describes (R15 T13,
         * D29). Null keys passed to the full form refuse that copy, as everywhere else (D19).
         */
        public ComposeRequest(
                Path outDir,
                Path serverDir,
                SupportSources sources,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes,
                SupportComposeOptions options,
                SupportEnvironmentBuilder.Context environment,
                Path sparkUploadDir,
                String modVersion,
                String minecraftVersion,
                Boolean panelRunning,
                String loaderVersion
        ) {
            this(outDir, serverDir, sources, hostname, loader, panel, javaRunning, logStaleMinutes, options,
                    environment, sparkUploadDir, modVersion, minecraftVersion, panelRunning, loaderVersion,
                    dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath());
        }

        public ComposeRequest(
                Path outDir,
                Path serverDir,
                SupportSources sources,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes,
                SupportComposeOptions options,
                SupportEnvironmentBuilder.Context environment,
                Path sparkUploadDir,
                String modVersion,
                String minecraftVersion,
                Boolean panelRunning
        ) {
            this(outDir, serverDir, sources, hostname, loader, panel, javaRunning, logStaleMinutes, options,
                    environment, sparkUploadDir, modVersion, minecraftVersion, panelRunning, (String) null);
        }

        public ComposeRequest(
                Path outDir,
                Path serverDir,
                SupportSources sources,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes
        ) {
            this(outDir, serverDir, sources, hostname, loader, panel, javaRunning,
                    logStaleMinutes, SupportComposeOptions.quickDefaults(), null, null, null, null, null, (String) null);
        }
    }

    /**
     * {@code reportId}, {@code factsJson} and {@code briefText} describe the facts and brief saved through the
     * report store; all three are null when there was no ops data to build facts from.
     */
    public record ComposeResult(
            Path zipPath,
            String reportId,
            String factsJson,
            String briefText,
            long sizeBytes,
            boolean synthesizedFacts
    ) {
    }

    public static ComposeResult compose(ComposeRequest req) throws IOException {
        if (req == null || req.outDir() == null) {
            throw new IOException("compose request missing outDir");
        }
        Files.createDirectories(req.outDir());
        SupportComposeOptions options = req.options() != null ? req.options() : SupportComposeOptions.quickDefaults();

        SupportSources sources = req.sources();
        if (sources == null) {
            throw new IOException("compose request missing sources");
        }
        JsonObject opsDocument = sources.ops().readDocument();
        boolean hasOps = SupportSources.opsHasContent(opsDocument);
        // Redact once here so facts, brief, and the zipped ops-cache are all built from the same safe text.
        String opsRedactedJson = hasOps ? opsPackText(opsDocument) : null;
        JsonObject ops = opsRedactedJson != null ? parseOpsOrEmpty(opsRedactedJson) : OpsCacheReader.empty();
        String rollupsJson = sources.rollups().rollupsForHours(SupportSources.ROLLUP_RETENTION_DAYS * 24).isEmpty()
                ? null
                : sources.rollups().rollupsDocumentText(SupportSources.ROLLUP_RETENTION_DAYS);
        if (!hasOps && rollupsJson == null) {
            throw new IOException("No ops-cache or performance rollups to compose");
        }

        String timestamp = ZonedDateTime.now(Times.displayZone())
                .format(Times.pattern("yyyy-MM-dd_HH-mm-ss_SSS"));

        String reportId = null;
        String factsJson = null;
        String briefText = null;
        if (hasOps) {
            SupportFactsMapper.Context ctx = new SupportFactsMapper.Context(
                    req.serverDir() != null
                            ? req.serverDir().toAbsolutePath().normalize().toString()
                            : "",
                    req.hostname(),
                    req.loader(),
                    req.panel(),
                    req.javaRunning(),
                    req.logStaleMinutes(),
                    req.modVersion(),
                    req.minecraftVersion(),
                    req.panelRunning(),
                    req.loaderVersion());
            JsonObject facts = SupportFactsMapper.fromOpsCache(ops, ctx, collectHostSystem(req.serverDir()));
            addUnreadableLogWarnings(facts, req.serverDir(), options);
            reportId = "support-" + timestamp;
            factsJson = GSON.toJson(facts);
            briefText = ReportPipeline.writeBrief(facts);
        }

        List<String> modIds = installedModIds(ops);
        PlayerTokens players = PlayerTokens.fromDirectory(
                opsDocument != null && opsDocument.has("player_directory") && opsDocument.get("player_directory").isJsonObject()
                        ? opsDocument.getAsJsonObject("player_directory") : null,
                onlinePlayerNames(opsDocument), options.hidePlayerNames(), modIds);

        players.hostName(req.hostname());
        addTickingPlayers(players, sources.reports());
        BudgetState budget = SupportEvidenceCollector.newBudget(options);
        JsonArray evidenceFiles = new JsonArray();
        List<SupportBundlePackager.ExtraEntry> extras = buildExtras(req, sources, options, budget, evidenceFiles, ops, players);
        RulebookPackEntries.Pack rulebookPack = RulebookPackEntries.read(req.serverDir(), sources.state(), req.rulebookKeys(),
                req.modVersion());
        if (rulebookPack != null) {
            extras.addAll(rulebookPack.files());
        }

        SupportEnvironmentBuilder.Context envCtx = req.environment() != null
                ? req.environment()
                : new SupportEnvironmentBuilder.Context(
                req.modVersion(),
                req.minecraftVersion(),
                req.loader(),
                null,
                req.hostname(),
                req.panel(),
                req.javaRunning(),
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));
        JsonObject environment = SupportEnvironmentBuilder.build(envCtx);

        String rollupsForZip = null;
        if (options.includeRollups() && rollupsJson != null) {
            long rollupsBytes = utf8Len(rollupsJson);
            String rollupsName = "performance/" + WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME;
            if (!budget.canFit(rollupsBytes)) {
                budget.omit(rollupsName, "exceeds max_zip_evidence_bytes");
                recordEvidence(evidenceFiles, rollupsName, 0, "exceeds max_zip_evidence_bytes");
            } else {
                rollupsForZip = rollupsJson;
                recordEvidence(evidenceFiles, rollupsName, rollupsBytes, null);
                budget = budget.withUsed(budget.usedBytes() + rollupsBytes);
            }
        }

        JsonObject qualityGateJson;
        try {
            Path sparkDir = req.sparkUploadDir();
            JsonObject catalog = SupportBundleCatalog.build(new SupportBundleCatalog.Request(
                    req.serverDir(),
                    sources,
                    sparkDir,
                    opsDocument), true, rollupsJson);
            SupportQualityGate.Result gate = SupportQualityGate.evaluate(
                    req.serverDir(), opsDocument, catalog, options,
                    req.loader(), req.loaderVersion());
            qualityGateJson = gate.toManifestJson(options.qualityGateOverride());
        } catch (Exception e) {
            qualityGateJson = SupportQualityGate.failOpen("Could not fully check this pack.")
                    .toManifestJson(options.qualityGateOverride());
        }

        SupportBundlePackager.BundleResult bundle = SupportBundlePackager.packageSupportBundle(
                new SupportBundlePackager.PackageRequest(
                        req.outDir(),
                        factsJson,
                        briefText,
                        opsRedactedJson,
                        rollupsForZip,
                        WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME,
                        extras,
                        true,
                        options,
                        environment,
                        evidenceFiles,
                        SupportEvidenceCollector.omissionsArray(budget),
                        timestamp,
                        qualityGateJson,
                        sources.recordsSource(),
                        rulebookPack != null ? rulebookPack.manifest() : null,
                        players,
                        modIds));

        // Saved only now: a pack that failed or was stopped leaves no facts or brief behind.
        if (reportId != null) {
            sources.reports().save(ReportKind.SUPPORT, reportId, factsJson, briefText);
        }

        return new ComposeResult(
                bundle.zipPath(),
                reportId,
                factsJson,
                briefText,
                bundle.sizeBytes(),
                factsJson != null
        );
    }

    /** A log the pack would read but the OS will not open becomes a plain warning in facts.meta. */
    static void addUnreadableLogWarnings(JsonObject facts, Path serverDir, SupportComposeOptions options) {
        if (serverDir == null) {
            return;
        }
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        names.add("latest.log");
        if (options.logs() != null) {
            for (SupportComposeOptions.LogSelection sel : options.logs()) {
                if (sel != null && sel.mode() != SupportComposeOptions.LogMode.OFF
                        && SupportSafePaths.isSafeBasename(sel.file())) {
                    names.add(sel.file());
                }
            }
        }
        for (String name : names) {
            Path p = serverDir.resolve("logs").resolve(name);
            if (Files.isRegularFile(p) && LogReader.cannotOpen(p)) {
                if (!facts.has("meta") || !facts.get("meta").isJsonObject()) {
                    facts.add("meta", new JsonObject());
                }
                LogReader.warnUnreadable(facts.getAsJsonObject("meta"), p);
            }
        }
    }

    /**
     * A crash that was ticking a player names that player. The saved health report facts carry it in
     * {@code optional.crash_summaries[].ticking} (the ops-cache crash rows do not). That player may be in neither
     * the directory nor the online list, so add every such name from the newest reports before writing.
     */
    private static void addTickingPlayers(PlayerTokens players, dev.mcstatus.watchtower.core.report.ReportStore reports) {
        if (!players.isHiding() || reports == null) {
            return;
        }
        try {
            int read = 0;
            for (dev.mcstatus.watchtower.core.report.ReportRef ref : reports.listReports()) {
                if (read++ >= 5) {
                    break;
                }
                String json = reports.factsJson(ref.id());
                if (json != null) {
                    addTickingPlayersFromFacts(players, parseOpsOrEmpty(json));
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // No readable report facts: the crash-file path still covers the crash files that go in the pack.
        }
    }

    /** Adds the player named by each {@code optional.crash_summaries[].ticking} in one facts document. */
    static void addTickingPlayersFromFacts(PlayerTokens players, JsonObject facts) {
        if (!players.isHiding() || facts == null || !facts.has("optional") || !facts.get("optional").isJsonObject()) {
            return;
        }
        JsonObject optional = facts.getAsJsonObject("optional");
        if (!optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return;
        }
        for (com.google.gson.JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (el.isJsonObject() && el.getAsJsonObject().has("ticking")
                    && el.getAsJsonObject().get("ticking").isJsonObject()) {
                dev.mcstatus.watchtower.core.collect.TickingSection.fromJson(
                                el.getAsJsonObject().getAsJsonObject("ticking"))
                        .ifPresent(t -> players.addPlayer(t.playerName(), null));
            }
        }
    }

    /** Reads one crash file that goes into the pack and adds the player it was ticking, if any. */
    static void addTickingPlayer(PlayerTokens players, Path crashFile) {
        if (!players.isHiding() || crashFile == null) {
            return;
        }
        try {
            if (Files.size(crashFile) > 8L * 1024 * 1024) {
                return;
            }
            StringBuilder head = new StringBuilder();
            java.nio.charset.CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE);
            try (java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(Files.newInputStream(crashFile), dec))) {
                boolean inSection = false;
                String line;
                while ((line = in.readLine()) != null && head.length() < 2 * 1024 * 1024) {
                    if (inSection && line.startsWith("-- ")) {
                        break;
                    }
                    head.append(line).append('\n');
                    if (line.contains("being ticked --")) {
                        inSection = true;
                    }
                }
            }
            dev.mcstatus.watchtower.core.collect.TickingSection.parse(head.toString())
                    .ifPresent(t -> players.addPlayer(t.playerName(), null));
        } catch (IOException | RuntimeException ignored) {
            // An unreadable file is still written through the writer; it just adds no extra name.
        }
    }

    /** The ops-cache text exactly as the pack holds it: pretty, then redacted. */
    public static String opsPackText(JsonObject opsDocument) {
        JsonObject doc = opsDocument.deepCopy();
        ToldErrors.strip(doc);
        if (doc.has(OpsCacheSchema.MODRINTH_SCAN) && doc.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.dropPageText(
                    doc.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN));
        }
        return SupportRedactor.redactJsonText(REDACTABLE_GSON.toJson(doc));
    }

    /** The state text exactly as the pack holds it: logins removed, pretty, then redacted. */
    public static String statePackText(JsonObject stateDoc) {
        return statePackText(stateDoc, PlayerTokens.hiding());
    }

    /**
     * As above, with the pack's own player tokens: a player gets the same token in the state section as in the
     * pack's logs. A caller with no pack passes a fresh {@code PlayerTokens.hiding()}, which is what the one
     * argument form does.
     */
    public static String statePackText(JsonObject stateDoc, PlayerTokens tokens) {
        JsonObject copy = stateDoc.deepCopy();
        if (copy.has("player_stats_index") && copy.get("player_stats_index").isJsonObject()) {
            JsonObject index = copy.getAsJsonObject("player_stats_index");
            JsonObject rebuilt = new JsonObject();
            int n = 0;
            for (Map.Entry<String, com.google.gson.JsonElement> e : index.entrySet()) {
                String key = e.getKey();
                if (key.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|[0-9a-f]{32}")) {
                    key = "[UUID_REDACTED]#" + (++n);
                }
                rebuilt.add(key, e.getValue());
            }
            copy.add("player_stats_index", rebuilt);
        }
        if (copy.has("player_sessions") && copy.get("player_sessions").isJsonObject()) {
            // The kept history names players; a pack gets the last 7 days with each name as a code.
            copy.add("player_sessions", dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore.forSharing(
                    copy.getAsJsonObject("player_sessions"), java.time.Instant.now().getEpochSecond(), tokens));
        }
        return SupportRedactor.redactJsonText(sanitizeStateJson(REDACTABLE_GSON.toJson(copy)));
    }

    /** The snapshot text exactly as the pack holds it. */
    public static String snapshotPackText(String snapshot) {
        return SupportRedactor.redactJsonText(snapshot);
    }

    private static List<SupportBundlePackager.ExtraEntry> buildExtras(
            ComposeRequest req,
            SupportSources sources,
            SupportComposeOptions options,
            BudgetState budget,
            JsonArray evidenceFiles,
            JsonObject ops,
            PlayerTokens players
    ) throws IOException {
        List<SupportBundlePackager.ExtraEntry> extras = new ArrayList<>();
        if (req.serverDir() == null) {
            return extras;
        }
        Path serverDir = req.serverDir();

        // Logs
        List<SupportComposeOptions.LogSelection> logSels = options.logs();
        if ((logSels == null || logSels.isEmpty()) && options.includeLatestLogTail()) {
            logSels = List.of(new SupportComposeOptions.LogSelection(
                    "latest.log", SupportComposeOptions.LogMode.TAIL, options.logTailLines()));
        }
        if (logSels != null) {
            for (SupportComposeOptions.LogSelection sel : logSels) {
                EvidenceStream log = SupportEvidenceCollector.collectLog(
                        serverDir, sel, options.maxLogBytesTotal(), budget);
                // A log that went into the pack is included. Cutting it to its newest lines is a note on that row,
                // not a skip reason.
                recordEvidence(evidenceFiles, log.zipName(), log.plannedBytes(), log.skipReason(),
                        log.included() && (log.truncated() || (log.gzip() && log.tailLines() > 0)),
                        log.gzip() ? log.tailLines() : 0L);
                if (log.included()) {
                    extras.add(SupportBundlePackager.ExtraEntry.stream(log));
                    budget = budget.withUsed(budget.usedBytes() + log.plannedBytes());
                }
            }
        }

        if (options.includeBootExcerpt()) {
            CollectedText boot = SupportEvidenceCollector.collectBootExcerpt(serverDir, budget);
            recordEvidence(evidenceFiles, boot.zipName(), boot.bytes(), boot.skipReason());
            if (boot.skipReason() == null && boot.content() != null) {
                extras.add(SupportBundlePackager.ExtraEntry.text(boot.zipName(), boot.content()));
                budget = budget.withUsed(budget.usedBytes() + boot.bytes());
            }
        }

        if (options.includeCrashes()) {
            for (EvidenceStream crash : SupportEvidenceCollector.collectCrashes(serverDir, options, budget)) {
                if (!crash.included()) {
                    recordEvidence(evidenceFiles, crash.zipName(), 0, crash.skipReason());
                    continue;
                }
                recordEvidence(evidenceFiles, crash.zipName(), crash.plannedBytes(), null, crash.truncated(), 0L);
                addTickingPlayer(players, crash.path());
                extras.add(SupportBundlePackager.ExtraEntry.stream(crash));
                budget = budget.withUsed(budget.usedBytes() + crash.plannedBytes());
            }
        }

        if (options.includeSpark()) {
            Path sparkDir = req.sparkUploadDir();
            if (sparkDir == null) {
                sparkDir = SparkPaths.uploadDir(serverDir, null);
            }
            for (CollectedFile cf : SupportEvidenceCollector.collectSpark(serverDir, sparkDir, options, budget)) {
                if (cf.skipReason() != null && cf.skipReason().startsWith("listing:")) {
                    String listing = cf.skipReason().substring("listing:".length());
                    extras.add(SupportBundlePackager.ExtraEntry.text("spark-profiles.txt", listing));
                    recordEvidence(evidenceFiles, "spark-profiles.txt", utf8Len(listing), null);
                } else if (cf.skipReason() != null) {
                    recordEvidence(evidenceFiles, cf.zipName(), 0, cf.skipReason());
                } else if (cf.path() != null) {
                    // Defense in depth: never pack raw binary spark profiles
                    recordEvidence(evidenceFiles, cf.zipName(), 0, "binary_unredactable");
                    budget.omit(cf.zipName(), "binary_unredactable");
                }
            }
        }

        // Soft-hang dumps (SERVER_TRIAGE / FULL_EVIDENCE and whenever hangs exist for those presets)
        if (options.preset() == SupportComposeOptions.Preset.SERVER_TRIAGE
                || options.preset() == SupportComposeOptions.Preset.FULL_EVIDENCE
                || options.preset() == SupportComposeOptions.Preset.CUSTOM) {
            Path hangsDir = WatchtowerFiles.hangsDir(serverDir);
            if (Files.isDirectory(hangsDir)) {
                List<Path> hangFiles = new ArrayList<>();
                try (var stream = Files.list(hangsDir)) {
                    stream.filter(p -> {
                                String n = p.getFileName().toString();
                                return Files.isRegularFile(p) && (n.endsWith(".txt") || n.endsWith(".log"));
                            })
                            .sorted((a, b) -> {
                                try {
                                    return Files.getLastModifiedTime(b).compareTo(Files.getLastModifiedTime(a));
                                } catch (Exception e) {
                                    return 0;
                                }
                            })
                            .limit(3)
                            .forEach(hangFiles::add);
                }
                for (Path hang : hangFiles) {
                    String zipName = "evidence/hangs/" + hang.getFileName();
                    long bytes = Math.min(Files.size(hang), HangDumpWriter.MAX_BYTES);
                    if (shouldOmitHangForBudget(budget, bytes)) {
                        budget.omit(zipName, "exceeds max_zip_evidence_bytes");
                        recordEvidence(evidenceFiles, zipName, 0, "budget");
                        continue;
                    }
                    extras.add(new SupportBundlePackager.ExtraEntry(zipName, hang, null,
                            SupportBundlePackager.Mode.STREAM_HEAD, HangDumpWriter.MAX_BYTES));
                    recordEvidence(evidenceFiles, zipName, bytes, null);
                    budget = budget.withUsed(budget.usedBytes() + bytes);
                }
            }
        }

        // Watchtower internals
        Path wtDir = WatchtowerFiles.root(serverDir);
        if (options.includeConf()) {
            Path conf = wtDir.resolve(WatchtowerFiles.CONF_FILENAME);
            if (Files.isRegularFile(conf)) {
                addSmallFile(extras, evidenceFiles, "watchtower/conf-redacted.conf", conf);
            }
        }
        if (options.includeServerToml()) {
            Path toml = serverDir.resolve("config").resolve("watchtower-server.toml");
            if (Files.isRegularFile(toml)) {
                addSmallFile(extras, evidenceFiles, "watchtower/server-toml-redacted.toml", toml);
            }
        }
        if (options.includeState()) {
            JsonObject stateDoc = sources.state().read();
            if (stateDoc != null && !stateDoc.keySet().isEmpty()) {
                String text = statePackText(stateDoc, players);
                extras.add(SupportBundlePackager.ExtraEntry.text("watchtower/state-safe.json", text));
                recordEvidence(evidenceFiles, "watchtower/state-safe.json", utf8Len(text), null);
            }
        }
        if (options.includeModsList()) {
            String modsList = buildModsList(ops);
            if (!modsList.isBlank()) {
                extras.add(SupportBundlePackager.ExtraEntry.text("mods/mods-list.txt", modsList));
                recordEvidence(evidenceFiles, "mods/mods-list.txt", utf8Len(modsList), null);
            }
        }
        if (options.includeJvmFlags()) {
            try {
                List<String> inputArgs = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
                JsonObject flags = JvmFlagsClassifier.classify(inputArgs);
                String text = GSON.toJson(flags);
                extras.add(SupportBundlePackager.ExtraEntry.text("watchtower/jvm-flags.json", text));
                recordEvidence(evidenceFiles, "watchtower/jvm-flags.json", utf8Len(text), null);
            } catch (Exception ignored) {
            }
        }
        if (options.includeServerProperties()) {
            Path props = serverDir.resolve("server.properties");
            if (Files.isRegularFile(props)) {
                addSmallFile(extras, evidenceFiles, "watchtower/server-properties-redacted.properties", props);
            }
        }
        if (options.includeSnapshot()) {
            String snapText = sources.snapshots().read("snapshot");
            if (snapText != null) {
                String zipName = "performance/snapshot.json";
                String text = snapshotPackText(snapText);
                long size = utf8Len(text);
                if (!budget.canFit(size)) {
                    budget.omit(zipName, "exceeds max_zip_evidence_bytes");
                    recordEvidence(evidenceFiles, zipName, 0, "exceeds max_zip_evidence_bytes");
                } else {
                    extras.add(SupportBundlePackager.ExtraEntry.text(zipName, text));
                    recordEvidence(evidenceFiles, zipName, size, null);
                    budget = budget.withUsed(budget.usedBytes() + size);
                }
            }
        }
        if (options.includeLiveHistory()) {
            String zipName = "performance/live-history-window.json";
            LiveHistoryStore.FlushSnapshot snap = null;
            boolean unreadable = false;
            try {
                snap = sources.liveSnapshot();
            } catch (RuntimeException e) {
                unreadable = true;
            }
            // No history yet is normal on a fresh server and leaves no row. Only a failed read is reported.
            String windowed = snap == null ? null : windowLiveHistory(snap, options.liveHistoryMinutes());
            if (unreadable || (snap != null && windowed == null)) {
                recordEvidence(evidenceFiles, zipName, 0, "live history could not be read");
            } else if (windowed != null && windowed.length() > RedactingWriter.MAX_TEXT_CHARS) {
                budget.omit(zipName, "too_large_for_one_file");
                recordEvidence(evidenceFiles, zipName, 0, "too_large_for_one_file");
            } else if (windowed != null) {
                long size = utf8Len(windowed);
                if (!budget.canFit(size)) {
                    budget.omit(zipName, "exceeds max_zip_evidence_bytes");
                    recordEvidence(evidenceFiles, zipName, 0, "exceeds max_zip_evidence_bytes");
                } else {
                    extras.add(SupportBundlePackager.ExtraEntry.text(zipName, windowed));
                    recordEvidence(evidenceFiles, zipName, size, null);
                    budget = budget.withUsed(budget.usedBytes() + size);
                }
            }
        }

        return extras;
    }

    /** A config file the writer reads and redacts line by line; no text of it is held here. */
    private static void addSmallFile(List<SupportBundlePackager.ExtraEntry> extras, JsonArray evidenceFiles,
                                     String zipName, Path file) throws IOException {
        extras.add(new SupportBundlePackager.ExtraEntry(zipName, file, null,
                SupportBundlePackager.Mode.STREAM_TAIL, Long.MAX_VALUE));
        recordEvidence(evidenceFiles, zipName, Files.size(file), null);
    }

    /** Every installed mod id from the ops document, so a player called like a mod keeps the mod id. */
    private static List<String> installedModIds(JsonObject ops) {
        List<String> ids = new ArrayList<>();
        if (ops != null && ops.has(OpsCacheSchema.RUNNING_MODS) && ops.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            JsonObject rm = ops.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_MODS) && rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()) {
                for (var el : rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS)) {
                    if (el.isJsonObject() && el.getAsJsonObject().has("id")
                            && el.getAsJsonObject().get("id").isJsonPrimitive()) {
                        ids.add(el.getAsJsonObject().get("id").getAsString());
                    }
                }
            }
        }
        return ids;
    }

    /** Names of the players the directory lists as online. */
    private static List<String> onlinePlayerNames(JsonObject ops) {
        List<String> names = new ArrayList<>();
        if (ops != null && ops.has("player_directory") && ops.get("player_directory").isJsonObject()) {
            JsonObject dir = ops.getAsJsonObject("player_directory");
            if (dir.has("players") && dir.get("players").isJsonArray()) {
                for (var el : dir.getAsJsonArray("players")) {
                    if (el.isJsonObject()) {
                        JsonObject row = el.getAsJsonObject();
                        boolean online = row.has("online") && row.get("online").isJsonPrimitive()
                                && row.get("online").getAsJsonPrimitive().isBoolean() && row.get("online").getAsBoolean();
                        if (online && row.has("name") && row.get("name").isJsonPrimitive()) {
                            names.add(row.get("name").getAsString());
                        }
                    }
                }
            }
        }
        return names;
    }

    private static void recordEvidence(JsonArray evidenceFiles, String name, long bytes, String skipReason) {
        recordEvidence(evidenceFiles, name, bytes, skipReason, false, 0L);
    }

    /**
     * One manifest row. A skip reason means the file is not in the pack. Anything else is included; {@code truncated}
     * and {@code tailLines} then say it was cut (a crash to its top, a log to its newest lines).
     */
    private static void recordEvidence(JsonArray evidenceFiles, String name, long bytes, String skipReason,
                                       boolean truncated, long tailLines) {
        JsonObject row = new JsonObject();
        row.addProperty("file", name);
        row.addProperty("bytes", bytes);
        if (skipReason != null) {
            row.addProperty("skipped", skipReason);
        } else {
            row.addProperty("included", true);
            if (truncated) {
                row.addProperty("truncated", true);
                if (tailLines > 0) {
                    row.addProperty("tail_lines", tailLines);
                }
            }
        }
        evidenceFiles.add(row);
    }

    private static long utf8Len(String s) {
        return s == null ? 0L : s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static JsonObject parseOpsOrEmpty(String json) {
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has(OpsCacheSchema.SCHEMA_VERSION_KEY)) {
                root.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            }
            return root;
        } catch (Exception e) {
            return OpsCacheReader.empty();
        }
    }

    /** Best-effort host metrics for the brief. Returns null when unavailable; never fails compose. */
    private static JsonObject collectHostSystem(Path serverDir) {
        try {
            String dir = serverDir != null ? serverDir.toAbsolutePath().normalize().toString() : ".";
            return HostMetricsCollector.collectSystemBasics(dir);
        } catch (Exception e) {
            return null;
        }
    }

    private static String sanitizeStateJson(String raw) {
        try {
            JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
            o.remove("password");
            o.remove("totp");
            o.remove("recovery");
            o.remove("auth");
            return REDACTABLE_GSON.toJson(o);
        } catch (Exception e) {
            return SupportRedactor.redactJsonText(raw);
        }
    }

    private static String buildModsList(JsonObject ops) {
        if (ops == null || !ops.has(OpsCacheSchema.RUNNING_MODS)) {
            return "";
        }
        JsonObject rm = ops.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
        if (!rm.has(OpsCacheSchema.RUNNING_MODS_MODS) || !rm.get(OpsCacheSchema.RUNNING_MODS_MODS).isJsonArray()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# id\tversion\tdisplay\n");
        for (var el : rm.getAsJsonArray(OpsCacheSchema.RUNNING_MODS_MODS)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject m = el.getAsJsonObject();
            String id = m.has("id") ? m.get("id").getAsString() : "?";
            String ver = m.has("version") ? m.get("version").getAsString() : "?";
            String name = m.has("display_name") ? m.get("display_name").getAsString()
                    : (m.has("name") ? m.get("name").getAsString() : "");
            sb.append(id).append('\t').append(ver).append('\t').append(name).append('\n');
        }
        return sb.toString();
    }

    /**
     * The chart history for the pack: the points from the store, cut to the last {@code minutes}, or all of
     * them when {@code minutes <= 0}. The whole history is streamed as text, never built as a JSON tree,
     * because on a busy server it can hold millions of points. Returns null when there is no history or it
     * cannot be written out.
     */
    private static String windowLiveHistory(LiveHistoryStore.FlushSnapshot snap, int minutes) {
        if (snap == null) {
            return null;
        }
        if (minutes > 0) {
            try {
                return windowedLiveHistory(snap, minutes);
            } catch (RuntimeException e) {
                // Fall through to the whole history.
            }
        }
        try {
            StringWriter text = new StringWriter();
            Runnable hook = beforeWholeHistoryWrite;
            if (hook != null) {
                hook.run();
            }
            LiveHistoryStore.writeTo(text, snap);
            return SupportRedactor.redactJsonText(text.toString());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Only the points at or after the cutoff, so the JSON built here stays small. */
    private static String windowedLiveHistory(LiveHistoryStore.FlushSnapshot snap, int minutes) {
        long cutoff = Instant.now().getEpochSecond() - (long) minutes * 60L;
        Map<String, List<LiveSeriesRetention.Point>> kept = new LinkedHashMap<>();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : snap.series().entrySet()) {
            List<LiveSeriesRetention.Point> recent = new ArrayList<>();
            for (LiveSeriesRetention.Point p : e.getValue()) {
                if (p.epochSec() >= cutoff) {
                    recent.add(p);
                }
            }
            kept.put(e.getKey(), recent);
        }
        JsonObject root = LiveHistoryStore.toJson(new LiveHistoryStore.FlushSnapshot(
                snap.schema(), snap.sampleIntervalSec(), snap.retentionHours(), snap.latest(), kept));
        JsonObject out = new JsonObject();
        out.addProperty("window_minutes", minutes);
        out.addProperty("cutoff_epoch", cutoff);
        for (String key : root.keySet()) {
            if (!"series".equals(key)) {
                out.add(key, root.get(key));
            }
        }
        out.add("series", root.get("series"));
        return SupportRedactor.redactJsonText(REDACTABLE_GSON.toJson(out));
    }

    static boolean shouldOmitHangForBudget(BudgetState budget, long hangBytes) {
        return budget == null || !budget.canFit(hangBytes);
    }
}
