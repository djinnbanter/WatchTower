package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.report.EvidencePrivacy;
import dev.mcstatus.watchtower.core.report.ForensicsZipUtil;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactionRules;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector;
import dev.mcstatus.watchtower.core.util.Times;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.PreMigrateBackups;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;

/**
 * Packages a support zip: manifest v4, recipe, environment, facts/brief, ops, extras.
 */
public final class SupportBundlePackager {
    public static final int BUNDLE_VERSION = 4;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** How an extra entry goes into the zip. */
    public enum Mode {
        /** Small text built in memory. */
        TEXT,
        /** A signed rulebook file, copied as it is. */
        PUBLIC_FILE,
        /** A file streamed from disk; the last {@code maxBytes} are kept. */
        STREAM_TAIL,
        /** A file streamed from disk; the first {@code maxBytes} are kept. */
        STREAM_HEAD,
        /** A gzip log, unpacked up to {@code maxBytes}. */
        GZIP,
        /** A gzip log where the newest {@code tailLines} lines are kept (at most {@code maxBytes} of them). */
        GZIP_TAIL
    }

    public record ExtraEntry(String zipName, Path filePath, String textContent, Mode mode, long maxBytes,
                             long tailLines) {
        public ExtraEntry(String zipName, Path filePath, String textContent, Mode mode, long maxBytes) {
            this(zipName, filePath, textContent, mode, maxBytes, 0L);
        }

        public ExtraEntry(String zipName, Path filePath, String textContent) {
            this(zipName, filePath, textContent, filePath != null ? Mode.PUBLIC_FILE : Mode.TEXT, Long.MAX_VALUE);
        }

        public static ExtraEntry file(String zipName, Path filePath) {
            return new ExtraEntry(zipName, filePath, null);
        }

        public static ExtraEntry text(String zipName, String text) {
            return new ExtraEntry(zipName, null, text);
        }

        /** A file the writer reads from disk and redacts line by line. */
        public static ExtraEntry stream(SupportEvidenceCollector.EvidenceStream s) {
            Mode m = s.gzip() ? (s.tailLines() > 0 ? Mode.GZIP_TAIL : Mode.GZIP)
                    : (s.head() ? Mode.STREAM_HEAD : Mode.STREAM_TAIL);
            return new ExtraEntry(s.zipName(), s.path(), null, m, s.maxBytes(), s.tailLines());
        }

        /** What the pack will read for this entry, for the free-space check. */
        long plannedBytes() {
            try {
                switch (mode) {
                    case TEXT:
                        return textContent == null ? 0L : (long) textContent.length() * 2L;
                    case PUBLIC_FILE:
                        return filePath != null && Files.isRegularFile(filePath) ? Files.size(filePath) : 0L;
                    case GZIP:
                    case GZIP_TAIL: {
                        long size = Files.size(filePath);
                        if (maxBytes != Long.MAX_VALUE) {
                            return maxBytes;
                        }
                        return size > Long.MAX_VALUE / SupportEvidenceCollector.GZIP_GUESS_FACTOR
                                ? Long.MAX_VALUE : size * SupportEvidenceCollector.GZIP_GUESS_FACTOR;
                    }
                    default:
                        return Math.min(Files.size(filePath), maxBytes);
                }
            } catch (IOException e) {
                return 0L;
            }
        }
    }

