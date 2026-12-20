package dev.mcstatus.watchtower.core.report.dr;

import dev.mcstatus.watchtower.core.report.DrLogFileSelector;
import dev.mcstatus.watchtower.core.report.EvidencePrivacy;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactionRules;
import dev.mcstatus.watchtower.core.report.RulebookPackEntries;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import dev.mcstatus.watchtower.core.report.support.SupportBundlePackager;
import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import com.google.gson.JsonParser;
import com.google.gson.JsonElement;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.fs.SafeFiles;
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
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Packages DR facts, brief, and window-matched log files into a single upload zip.
 */
public final class DrBundlePackager {

    public static final int BUNDLE_VERSION = 1;
    public static final String RECORDS_DATABASE = "database";
    public static final String RECORDS_FILES = "files";
    public static final String RECORDS_FILES_FALLBACK = "files-fallback";
    /** The plain note that sits beside the raw database copies. */
    public static final String STORAGE_NOTE_ENTRY = "storage/NOT-REDACTED.txt";
    /** The most one archived log may grow to when gunzipped (gzip bomb guard). */
    static final long GZ_LOG_CAP_BYTES = 128L * 1024L * 1024L;
    private static final long SIZE_WARN_BYTES = 25L * 1024L * 1024L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private DrBundlePackager() {
    }

    public record BundleResult(
            Path zipPath,
            long sizeBytes,
            List<String> warnings,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation
    ) {
    }

    public static BundleResult packageBundle(
            Path outDir,
            Path serverDir,
            Path factsPath,
            Path briefPath,
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation
    ) throws IOException {
        return packageBundle(outDir, null, serverDir, factsPath, briefPath, facts, selection, correlation);
    }

    public static BundleResult packageBundle(
            Path outDir,
            Path zipPathOverride,
            Path serverDir,
            Path factsPath,
            Path briefPath,
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation
    ) throws IOException {
        return packageBundle(outDir, zipPathOverride, serverDir, factsPath, briefPath, facts, selection, correlation,
                RECORDS_FILES, List.of());
    }

    /**
     * Same, for a server whose records may sit in a database. {@code recordsSource} goes in the manifest
     * ({@code database}, {@code files} or {@code files-fallback}). Each of {@code rawStorageFiles} is zipped as
     * {@code storage/<file name>}; pass the database with its -wal and -shm together, never the db alone.
     */
    public static BundleResult packageBundle(
            Path outDir,
            Path zipPathOverride,
            Path serverDir,
            Path factsPath,
            Path briefPath,
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation,
            String recordsSource,
            List<Path> rawStorageFiles
    ) throws IOException {
        return packageBundle(outDir, zipPathOverride, serverDir, factsPath, briefPath, facts, selection, correlation,
                recordsSource, rawStorageFiles, null);
    }

    /**
     * Same, and {@code recoveryRequested} (restore, new or json, or null) is the STORAGE_RECOVERY word waiting for
     * the next restart. It goes in the manifest and the README only when set.
     */
    public static BundleResult packageBundle(
            Path outDir,
            Path zipPathOverride,
            Path serverDir,
            Path factsPath,
            Path briefPath,
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation,
            String recordsSource,
            List<Path> rawStorageFiles,
            String recoveryRequested
    ) throws IOException {
        Files.createDirectories(outDir);
        Path zipPath = resolveZipPath(outDir, zipPathOverride);
        if (zipPathOverride != null && zipPathOverride.getParent() != null) {
            Files.createDirectories(zipPathOverride.getParent());
        }

        String factsName = factsPath.getFileName().toString();
        String briefName = briefPath != null && Files.isRegularFile(briefPath)
                ? briefPath.getFileName().toString()
                : null;

        JsonObject manifest = buildManifest(selection, correlation, factsName, briefName, recordsSource,
                recoveryRequested);
        RulebookPackEntries.Pack rulebookPack = serverDir == null ? null
                : RulebookPackEntries.read(serverDir, StorageHandles.stateView(WatchtowerFiles.state(serverDir)));
        if (rulebookPack != null) {
            manifest.add("rulebook", rulebookPack.manifest());
        }

        List<String> warnings = new ArrayList<>();
        long projectedSize = estimateSize(factsPath, briefPath, selection);
        if (projectedSize > SIZE_WARN_BYTES) {
            warnings.add("Bundle size is large (" + ForensicsZipUtil.formatSize(projectedSize)
                    + ") — upload may be slow, but all window-matched files are included.");
        }

        boolean hasStorage = rawStorageFiles != null && !rawStorageFiles.isEmpty();
        // Names stay as they are: the DR command has no "hide player names" switch. UUIDs still redact.
        try (RedactingWriter w = new RedactingWriter(zipPath, RedactionRules.standard(), PlayerTokens.keepNames(),
                List.of())) {
            w.addJson("manifest.json", manifest);
            addJsonOrText(w, factsName, factsPath);
            if (briefName != null) {
                w.addStream(briefName, briefPath);
            }
            for (DrLogFileSelector.SelectedLogFile f : allFiles(selection)) {
                if (f.zipEntryPath().endsWith(".log.gz")) {
                    w.addGzipLog(f.zipEntryPath(), f.sourcePath(), GZ_LOG_CAP_BYTES);
                } else {
                    w.addStream(f.zipEntryPath(), f.sourcePath());
                }
            }
            if (RECORDS_DATABASE.equals(recordsSource)) {
                addIncidentsEntries(w, serverDir);
            } else {
                addIncidentFiles(w, serverDir);
            }
            if (rulebookPack != null) {
                for (SupportBundlePackager.ExtraEntry e : rulebookPack.files()) {
                    w.addPublicFile(e.zipName(), e.filePath());
                }
            }
            if (hasStorage) {
                List<String> names = new ArrayList<>();
                for (Path raw : rawStorageFiles) {
                    w.addRaw("storage/" + raw.getFileName(), raw);
                    names.add("storage/" + raw.getFileName());
                }
                w.addText(STORAGE_NOTE_ENTRY, RulebookText.say("text.outbound.dr_storage_not_redacted",
                        RulebookText.values("files", String.join("\n", names))));
            }
            w.addText("README.txt", readmeText(recoveryRequested, hasStorage));
            w.commit();
        }

        long size = Files.size(zipPath);
        if (size > SIZE_WARN_BYTES && warnings.isEmpty()) {
            warnings.add("Bundle size is " + ForensicsZipUtil.formatSize(size) + ".");
        }

        return new BundleResult(zipPath, size, warnings, selection, correlation);
    }

