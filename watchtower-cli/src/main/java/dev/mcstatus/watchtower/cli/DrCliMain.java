package dev.mcstatus.watchtower.cli;

import java.util.Locale;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ForensicsFindService;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.collect.mods.ModUpdateUndoService;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.report.dr.DrBundlePackager;
import dev.mcstatus.watchtower.core.report.DrLogAnchorFinder;
import dev.mcstatus.watchtower.core.report.dr.DrLogCorrelation;
import dev.mcstatus.watchtower.core.report.DrLogFileSelector;
import dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.core.report.crashpage.DrReportPage;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import dev.mcstatus.watchtower.core.report.engine.ReportPreset;
import dev.mcstatus.watchtower.core.report.ReportProgress;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Headless CLI entry point for disaster-recovery reports.
 */
public final class DrCliMain {

    static final String INTO_LIVE_REFUSAL = "The server is running (or WatchTower could not tell)."
            + " Stop it first, or run without --into-live.";

    private static final CliArgs FORENSICS = CliArgs.spec("forensics")
            .flag("--server", true, "Server folder")
            .flag("--out", true, "Where to write the result")
            .flag("--mode", true, "prefix | exact_package (find-package)")
            .flag("--no-nested", false, "Skip nested jars (find-class)")
            .positional("query")
            .build();

    private static final CliArgs LIST_UPDATES = CliArgs.spec("list-updates")
            .flag("--server", true, "Server folder")
            .positional("server_folder")
            .build();

    private static final CliArgs UNDO_LAST_UPDATE = CliArgs.spec("undo-last-update")
            .flag("--server", true, "Server folder")
            .flag("--force", false, "Restore even if a jar in mods/ was changed or removed by hand")
            .positional("server_folder")
            .build();

    private static final CliArgs UNDO_UPDATE = CliArgs.spec("undo-update")
            .flag("--server", true, "Server folder")
            .flag("--force", false, "Restore even if a jar in mods/ was changed or removed by hand")
            .positional("server_folder")
            .positional("id")
            .build();

    private DrCliMain() {
    }

    public static void main(String[] args) {
        CliConsole.install();
        int exit = run(args);
        System.exit(exit);
    }

    static int run(String[] args) {
        return run(args, ServerLiveness::probe);
    }

    static int run(String[] args, Function<Path, ServerLiveness.Liveness> probe) {
        // Before any command loads a rulebook, so the regex clock's INFO line never reaches the terminal.
        CliRuntime.quietRegexClock();
        if (args.length == 0 || isHelp(args[0])) {
            printUsage();
            return args.length == 0 ? CliExit.FAILED : CliExit.OK;
        }

        if ("dr".equalsIgnoreCase(args[0])) {
            return runDr(args, probe);
        }
        if ("report".equalsIgnoreCase(args[0])) {
            return runReport(args, probe);
        }
        if ("forensics".equalsIgnoreCase(args[0])) {
            return runForensics(args);
        }
        if ("list-updates".equalsIgnoreCase(args[0])) {
            return runListUpdates(args);
        }
        if ("undo-last-update".equalsIgnoreCase(args[0])) {
            return runUndoLastUpdate(args, probe);
        }
        if ("undo-update".equalsIgnoreCase(args[0])) {
            return runUndoUpdate(args, probe);
        }

        System.err.println("Unknown command: " + args[0]);
        printUsage();
        return CliExit.FAILED;
    }

    private static int runDr(String[] args, Function<Path, ServerLiveness.Liveness> probe) {
        DrOptions options;
        try {
            options = DrOptions.parse(args, 1);
        } catch (DrOptions.HelpRequested e) {
            printDrUsage();
            return CliExit.OK;
        } catch (CliUsageException e) {
            System.err.println(e.getMessage());
            System.err.println("Run with --help for the options.");
            return CliExit.USAGE;
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            printDrUsage();
            return CliExit.FAILED;
        }

        Path serverDir = Path.of(options.serverDir()).toAbsolutePath().normalize();
        if (!Files.isDirectory(serverDir)) {
            System.err.println("Server directory not found: " + serverDir);
            return CliExit.FAILED;
        }

        Path outDir = options.outputDir();
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            System.err.println("Cannot create output directory: " + outDir + " — " + e.getMessage());
            return CliExit.FAILED;
        }