    /**
     * Everything the zip is built from, as text. A null text leaves that entry out.
     * {@code opsJson} is already redacted. {@code rollupsZipName} is the file name under {@code performance/}.
     * {@code recordsSource} is {@code "database"}, {@code "files"} or {@code "memory"}.
     */
    public record PackageRequest(
            Path outDir,
            String factsJson,
            String briefText,
            String opsJson,
            String rollupsJson,
            String rollupsZipName,
            List<ExtraEntry> extras,
            boolean composed,
            SupportComposeOptions options,
            JsonObject environment,
            JsonArray evidenceFiles,
            JsonArray omissions,
            String zipTimestamp,
            JsonObject qualityGate,
            String recordsSource,
            JsonObject rulebook,
            PlayerTokens players,
            Collection<String> modIds
    ) {
        /** Player names kept, no mod ids to protect. */
        public PackageRequest(Path outDir, String factsJson, String briefText, String opsJson, String rollupsJson,
                              String rollupsZipName, List<ExtraEntry> extras, boolean composed,
                              SupportComposeOptions options, JsonObject environment, JsonArray evidenceFiles,
                              JsonArray omissions, String zipTimestamp, JsonObject qualityGate,
                              String recordsSource, JsonObject rulebook) {
            this(outDir, factsJson, briefText, opsJson, rollupsJson, rollupsZipName, extras, composed, options,
                    environment, evidenceFiles, omissions, zipTimestamp, qualityGate, recordsSource, rulebook,
                    null, null);
        }

        /** Without a rulebook entry in the manifest. */
        public PackageRequest(Path outDir, String factsJson, String briefText, String opsJson, String rollupsJson,
                              String rollupsZipName, List<ExtraEntry> extras, boolean composed,
                              SupportComposeOptions options, JsonObject environment, JsonArray evidenceFiles,
                              JsonArray omissions, String zipTimestamp, JsonObject qualityGate,
                              String recordsSource) {
            this(outDir, factsJson, briefText, opsJson, rollupsJson, rollupsZipName, extras, composed, options,
                    environment, evidenceFiles, omissions, zipTimestamp, qualityGate, recordsSource, null, null, null);
        }
    }

    private SupportBundlePackager() {
    }

    public record BundleResult(Path zipPath, long sizeBytes) {
    }

    /** Test seam: runs after every entry is added and before the zip is written. */
    static volatile Runnable beforeCommitHook;