    public static Path resolveZipPath(Path outDir, Path zipPathOverride) {
        if (zipPathOverride != null) {
            return zipPathOverride.toAbsolutePath().normalize();
        }
        String timestamp = ZonedDateTime.now(Times.displayZone())
                .format(Times.pattern("yyyy-MM-dd_HH-mm-ss"));
        return outDir.resolve("watchtower-dr-bundle-" + timestamp + ".zip").toAbsolutePath().normalize();
    }

    public static void enrichFacts(
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation,
            DrModListDiffAnalyzer.ModDiffResult modDiff,
            Path bundlePath,
            List<String> warnings
    ) {
        enrichFacts(facts, selection, correlation, modDiff, bundlePath, warnings, null, null);
    }

    /**
     * Same, with the rulebook the DR command runs ({@code null}: the installed one) and its limits ({@code null}: the
     * book's), handed to the mod-diff and crash-loop analyzers (R15b D5), so the command's own switches and local
     * rules decide their rows.
     */
    public static void enrichFacts(
            JsonObject facts,
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation,
            DrModListDiffAnalyzer.ModDiffResult modDiff,
            Path bundlePath,
            List<String> warnings,
            RulebookService rulebook,
            LimitResolver limits
    ) {
        if (facts == null) {
            return;
        }
        JsonObject meta = facts.has("meta") && facts.get("meta").isJsonObject()
                ? facts.getAsJsonObject("meta")
                : new JsonObject();
        JsonObject drBundle = new JsonObject();
        drBundle.addProperty("bundle_version", BUNDLE_VERSION);
        drBundle.addProperty("selection_policy", selection.selectionPolicy());
        drBundle.addProperty("fallback_minutes", selection.fallbackMinutes());
        drBundle.addProperty("window_start", selection.windowStart().toString());
        drBundle.addProperty("anchor_status", selection.anchorStatus().name());
        if (selection.anchor().found()) {
            JsonObject anchorJson = new JsonObject();
            anchorJson.addProperty("found", true);
            anchorJson.addProperty("time", selection.anchor().anchorTime().toString());
            anchorJson.addProperty("file", selection.anchor().zipEntryPath());
            anchorJson.addProperty("line", selection.anchor().line());
            if (selection.anchor().quote() != null) {
                anchorJson.addProperty("quote", selection.anchor().quote());
            }
            drBundle.add("anchor", anchorJson);
        } else {
            JsonObject anchorJson = new JsonObject();
            anchorJson.addProperty("found", false);
            drBundle.add("anchor", anchorJson);
        }
        if (bundlePath != null) {
            drBundle.addProperty("bundle_file", bundlePath.getFileName().toString());
        }
        JsonObject counts = new JsonObject();
        counts.addProperty("regular", selection.regular().size());
        counts.addProperty("debug", selection.debug().size());
        counts.addProperty("crash", selection.crash().size());
        drBundle.add("file_counts", counts);
        meta.add("dr_bundle", drBundle);
        facts.add("meta", meta);

        JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional")
                : new JsonObject();
        optional.add("dr_log_files", logFilesJson(selection));
        optional.add("dr_log_correlation", DrLogCorrelation.toJsonArray(correlation));
        facts.add("optional", optional);

        JsonArray cw = meta.has("collection_warnings") && meta.get("collection_warnings").isJsonArray()
                ? meta.getAsJsonArray("collection_warnings")
                : new JsonArray();
        for (String w : warnings) {
            cw.add(w);
        }
        for (String w : correlation.warnings()) {
            cw.add(w);
        }
        if (selection.crash().isEmpty()) {
            boolean anyLogsOnly = correlation.attempts().stream()
                    .anyMatch(a -> a.status() == DrLogCorrelation.CorrelationStatus.logs_only && a.failureSignals());
            if (anyLogsOnly) {
                cw.add("Some restart attempts have log failures but no crash report in the bundle window.");
            }
        }
        meta.add("collection_warnings", cw);

        DrModListDiffAnalyzer.applyToFacts(facts, modDiff, selection.anchor(), rulebook, limits);
        enrichModLoadEvidence(facts, selection);
        DrCrashLoopAnalyzer.applyToFacts(facts, correlation, selection, rulebook, limits);
    }