        DatabaseRecords records = null;
        Path rawCopyDir = null;
        String recordsSource = DrBundlePackager.RECORDS_FILES;
        List<Path> rawStorageFiles = List.of();
        boolean stillRunning = false;
        if (RecordsSource.detect(serverDir) == RecordsSource.DATABASE) {
            DatabaseRecords.Result opened = DatabaseRecords.open(serverDir, cliJarDir());
            stillRunning = opened.serverLooksRunning();
            if (opened.records() != null) {
                records = opened.records();
                recordsSource = DrBundlePackager.RECORDS_DATABASE;
                rawStorageFiles = records.dbCopies();
            } else {
                System.err.println("Could not read watchtower.db (" + opened.failureReason()
                        + "). Using the JSON files on disk instead; they may be out of date.");
                recordsSource = DrBundlePackager.RECORDS_FILES_FALLBACK;
                try {
                    rawCopyDir = Files.createTempDirectory("watchtower-dr-raw-");
                    rawStorageFiles = copyRawDbFiles(serverDir, rawCopyDir);
                } catch (IOException e) {
                    System.err.println("Warning: could not copy the database files for the bundle — " + e.getMessage());
                }
            }
        }

        try {
            return runDrBundle(options, serverDir, outDir, recordsSource, rawStorageFiles, stillRunning,
                    probe.apply(serverDir));
        } finally {
            if (records != null) {
                records.close();
            }
            deleteRecursive(rawCopyDir);
        }
    }

    /**
     * Plain copies only: the server's database files are never opened here. The -wal goes first, which is
     * the safer order, but a checkpoint between the copies can still leave the pair out of step. For an exact copy
     * stop the server first, as the storage wiki says.
     */
    static List<Path> copyRawDbFiles(Path serverDir, Path destDir) throws IOException {
        Path db = WatchtowerFiles.database(serverDir);
        List<Path> copies = new ArrayList<>();
        for (Path original : List.of(Path.of(db + "-wal"), db, Path.of(db + "-shm"))) {
            if (Files.isRegularFile(original)) {
                Path copy = destDir.resolve(original.getFileName().toString());
                Files.copy(original, copy, StandardCopyOption.REPLACE_EXISTING);
                copies.add(copy);
            }
        }
        return copies;
    }

    /** The folder the running CLI jar sits in; the working folder when this is not running from a jar. */
    private static Path cliJarDir() {
        try {
            var source = DrCliMain.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                Path location = Path.of(source.getLocation().toURI());
                if (Files.isRegularFile(location) && location.getParent() != null) {
                    return location.getParent();
                }
            }
        } catch (Exception ignored) {
            // fall back to the working folder
        }
        return Path.of("").toAbsolutePath();
    }

    private static int runDrBundle(
            DrOptions options,
            Path serverDir,
            Path outDir,
            String recordsSource,
            List<Path> rawStorageFiles,
            boolean stillRunning,
            ServerLiveness.Liveness liveness) {
        DrLogAnchorFinder.AnchorSelection anchorSel = DrLogAnchorFinder.resolve(serverDir, options.minutes());
        List<String> preWarnings = new ArrayList<>();
        if (!anchorSel.anchor().found()) {
            preWarnings.add("No successful server start found in logs — using " + options.minutes()
                    + " minute fallback window.");
        }

        printRulebookLine(serverDir);
        System.out.println("Server: " + serverDir);
        if (options.zipFile() != null) {
            System.out.println("Output zip (host filesystem): " + options.zipFile());
        } else {
            System.out.println("Output directory (host filesystem): " + outDir);
            System.out.println("Zip file: watchtower-dr-bundle-<timestamp>.zip in that folder");
            if (options.outExplicit()) {
                System.out.println("  Download the zip from this path via SFTP or your panel — not from the Minecraft server folder.");
            }
        }
        if (anchorSel.anchor().found()) {
            System.out.println("Selection: since_last_successful_start (anchor: "
                    + anchorSel.anchor().anchorTime() + ")");
        } else {
            System.out.println("Selection: since_last_successful_start (anchor not found — "
                    + options.minutes() + "m fallback)");
        }
        for (String w : preWarnings) {
            System.out.println("Warning: " + w);
        }
        if (stillRunning) {
            System.out.println("The server looks like it is still running, so the database copy may be a few"
                    + " seconds behind. Stop the server for an exact copy.");
        }
        System.out.println();

        ReportConfig config;
        try {
            config = DrReportConfig.forServer(serverDir, options.minutes(), anchorSel.windowStart(), liveness);
        } catch (IOException e) {
            System.err.println("Failed to load report config: " + e.getMessage());
            return CliExit.FAILED;
        }

        Path workDir;
        try {
            workDir = Files.createTempDirectory("watchtower-dr-work-");
        } catch (IOException e) {
            System.err.println("Cannot create temp work directory: " + e.getMessage());
            return CliExit.FAILED;
        }

        try {
            // Switches come from the staged state here, because DatabaseRecords binds it first.
            CliRuntime runtime = CliRuntime.forServer(serverDir);
            ReportEngine.ReportResult result = ReportEngine.run(config, workDir, ReportProgress.NOOP,
                    runtime.findings().limitResolver(), runtime.pipeline());
            if (!result.success()) {
                System.err.println(result.message());
                return CliExit.FAILED;
            }

            DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, options.minutes());
            DrLogCorrelation.CorrelationResult correlation = DrLogCorrelation.correlate(selection);
            DrModListDiffAnalyzer.ModDiffResult modDiff = DrModListDiffAnalyzer.analyze(selection);

            JsonObject facts = result.facts();
            List<String> warnings = new ArrayList<>(preWarnings);
            Path zipPath = DrBundlePackager.resolveZipPath(outDir, options.zipFile());

            DrBundlePackager.enrichFacts(facts, selection, correlation, modDiff, zipPath, warnings,
                    runtime.findings().service(), runtime.findings().limitResolver());
            // Stated exception to the facts freeze: the DR bundle rewrites the stored facts file once the report is
            // on disk (this also covers its mod-diff and crash-loop analyzers). It is not a FactsContributor.
            DrBundlePackager.rewriteFacts(result.factsPath(), facts);

            DrBundlePackager.BundleResult bundle = DrBundlePackager.packageBundle(
                    outDir,
                    options.zipFile(),
                    serverDir,
                    result.factsPath(),
                    result.briefPath(),
                    facts,
                    selection,
                    correlation,
                    recordsSource,
                    rawStorageFiles,
                    RecordsSource.recoveryRequested(serverDir));

            try {
                CliFindings.write(outDir, result.findings(), result.findingsState());
            } catch (IOException e) {
                System.err.println("The bundle was written, but issues.json and advice.json could not be: "
                        + e.getMessage());
                System.out.println("Bundle: " + bundle.zipPath() + " ("
                        + ForensicsZipUtil.formatSize(bundle.sizeBytes()) + ")");
                printStorageNotice(System.out, rawStorageFiles);
                return CliExit.FAILED;
            }

            Path reportPath = null;
            String reportWarning = null;
            try {
                reportPath = DrReportPage.write(bundle.zipPath(), facts, serverDir, result.briefPath(), modDiff,
                        DrBundlePackager.formatCorrelationSummary(selection, correlation));
            } catch (IOException | RuntimeException e) {
                reportWarning = "Warning: the HTML report could not be written: " + e.getMessage();
            }
            System.out.println("DR report completed.");
            if (reportPath != null) {
                System.out.println("Report: " + reportPath);
                System.out.println("  Open this file first. It names the cause and the next steps.");
            } else {
                System.out.println(reportWarning);
            }
            System.out.println("Bundle: " + bundle.zipPath() + " (" + ForensicsZipUtil.formatSize(bundle.sizeBytes()) + ")");
            System.out.println("  Upload the zip to the WatchTower DR viewer for the full logs and mod tabs.");
            printStorageNotice(System.out, rawStorageFiles);
            for (String w : bundle.warnings()) {
                if (!warnings.contains(w)) {
                    System.out.println("Warning: " + w);
                }
            }
            System.out.println();
            System.out.print(DrBundlePackager.formatCorrelationSummary(selection, correlation));
            System.out.println();
            CliFindings.show(System.out, System.err, result);
            return CliExit.OK;
        } catch (IOException e) {
            System.err.println("Failed to create DR bundle: " + e.getMessage());
            return CliExit.FAILED;
        } finally {
            deleteRecursive(workDir);
        }
    }

    /** One plain line when the bundle carries raw database copies. Nothing when it does not. */
    static void printStorageNotice(java.io.PrintStream out, List<Path> rawStorageFiles) {
        if (rawStorageFiles != null && !rawStorageFiles.isEmpty()) {
            out.println(dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.outbound.dr_storage_cli",
                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values()));
        }
    }

    private static int runReport(String[] args, Function<Path, ServerLiveness.Liveness> probe) {
        ReportCliOptions options;
        try {
            options = ReportCliOptions.parse(args, 1);
        } catch (ReportCliOptions.HelpRequested e) {
            printReportUsage();
            return CliExit.OK;
        } catch (CliUsageException e) {
            return usageError(e, DrCliMain::printReportUsage);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            printReportUsage();
            return CliExit.FAILED;
        }

        Path serverDir = options.serverDir();
        if (!Files.isDirectory(serverDir)) {
            System.err.println("Server directory not found: " + serverDir);
            return CliExit.FAILED;
        }

        if (options.out() != null) {
            try {
                CliOutputPaths.refuseInsideMods(serverDir, options.out());
                CliOutputPaths.refuseLiveFolder(serverDir, options.out());
            } catch (CliUsageException e) {
                System.err.println(e.getMessage());
                return CliExit.USAGE;
            }
        }

        if (RecordsSource.detect(serverDir) == RecordsSource.DATABASE) {
            System.err.println("This server keeps its records in a database, so watchtower-cli report cannot run"
                    + " here. Use the dashboard, or run watchtower-cli dr for a recovery bundle.");
            return CliExit.USAGE;
        }

        boolean intoLive = options.intoLive();
        ServerLiveness.Liveness liveness = probe.apply(serverDir);
        Path reportDir;
        if (intoLive) {
            if (liveness != ServerLiveness.Liveness.STOPPED) {
                System.err.println(INTO_LIVE_REFUSAL);
                return CliExit.SERVER_STATE;
            }
            reportDir = WatchtowerFiles.reportDir(serverDir);
        } else {
            reportDir = options.out() != null
                    ? options.out()
                    : CliOutputPaths.reportDefault(serverDir, Clock.systemDefaultZone());
        }

        Path liveOpsCache = WatchtowerFiles.opsCache(serverDir);
        Path stateOverride = null;
        Path opsCopy = null;
        try {
            Files.createDirectories(reportDir);
            if (!intoLive) {
                stateOverride = reportDir.resolve(WatchtowerFiles.STATE_FILENAME);
                copyIfPresent(WatchtowerFiles.state(serverDir), stateOverride);
                // The engine writes incident stories to an ops cache. Give it a copy in the report folder.
                opsCopy = reportDir.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
                copyIfPresent(liveOpsCache, opsCopy);
            }
        } catch (IOException e) {
            System.err.println("Cannot create report directory: " + reportDir + " — " + e.getMessage());
            return CliExit.FAILED;
        }

        ReportConfig config;
        try {
            config = HeadlessReportConfig.forPreset(
                    serverDir,
                    options.preset(),
                    options.lookbackHours(),
                    options.incremental(),
                    stateOverride,
                    liveness);
            if (opsCopy != null) {
                config = ReportConfig.builder().from(config).opsCacheFile(opsCopy.toAbsolutePath().toString()).build();
            }
        } catch (IOException e) {
            System.err.println("Failed to load report config: " + e.getMessage());
            return CliExit.FAILED;
        }

        System.out.println("Server: " + serverDir);
        System.out.println("Preset: " + options.preset().name().toLowerCase(Locale.ROOT)
                + " (lookback " + config.lookbackHours() + "h, incremental=" + config.incremental() + ")");
        System.out.println("Report directory: " + reportDir);
        System.out.println(livenessLine(liveness));
        System.out.println();

        CliRuntime runtime = CliRuntime.forServer(serverDir,
                stateOverride != null ? stateOverride : WatchtowerFiles.state(serverDir));
        ReportEngine.ReportResult result = ReportEngine.run(config, reportDir, ReportProgress.NOOP,
                runtime.findings().limitResolver(), runtime.pipeline());
        if (!result.success()) {
            System.err.println(result.message());
            return CliExit.FAILED;
        }

        if (result.facts() != null) {
            try {
                Path opsCachePath = reportDir.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
                Path rollupsPath = intoLive
                        ? reportDir.resolve(WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME)
                        : WatchtowerFiles.performanceRollups(serverDir);
                Path statePath = Path.of(config.stateFile());
                OpsCacheWriter.reconcileFromFacts(
                        StorageHandles.opsStore(opsCachePath, statePath), statePath, rollupsPath, result.facts(),
                        config.lookbackHours(), runtime.findings().limitResolver());
            } catch (IOException e) {
                System.err.println("Warning: ops cache reconcile failed — " + e.getMessage());
            }
        }

        try {
            CliFindings.write(reportDir, result.findings(), result.findingsState());
        } catch (IOException e) {
            System.err.println("Cannot write issues.json and advice.json: " + e.getMessage());
            return CliExit.FAILED;
        }

        System.out.println("Report completed.");
        if (result.briefPath() != null) {
            System.out.println("Brief: " + result.briefPath());
        }
        if (result.factsPath() != null) {
            System.out.println("Facts: " + result.factsPath());
        }
        if (result.findingsState() == FindingsState.CHECKED) {
            System.out.println("Issues: " + reportDir.resolve(CliFindings.ISSUES_FILE));
        }
        if (result.findingsState() != FindingsState.FAILED) {
            System.out.println("Advice: " + reportDir.resolve(CliFindings.ADVICE_FILE));
        }
        System.out.println();
        CliFindings.show(System.out, System.err, result);
        if (options.preset() == ReportPreset.PANEL) {
            System.out.println();
            System.out.println("Panel cron example (daily 04:00):");
            System.out.println("  0 4 * * * cd " + serverDir + " && java -jar watchtower-cli.jar report --preset panel");
        }
        return CliExit.OK;
    }

    /** What the probe found, in words for the owner. */
    static String livenessLine(ServerLiveness.Liveness liveness) {
        return switch (liveness) {
            case RUNNING -> "Server running: yes";
            case STOPPED -> "Server running: no";
            case UNKNOWN -> dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.brief.java_unknown",
                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
        };
    }

    /** Copies {@code from} to {@code to} when it exists; the original is only read. */
    private static void copyIfPresent(Path from, Path to) throws IOException {
        if (Files.isRegularFile(from)) {
            SafeFiles.copy(from, to, Durability.NO_SYNC);
        }
    }

    private static void deleteRecursive(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** Prints the problem and the command's usage, and returns the usage exit code. */
    private static int usageError(CliUsageException e, Runnable usage) {
        System.err.println(e.getMessage());
        usage.run();
        return CliExit.USAGE;
    }

    private static boolean isHelp(String arg) {
        return "--help".equals(arg) || "-h".equals(arg) || "help".equalsIgnoreCase(arg);
    }

    private static void printUsage() {
        System.out.println("""
                Watchtower CLI — headless reports and offline mod recovery

                  java -jar watchtower-cli.jar dr [options]                         Disaster recovery bundle
                  java -jar watchtower-cli.jar report [options]                     Health report (live mode)
                  java -jar watchtower-cli.jar forensics <cmd>                      Mod forensics (find-class / find-package)
                  java -jar watchtower-cli.jar list-updates <server folder>         Recent WatchTower updates
                  java -jar watchtower-cli.jar undo-last-update <server folder>     Put back the last update's jars
                  java -jar watchtower-cli.jar undo-update <server folder> <id>     Put back one update's jars

                Run with --help on any command for details.
                """);
    }

    /** Says which rulebook this run reads: built-in and official copy. Reads only. */
    private static void printRulebookLine(Path serverDir) {
        System.out.println(rulebookLine(serverDir, dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath(),
                CliVersion.current()));
    }

    /**
     * The rulebook line for {@code serverDir}: the official copy is checked against {@code publicKeys} and its
     * WatchTower range against {@code jarVersion} (R15 D25, D33; a blank version skips the range check).
     */
    static String rulebookLine(Path serverDir, java.util.List<byte[]> publicKeys, String jarVersion) {
        try (java.io.InputStream builtin = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinResourceStream()) {
            return dev.mcstatus.watchtower.core.rulebook.RulebookSources.summaryLine(
                    dev.mcstatus.watchtower.core.rulebook.RulebookSources.load(serverDir, builtin, jarVersion,
                            publicKeys));
        } catch (IOException | RuntimeException e) {
            return "Rulebook: could not be read (" + e.getClass().getSimpleName() + ")";
        }
    }

    private static int runForensics(String[] args) {
        if (args.length < 2 || isHelp(args[1])) {
            printForensicsUsage();
            return args.length < 2 ? CliExit.FAILED : CliExit.OK;
        }
        String sub = args[1];
        CliArgs.Parsed parsed;
        try {
            parsed = FORENSICS.parse(Arrays.copyOfRange(args, 2, args.length));
        } catch (CliUsageException e) {
            return usageError(e, DrCliMain::printForensicsUsage);
        }
        if (parsed.help()) {
            printForensicsUsage();
            return CliExit.OK;
        }
        String server = parsed.has("--server") ? parsed.value("--server") : ".";
        String query = parsed.positionals().isEmpty() ? null : parsed.positionals().get(0);
        String mode = parsed.has("--mode") ? parsed.value("--mode") : "prefix";
        boolean includeNested = !parsed.has("--no-nested");
        String outArg = parsed.value("--out");
        if (query == null || query.isBlank()) {
            System.err.println("Missing class/package query");
            printForensicsUsage();
            return CliExit.FAILED;
        }
        Path serverDir = Path.of(server).toAbsolutePath().normalize();
        if (!Files.isDirectory(serverDir)) {
            System.err.println("Server directory not found: " + serverDir);
            return CliExit.FAILED;
        }
        Path outDir = outArg != null && !outArg.isBlank()
                ? Path.of(outArg).toAbsolutePath().normalize()
                : CliOutputPaths.forensicsDefault(serverDir, Clock.systemDefaultZone());
        try {
            CliOutputPaths.refuseInsideMods(serverDir, outDir);
            CliOutputPaths.refuseLiveFolder(serverDir, outDir);
        } catch (CliUsageException e) {
            System.err.println(e.getMessage());
            return CliExit.USAGE;
        }
        try {
            ReportConfig config = ReportConfig.builder()
                    .serverDir(serverDir.toString())
                    .modForensicsScan(true)
                    .build();
            Path modsDir = serverDir.resolve("mods");
            // The class index cache lives in the output folder, seeded from the server's copy, so the
            // server's own files stay untouched.
            Files.createDirectories(outDir);
            Path cache = outDir.resolve(WatchtowerFiles.FORENSICS_CACHE_FILENAME);
            copyIfPresent(WatchtowerFiles.forensicsCache(serverDir), cache);
            JsonArray mods = ModJarMetadataReader.listModsFromDir(serverDir.toString());
            JsonObject result;
            if ("find-class".equalsIgnoreCase(sub)) {
                result = ForensicsFindService.findClass(config, modsDir, mods, cache, query, includeNested);
            } else if ("find-package".equalsIgnoreCase(sub)) {
                result = ForensicsFindService.findPackage(config, modsDir, mods, cache, query, mode);
            } else {
                System.err.println("Unknown forensics command: " + sub);
                printForensicsUsage();
                return CliExit.FAILED;
            }
            SafeFiles.writeString(outDir.resolve("forensics-result.json"), result + System.lineSeparator(),
                    Durability.NO_SYNC);
            System.out.println(result);
            return CliExit.OK;
        } catch (IOException e) {
            System.err.println("Forensics failed: " + e.getMessage());
            return CliExit.FAILED;
        }
    }

    private static void printForensicsUsage() {
        System.out.println("""
                watchtower forensics — class/package owning-jar lookup

                  java -jar watchtower-cli.jar forensics find-class <ClassName> [--server <path>] [--no-nested] [--out <folder>]
                  java -jar watchtower-cli.jar forensics find-package <package> [--server <path>] [--mode prefix|exact_package] [--out <folder>]

                Files go to watchtower/cli/forensics-<time>/ in the server folder unless --out is given.
                The folder cannot be inside mods/.
                """);
    }

    private static int runListUpdates(String[] args) {
        CliArgs.Parsed parsed;
        try {
            parsed = LIST_UPDATES.parse(Arrays.copyOfRange(args, 1, args.length));
        } catch (CliUsageException e) {
            return usageError(e, DrCliMain::printUpdateUndoUsage);
        }
        if (parsed.help()) {
            printUpdateUndoUsage();
            return CliExit.OK;
        }
        Path serverDir = resolveServerFolder(parsed, 0);
        if (!Files.isDirectory(serverDir)) {
            System.err.println("Server directory not found: " + serverDir);
            return CliExit.FAILED;
        }
        List<ModUpdateUndoService.UpdateBatch> updates = ModUpdateUndoService.listUpdates(serverDir);
        if (updates.isEmpty()) {
            System.out.println("No WatchTower mod updates found in " + serverDir);
            return CliExit.OK;
        }
        System.out.println("Recent WatchTower updates (newest first):");
        Path modsDir = serverDir.resolve("mods");
        for (ModUpdateUndoService.UpdateBatch batch : updates) {
            int n = batch.records().size();
            boolean undone = true;
            for (ModMutateBackupStore.BackupRecord r : batch.records()) {
                String newJar = r.swapped_in_basename != null && !r.swapped_in_basename.isBlank()
                        ? r.swapped_in_basename : r.jar_basename;
                boolean oldBack = r.jar_basename != null && Files.isRegularFile(modsDir.resolve(r.jar_basename));
                boolean newGone = newJar == null || newJar.equals(r.jar_basename)
                        || !Files.isRegularFile(modsDir.resolve(newJar));
                if (!oldBack || !newGone) {
                    undone = false;
                    break;
                }
            }
            System.out.println();
            System.out.println(batch.id() + " \u00B7 " + formatBatchTime(batch.createdAt()) + " \u00B7 " + n + " mod"
                    + (n == 1 ? "" : "s") + (undone ? " (restored)" : ""));
            List<List<String>> rows = new java.util.ArrayList<>();
            for (ModMutateBackupStore.BackupRecord r : batch.records()) {
                String newJar = r.swapped_in_basename != null && !r.swapped_in_basename.isBlank()
                        ? r.swapped_in_basename : null;
                String name = r.mod_id != null && !r.mod_id.isBlank() ? r.mod_id : r.jar_basename;
                if (r.from_version != null && r.to_version != null) {
                    rows.add(java.util.Arrays.asList(name, r.from_version, r.to_version));
                } else if (newJar != null) {
                    rows.add(java.util.Arrays.asList(name, r.jar_basename, newJar));
                } else {
                    rows.add(java.util.Arrays.asList(name, null, null));
                }
            }
            for (String line : CliTable.render("  ", List.of("MOD", "FROM", "TO"), rows)) {
                System.out.println(line);
            }
        }
        return CliExit.OK;
    }

    private static String formatBatchTime(String iso) {
        try {
            return dev.mcstatus.watchtower.core.util.Times.pattern("d MMM HH:mm", java.util.Locale.ENGLISH)
                    .format(java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()));
        } catch (RuntimeException e) {
            return iso == null ? "" : iso;
        }
    }

    private static int runUndoLastUpdate(String[] args, Function<Path, ServerLiveness.Liveness> probe) {
        CliArgs.Parsed parsed;
        try {
            parsed = UNDO_LAST_UPDATE.parse(Arrays.copyOfRange(args, 1, args.length));
        } catch (CliUsageException e) {
            return usageError(e, DrCliMain::printUpdateUndoUsage);
        }
        if (parsed.help()) {
            printUpdateUndoUsage();
            return CliExit.OK;
        }
        Path serverDir = resolveServerFolder(parsed, 0);
        return executeCliUndo(serverDir, null, parsed.has("--force"), probe);
    }

    private static int runUndoUpdate(String[] args, Function<Path, ServerLiveness.Liveness> probe) {
        CliArgs.Parsed parsed;
        try {
            parsed = UNDO_UPDATE.parse(Arrays.copyOfRange(args, 1, args.length));
        } catch (CliUsageException e) {
            return usageError(e, DrCliMain::printUpdateUndoUsage);
        }
        if (parsed.help()) {
            printUpdateUndoUsage();
            return CliExit.OK;
        }
        Path serverDir;
        String id;
        if (parsed.has("--server") && parsed.positionals().size() == 1) {
            serverDir = Path.of(parsed.value("--server")).toAbsolutePath().normalize();
            id = parsed.positionals().get(0);
        } else {
            serverDir = resolveServerFolder(parsed, 0);
            id = parsed.positionals().size() >= 2 ? parsed.positionals().get(1) : null;
        }
        if (id == null || id.isBlank()) {
            System.err.println("Update id is required.");
            printUpdateUndoUsage();
            return CliExit.USAGE;
        }
        return executeCliUndo(serverDir, id, parsed.has("--force"), probe);
    }

    private static Path resolveServerFolder(CliArgs.Parsed parsed, int positionalIndex) {
        String raw = parsed.has("--server")
                ? parsed.value("--server")
                : (parsed.positionals().size() > positionalIndex ? parsed.positionals().get(positionalIndex) : ".");
        return Path.of(raw).toAbsolutePath().normalize();
    }

    private static int executeCliUndo(
            Path serverDir,
            String updateId,
            boolean force,
            Function<Path, ServerLiveness.Liveness> probe) {
        if (!Files.isDirectory(serverDir)) {
            System.err.println("Server directory not found: " + serverDir);
            return CliExit.FAILED;
        }
        if (!force && probe != null && probe.apply(serverDir) == ServerLiveness.Liveness.RUNNING) {
            System.err.println("The server appears to be running. Stop it first before undoing mod updates, or pass --force.");
            return CliExit.SERVER_STATE;
        }
        ModUpdateUndoService.UndoResult result = updateId == null
                ? ModUpdateUndoService.undoLast(serverDir, force)
                : ModUpdateUndoService.undoUpdate(serverDir, updateId, force);
        if (!result.ok()) {
            System.err.println("Undo stopped (" + (result.updateId() != null ? result.updateId() : "none") + "):");
            for (String m : result.mismatches()) {
                System.err.println("  - " + m);
            }
            if (result.mismatches().isEmpty() && result.error() != null) {
                System.err.println("  " + result.error());
            }
            if (!force && !result.mismatches().isEmpty()) {
                System.err.println("Nothing in mods/ was changed. Pass --force to put the backup jars back anyway.");
            }
            return CliExit.FAILED;
        }
        System.out.println("Restored update " + result.updateId());
        System.out.println();
        List<List<String>> rows = new java.util.ArrayList<>();
        for (ModUpdateUndoService.RestoredEntry e : result.restored()) {
            String name = e.modId() != null && !e.modId().isBlank() ? e.modId() : e.restoredJar();
            String removed = e.removedJar() != null && !e.removedJar().equals(e.restoredJar()) ? e.removedJar() : null;
            rows.add(java.util.Arrays.asList(name, removed, e.restoredJar()));
        }
        for (String line : CliTable.render("  ", List.of("MOD", "REMOVED", "PUT BACK"), rows)) {
            System.out.println(line);
        }
        return CliExit.OK;
    }

    private static void printUpdateUndoUsage() {
        System.out.println("""
                watchtower update undo — restore mods from WatchTower's mod backups

                  java -jar {jar} list-updates <server folder>
                  java -jar {jar} undo-last-update <server folder> [--force]
                  java -jar {jar} undo-update <server folder> <id> [--force]

                Options:
                  --server <path>   Server folder (same as passing <server folder>)
                  --force           Restore even if a jar in mods/ was changed or removed by hand
                  --help            Show this help
                """.replace("{jar}", cliJarName()));
    }

    private static void printReportUsage() {
        System.out.println("""
                watchtower report — headless health report

                  java -jar watchtower-cli.jar report --server /path/to/server --preset full

                Presets:
                  quick   6h lookback, incremental (post-incident)
                  full    24h lookback, full audit (default)
                  panel   24h lookback for panel cron (server may be stopped)

                Options:
                  --server <path>     Server directory (default: current directory)
                  --preset <name>     quick | full | panel (default: full)
                  --lookback <hours>  Override lookback hours (1–720)
                  --incremental       Force incremental window
                  --no-incremental    Force full window
                  --out <folder>      Where to write the report (default: watchtower/cli/report-<time>/
                                      in the server folder). Not inside mods/.
                  --into-live         Write into the server folder's own report files, as older versions did.
                                      Only when the server is stopped.
                  --help              Show this help

                By default the report never changes the server's own report, state or ops-cache files.

                Database servers: this command does not run there. Use the dashboard,
                or run the dr command for a recovery bundle.
                """);
    }

    private static void printDrUsage() {
        System.out.println("""
                ═══════════════════════════════════════════════════════════════
                  Watchtower DR — your server won't boot? Start here.
                ═══════════════════════════════════════════════════════════════

                STEP 1 — SSH into your game server and open a terminal

                  Go to your server's mods folder, then run:

                    cd /path/to/your/server/mods
                    java -jar {jar} dr

                STEP 2 — Upload the zip to the Watchtower DR viewer

                  You get ONE file: watchtower-dr-bundle-<timestamp>.zip
                  By default it lands in watchtower/dr/ inside the server folder.
                  Use --out <folder or .zip> to put it somewhere else (not inside mods/).

                ───────────────────────────────────────────────────────────────
                Panel won't let you save files?  Use --out on the HOST:

                    java -jar {jar} dr --out /tmp

                  /tmp = Linux temp folder on the same machine as SSH.
                  It is NOT inside your Minecraft server directory.
                  Download the zip from /tmp with SFTP or your panel file manager.

                  Windows host?  Try:  --out %TEMP%
                  Or pick any path:  --out ~/dr-bundle.zip

                ───────────────────────────────────────────────────────────────
                Options (only if you need them)

                  --server <path>   Server folder (auto when run from mods/)
                  --out <dir>       Write zip to this folder on the host
                  --out <file.zip>  Exact zip path on the host
                  --minutes <n>     Log fallback window in minutes (default 1440)
                  --help            Show this help

                Database servers: this also bundles one clean copy of watchtower.db (no
                -wal or -shm files) and reads the records from that copy. It never
                changes the records in your database.
                """.replace("{jar}", cliJarName()));
    }

    /** The name of the jar being run, so the help text matches the file the owner has. */
    static String cliJarName() {
        try {
            var source = DrCliMain.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                Path self = Path.of(source.getLocation().toURI());
                String name = self.getFileName() == null ? "" : self.getFileName().toString();
                if (name.endsWith(".jar")) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            // fall back to the version in the manifest
        }
        String version = DrCliMain.class.getPackage().getImplementationVersion();
        return version == null || version.isBlank() ? "watchtower-cli.jar" : "watchtower-cli-" + version + ".jar";
    }
}