    /** Test seam: usable bytes on the volume that holds a path. */
    static volatile java.util.function.ToLongFunction<Path> usableSpace = dir -> {
        try {
            return Files.getFileStore(dir).getUsableSpace();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    };

    /** Spare room kept beyond the pack's own size, in bytes. */
    static final long DISK_MARGIN_BYTES = 16L * 1024 * 1024;

    /**
     * Stops before anything is written when the disk cannot hold the pack. The pack takes room twice while it is
     * built: the redacted copies in the spool, then the zip.
     */
    private static void requireRoom(Path outDir, PackageRequest req, boolean hasOps, boolean hasRollups)
            throws IOException {
        long planned = 0L;
        planned = saturatingAdd(planned, 2L * length(req.factsJson()));
        planned = saturatingAdd(planned, 2L * length(req.briefText()));
        if (hasOps) {
            planned = saturatingAdd(planned, 2L * length(req.opsJson()));
        }
        if (hasRollups) {
            planned = saturatingAdd(planned, 2L * length(req.rollupsJson()));
        }
        if (req.extras() != null) {
            for (ExtraEntry e : req.extras()) {
                if (e != null && e.zipName() != null) {
                    planned = saturatingAdd(planned, e.plannedBytes());
                }
            }
        }
        long need = saturatingAdd(saturatingAdd(planned, planned), DISK_MARGIN_BYTES);
        long free = usableSpace.applyAsLong(outDir);
        if (free < need) {
            throw new IOException(RulebookText.say("text.outbound.pack_low_disk", RulebookText.values(
                    "need", ForensicsZipUtil.formatSize(need), "free", ForensicsZipUtil.formatSize(free))));
        }
    }

    private static long length(String s) {
        return s == null ? 0L : s.length();
    }

    private static long saturatingAdd(long a, long b) {
        long r = a + b;
        return r < 0 ? Long.MAX_VALUE : r;
    }

    public static BundleResult packageSupportBundle(PackageRequest req) throws IOException {
        Path outDir = req.outDir();
        Files.createDirectories(outDir);
        String timestamp = req.zipTimestamp() != null && !req.zipTimestamp().isBlank()
                ? req.zipTimestamp()
                : ZonedDateTime.now(Times.displayZone())
                .format(Times.pattern("yyyy-MM-dd_HH-mm-ss_SSS"));
        Path zipPath = outDir.resolve("watchtower-support-" + timestamp + ".zip");

        String factsName = req.factsJson() != null ? ReportNames.factsName("support-" + timestamp) : null;
        String briefName = req.briefText() != null ? ReportNames.briefName("support-" + timestamp) : null;
        boolean hasOpsCache = req.opsJson() != null;
        String opsName = hasOpsCache ? WatchtowerFiles.OPS_ZIP_ENTRY : null;
        boolean hasRollups = req.rollupsJson() != null && req.rollupsZipName() != null;
        String rollupsName = hasRollups ? req.rollupsZipName() : null;
        SupportComposeOptions options = req.options() != null ? req.options() : SupportComposeOptions.quickDefaults();

        JsonObject manifest = buildManifest(
                factsName, briefName, opsName, rollupsName, req.composed(), options,
                req.evidenceFiles(), req.omissions(), req.qualityGate(), req.recordsSource(), req.rulebook());

        requireRoom(outDir, req, hasOpsCache, hasRollups);

        PlayerTokens players = req.players() != null ? req.players() : PlayerTokens.keepNames();
        Collection<String> modIds = req.modIds() != null ? req.modIds() : List.of();
        // Nothing reaches the zip except through the writer: every entry is redacted by the same rules, and the
        // zip is written once, at commit. A throw before commit leaves no zip and the spool is removed.
        try (RedactingWriter w = new RedactingWriter(zipPath, RedactionRules.standard(), players, modIds)) {
            w.addJsonText("manifest.json", GSON.toJson(manifest));
            w.addJsonText("builder-options.json", options.toPrettyJson());
            if (req.environment() != null) {
                w.addJsonText("environment.json", GSON.toJson(req.environment()));
            }
            if (options.category() != null && !options.category().isBlank()
                    || options.note() != null && !options.note().isBlank()) {
                w.addText("PROBLEM.txt", problemText(options));
            }
            if (factsName != null) {
                w.addJsonText("report/" + factsName, req.factsJson());
            }
            if (briefName != null) {
                w.addText("report/" + briefName, req.briefText());
            }
            if (hasOpsCache) {
                w.addJsonText("watchtower/" + opsName, req.opsJson());
            }
            if (hasRollups && options.includeRollups()) {
                w.addJsonText("performance/" + rollupsName, req.rollupsJson());
            }
            if (req.extras() != null) {
                for (ExtraEntry extra : req.extras()) {
                    if (extra == null || extra.zipName() == null || extra.zipName().isBlank()) {
                        continue;
                    }
                    // A database copy kept from before a migration holds every private record. It never goes in a pack.
                    if (extra.zipName().contains("backups/pre-migrate-")
                            || (extra.filePath() != null && PreMigrateBackups.isPreMigrate(extra.filePath()))) {
                        continue;
                    }
                    switch (extra.mode()) {
                        case PUBLIC_FILE:
                            if (extra.filePath() != null && Files.isRegularFile(extra.filePath())) {
                                w.addPublicFile(extra.zipName(), extra.filePath());
                            }
                            break;
                        case STREAM_TAIL:
                            w.addStream(extra.zipName(), extra.filePath(), extra.maxBytes());
                            break;
                        case STREAM_HEAD:
                            w.addStreamHead(extra.zipName(), extra.filePath(), extra.maxBytes());
                            break;
                        case GZIP:
                            w.addGzipLog(extra.zipName(), extra.filePath(), extra.maxBytes());
                            break;
                        case GZIP_TAIL:
                            w.addGzipLogTail(extra.zipName(), extra.filePath(), extra.tailLines(), extra.maxBytes());
                            break;
                        default:
                            if (extra.textContent() != null) {
                                if (extra.zipName().endsWith(".json")) {
                                    w.addJsonText(extra.zipName(), extra.textContent());
                                } else {
                                    w.addText(extra.zipName(), extra.textContent());
                                }
                            }
                            break;
                    }
                }
            }
            w.addText("README.txt", readmeText(factsName != null, hasOpsCache, req.composed(), options));
            Runnable hook = beforeCommitHook;
            if (hook != null) {
                hook.run();
            }
            w.commit();
        }

        return new BundleResult(zipPath, Files.size(zipPath));
    }

    private static String problemText(SupportComposeOptions options) {
        StringBuilder sb = new StringBuilder();
        sb.append(RulebookText.say("text.common.support_problem_title", RulebookText.values())).append("\n");
        sb.append("===================================\n\n");
        if (options.category() != null && !options.category().isBlank()) {
            sb.append("Category: ").append(options.category()).append("\n");
        }
        if (options.note() != null && !options.note().isBlank()) {
            sb.append("\n").append(options.note().trim()).append("\n");
        }
        return sb.toString();
    }

    private static JsonObject buildManifest(
            String factsName,
            String briefName,
            String opsCacheName,
            String rollupsName,
            boolean composed,
            SupportComposeOptions options,
            JsonArray evidenceFiles,
            JsonArray omissions,
            JsonObject qualityGate,
            String recordsSource,
            JsonObject rulebook
    ) {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("bundle_version", BUNDLE_VERSION);
        manifest.addProperty("report_mode", composed ? "support_compose" : "support");
        manifest.addProperty("generated_at", ZonedDateTime.now(ZoneId.systemDefault()).toString());
        manifest.addProperty("composed_from_continuous", composed);
        manifest.addProperty("redaction", true);
        EvidencePrivacy.REDACTED.write(manifest);
        manifest.addProperty("preset", options.preset().name());
        if (options.category() != null && !options.category().isBlank()) {
            manifest.addProperty("category", options.category());
        }
        JsonObject caps = new JsonObject();
        caps.addProperty("log_tail_lines", options.logTailLines());
        caps.addProperty("max_log_bytes_total", options.maxLogBytesTotal());
        caps.addProperty("max_spark_bytes", options.maxSparkBytes());
        caps.addProperty("max_zip_evidence_bytes", options.maxZipEvidenceBytes());
        caps.addProperty("soft_budget_bytes", SupportComposeOptions.SOFT_BUDGET_BYTES);
        caps.addProperty("hard_budget_bytes", SupportComposeOptions.HARD_BUDGET_BYTES);
        manifest.add("caps", caps);
        if (options.isUncapped()) {
            manifest.addProperty("uncapped", true);
        }
        manifest.addProperty("player_names_hidden", options.hidePlayerNames());
        if (factsName != null) {
            manifest.addProperty("facts", "report/" + factsName);
        }
        if (briefName != null) {
            manifest.addProperty("brief", "report/" + briefName);
        }
        if (opsCacheName != null) {
            manifest.addProperty("ops_cache", "watchtower/" + opsCacheName);
        }
        if (rollupsName != null && options.includeRollups()) {
            manifest.addProperty("performance_rollups", "performance/" + rollupsName);
        }
        manifest.add("evidence", evidenceFiles != null ? evidenceFiles : new JsonArray());
        manifest.add("omissions", omissions != null ? omissions : new JsonArray());
        if (qualityGate != null) {
            manifest.add("quality_gate", qualityGate);
        }
        if (recordsSource != null) {
            manifest.addProperty("records_source", recordsSource);
        }
        if (rulebook != null) {
            manifest.add("rulebook", rulebook);
        }
        return manifest;
    }

    private static String readmeText(boolean hasFacts, boolean hasOps, boolean composed, SupportComposeOptions options) {
        StringBuilder sb = new StringBuilder();
        sb.append(RulebookText.say("text.common.support_readme_title", RulebookText.values())).append("\n");
        sb.append("=========================\n\n");
        sb.append(EvidencePrivacy.REDACTED.readmeParagraph()).append('\n');
        sb.append("Never includes dashboard-auth, the audit log, world/playerdata, backups, or mod jars.\n\n");
        if (composed) {
            sb.append("Composed from continuous Watching + Scanning data (ops-cache, rollups).\n");
            sb.append("Facts/brief in this zip are synthesized for support only — not BAU dashboard truth.\n\n");
        } else if (hasFacts) {
            sb.append("Includes latest facts/brief when available.\n");
        } else {
            sb.append("No full catch-up report was present — packed live ops data instead.\n");
        }
        if (options.isUncapped()) {
            sb.append(RulebookText.say("text.outbound.pack_uncapped_note", RulebookText.values())).append("\n\n");
        }
        if (options.hidePlayerNames()) {
            sb.append(RulebookText.say("text.outbound.pack_names_hidden_note", RulebookText.values())).append("\n\n");
        }
        if (hasOps) {
            sb.append("Includes ops-cache.json (background scans + issues_live when present).\n");
        }
        sb.append("\nHow to read\n");
        sb.append("-----------\n");
        sb.append("Server issue:  PROBLEM.txt → report/brief.txt → evidence/crashes → evidence/logs → mods/\n");
        sb.append(RulebookText.say("text.common.support_readme_bug_path", RulebookText.values())).append("\n");
        sb.append("\nPreset: ").append(options.preset().name()).append("\n");
        sb.append("\nShare this zip with whoever is helping you triage the server.\n");
        return sb.toString();
    }
}