    private static void enrichModLoadEvidence(JsonObject facts, DrLogFileSelector.DrLogSelection selection) {
        if (!facts.has("issues") || !facts.get("issues").isJsonArray()) {
            return;
        }
        JsonObject failureEv = null;
        List<DrLogFileSelector.SelectedLogFile> regular = selection.regular();
        if (!regular.isEmpty()) {
            DrLogFileSelector.SelectedLogFile last = regular.get(regular.size() - 1);
            failureEv = DrCrashLoopAnalyzer.findFirstFailureLine(last.sourcePath(), last.zipEntryPath(),
                    DrCrashLoopAnalyzer.meta(facts));
        }
        if (failureEv == null) {
            return;
        }
        for (var el : facts.getAsJsonArray("issues")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject issue = el.getAsJsonObject();
            String id = issue.has("id") ? issue.get("id").getAsString() : "";
            if ("issue.mod.load-failed".equals(id) && !issue.has("evidence")) {
                JsonArray ev = new JsonArray();
                ev.add(failureEv);
                issue.add("evidence", ev);
            }
        }
    }

    public static void rewriteFacts(Path factsPath, JsonObject facts) throws IOException {
        SafeFiles.writeString(factsPath, GSON.toJson(facts) + System.lineSeparator());
    }

    public static String formatCorrelationSummary(
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US,
                "Bundle (since last start, %dm cap): %d regular, %d debug, %d crash files%n",
                selection.fallbackMinutes(),
                selection.regular().size(),
                selection.debug().size(),
                selection.crash().size()));
        for (DrLogCorrelation.AttemptCorrelation a : correlation.attempts()) {
            String timeShort = a.startedAt().length() >= 16 ? a.startedAt().substring(11, 16) : a.startedAt();
            sb.append("  Attempt #").append(a.attempt()).append(' ').append(timeShort).append("  ");
            if (!a.regularLogs().isEmpty()) {
                sb.append("logs ");
            }
            if (!a.debugLogs().isEmpty()) {
                sb.append("+ debug ");
            }
            if (!a.crashReports().isEmpty()) {
                sb.append("+ crash ");
            }
            sb.append(switch (a.status()) {
                case complete -> "✓";
                case logs_only -> "⚠ no crash report";
                case crash_only -> "⚠ crash only";
                case mismatch -> "⚠ timestamp mismatch";
            });
            sb.append(System.lineSeparator());
        }
        return sb.toString();
    }

    private static JsonArray logFilesJson(DrLogFileSelector.DrLogSelection selection) {
        JsonArray arr = new JsonArray();
        for (DrLogFileSelector.SelectedLogFile f : allFiles(selection)) {
            JsonObject o = new JsonObject();
            o.addProperty("path", f.zipEntryPath());
            o.addProperty("category", f.category());
            o.addProperty("mtime", Instant.ofEpochSecond(f.mtimeEpochSec()).toString());
            try {
                o.addProperty("size_bytes", Files.size(f.sourcePath()));
            } catch (IOException ignored) {
            }
            arr.add(o);
        }
        return arr;
    }

    private static List<DrLogFileSelector.SelectedLogFile> allFiles(DrLogFileSelector.DrLogSelection s) {
        List<DrLogFileSelector.SelectedLogFile> all = new ArrayList<>();
        all.addAll(s.regular());
        all.addAll(s.debug());
        all.addAll(s.crash());
        return all;
    }

    private static JsonObject buildManifest(
            DrLogFileSelector.DrLogSelection selection,
            DrLogCorrelation.CorrelationResult correlation,
            String factsName,
            String briefName,
            String recordsSource,
            String recoveryRequested
    ) {
        JsonObject m = new JsonObject();
        m.addProperty("bundle_version", BUNDLE_VERSION);
        m.addProperty("report_mode", "dr");
        m.addProperty("fallback_minutes", selection.fallbackMinutes());
        m.addProperty("window_start", selection.windowStart().toString());
        m.addProperty("selection_policy", selection.selectionPolicy());
        m.addProperty("anchor_status", selection.anchorStatus().name());
        if (selection.anchor().found()) {
            JsonObject anchorJson = new JsonObject();
            anchorJson.addProperty("found", true);
            anchorJson.addProperty("time", selection.anchor().anchorTime().toString());
            anchorJson.addProperty("file", selection.anchor().zipEntryPath());
            anchorJson.addProperty("line", selection.anchor().line());
            m.add("anchor", anchorJson);
        }
        m.addProperty("records_source", recordsSource == null ? RECORDS_FILES : recordsSource);
        if (recoveryRequested != null) {
            m.addProperty("storage_recovery_requested", recoveryRequested);
        }
        m.addProperty("facts", factsName);
        if (briefName != null) {
            m.addProperty("brief", briefName);
        }
        JsonObject counts = new JsonObject();
        counts.addProperty("regular", selection.regular().size());
        counts.addProperty("debug", selection.debug().size());
        counts.addProperty("crash", selection.crash().size());
        m.add("file_counts", counts);
        m.add("sessions", DrLogCorrelation.toJsonArray(correlation));
        EvidencePrivacy.DR_REDACTED.write(m);
        return m;
    }

    private static long estimateSize(Path factsPath, Path briefPath, DrLogFileSelector.DrLogSelection selection)
            throws IOException {
        long total = Files.size(factsPath);
        if (briefPath != null && Files.isRegularFile(briefPath)) {
            total += Files.size(briefPath);
        }
        for (DrLogFileSelector.SelectedLogFile f : allFiles(selection)) {
            total += Files.size(f.sourcePath());
        }
        return total;
    }

    private static void addIncidentsEntries(RedactingWriter w, Path serverDir) throws IOException {
        if (serverDir == null) {
            return;
        }
        IncidentStore store = StorageHandles.incidentStore(WatchtowerFiles.incidentsDir(serverDir));
        for (JsonObject summary : store.listSummaries(Integer.MAX_VALUE)) {
            if (!summary.has("id") || summary.get("id").isJsonNull()) {
                continue;
            }
            String id = summary.get("id").getAsString();
            JsonObject full;
            try {
                full = store.load(id);
            } catch (RuntimeException e) {
                continue;
            }
            if (full != null) {
                w.addJson("incidents/" + id + ".json", full);
            }
        }
    }

    /** Files mode: every incident file goes in, readable or not, with its secrets redacted like the rest. */
    private static void addIncidentFiles(RedactingWriter w, Path serverDir) throws IOException {
        if (serverDir == null) {
            return;
        }
        Path incidentsDir = WatchtowerFiles.incidentsDir(serverDir);
        if (!Files.isDirectory(incidentsDir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(incidentsDir)) {
            for (Path incident : stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted((a, b) -> b.getFileName().compareTo(a.getFileName()))
                    .toList()) {
                addJsonOrText(w, "incidents/" + incident.getFileName(), incident);
            }
        }
    }

    /** A JSON file goes in as parsed JSON (key-aware redaction); anything else as text. */
    private static void addJsonOrText(RedactingWriter w, String entry, Path file) throws IOException {
        JsonElement parsed = null;
        if (Files.size(file) > RedactingWriter.MAX_TEXT_CHARS) {
            w.addStream(entry, file);
            return;
        }
        try {
            parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
        } catch (RuntimeException | java.nio.charset.CharacterCodingException e) {
            // not JSON: the text pass below covers it
        }
        if (parsed != null && (parsed.isJsonObject() || parsed.isJsonArray())) {
            w.addJson(entry, parsed);
        } else {
            w.addStream(entry, file);
        }
    }

    private static String readmeText(String recoveryRequested, boolean hasStorage) {
        String recoveryLine = recoveryRequested == null ? "" : "A recovery (" + recoveryRequested
                + ") was requested and runs at the next restart"
                + (hasStorage ? "; the database in storage/ is the state before it." : ".") + "\n";
        return """
                Watchtower DR bundle
                ====================
                Upload this zip to the Watchtower DR cloud viewer (one file — facts, brief, and logs).

                Generated by: watchtower-cli dr
                Includes the incidents (auto + manual lag pins), and on a database server the raw database files under storage/.
                """ + recoveryLine + "\n" + EvidencePrivacy.DR_REDACTED.readmeParagraph() + "\n";
    }
}
