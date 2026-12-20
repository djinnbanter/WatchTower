package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportForensicsFrozen;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mod forensics toolbox (1.0.17 / WT-034): status + L3 scan orchestration.
 * Index builds are on-demand or gated by {@code FORENSICS_INDEX_ON_REPORT} — never on live poll.
 */
public final class ModForensicsCollector {

    public static final String STATE_READY = "ready";
    public static final String STATE_BUILDING = "building";
    public static final String STATE_SKIPPED = "skipped";
    /** Master on, but no cache yet — find-class will build on demand. */
    public static final String STATE_IDLE = "idle";
    public static final String STATE_ERROR = "error";

    /** The report rule ids this scan raises (R15b spec 5.3). */
    public static final String CORRUPT_JAR_ID = "issue.mod.corrupt-jar";
    public static final String CONFIG_CORRUPT_ID = "issue.config.corrupt";
    public static final String INDEX_STALE_ID = "issue.mod.index-stale";

    private static final Set<String> REPORT_IDS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            CORRUPT_JAR_ID, CONFIG_CORRUPT_ID, INDEX_STALE_ID)));

    /** The report facts the rules of those ids read. */
    public static final String FACT_CORRUPT_JAR_COUNT = "report.forensics.corrupt_jar_count";
    public static final String FACT_CORRUPT_CONFIG_COUNT = "report.forensics.corrupt_config_count";
    public static final String FACT_INDEX_STALE = "report.forensics.index_stale";
    public static final String FACT_RUNTIME_CRASH_ACTIVE = "report.forensics.runtime_crash_active";

    /** The facts this scan puts in its report bag ({@link #reportBag}), every one on every report. */
    public static final Set<String> REPORT_FACT_NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            FACT_CORRUPT_JAR_COUNT, FACT_CORRUPT_CONFIG_COUNT, FACT_INDEX_STALE, FACT_RUNTIME_CRASH_ACTIVE)));

    /** The report bag the three forensics rules read: the hit counts and the two flags. */
    static Facts reportBag(int corruptJars, int corruptConfigs, boolean indexStale, boolean activeRuntimeCrash,
                           ServerScope scope) {
        return Facts.builder(FactCatalogue.builtin())
                .put(FACT_CORRUPT_JAR_COUNT, corruptJars)
                .put(FACT_CORRUPT_CONFIG_COUNT, corruptConfigs)
                .put(FACT_INDEX_STALE, indexStale)
                .put(FACT_RUNTIME_CRASH_ACTIVE, activeRuntimeCrash)
                .scope(scope)
                .build();
    }

    private ModForensicsCollector() {
    }

    /**
     * Build {@code GET /api/mods/forensics/status} payload.
     */
    public static JsonObject status(
            ReportConfig config,
            String indexState,
            String indexBuiltAt,
            int jarCount,
            int entryCount,
            boolean stale,
            JsonObject lastReportScan) {
        JsonObject out = new JsonObject();
        boolean enabled = config != null && config.modForensicsScan();
        String state = !enabled ? STATE_SKIPPED
                : (indexState != null && !indexState.isBlank() ? indexState : STATE_IDLE);

        JsonObject index = new JsonObject();
        index.addProperty("state", state);
        if (indexBuiltAt != null && !indexBuiltAt.isBlank()) {
            index.addProperty("built_at", indexBuiltAt);
        }
        index.addProperty("jar_count", Math.max(0, jarCount));
        index.addProperty("entry_count", Math.max(0, entryCount));
        index.addProperty("stale", stale);
        out.add("index", index);

        if (lastReportScan != null) {
            out.add("last_report_scan", lastReportScan.deepCopy());
        } else {
            JsonObject empty = new JsonObject();
            empty.addProperty("corrupt_jars", 0);
            empty.addProperty("config_issues", 0);
            empty.addProperty("stderr_merged", false);
            out.add("last_report_scan", empty);
        }

        JsonObject cfg = new JsonObject();
        cfg.addProperty("mod_forensics_scan", enabled);
        cfg.addProperty("corrupt_jar_walk", config != null && config.forensicsCorruptJarWalk());
        cfg.addProperty("index_on_report", config != null && config.forensicsIndexOnReport());
        if (config != null && config.forensicsStderrPaths() != null) {
            cfg.addProperty("stderr_paths", config.forensicsStderrPaths());
        }
        out.add("config", cfg);
        return out;
    }

    /** Empty facts block for optional.mod_forensics when master is off. */
    public static JsonObject emptyFacts(ReportConfig config) {
        JsonObject facts = new JsonObject();
        facts.addProperty("class_index_status", STATE_SKIPPED);
        facts.add("corrupt_jars", new JsonArray());
        facts.add("stderr_sources", new JsonArray());
        JsonObject scanConfig = new JsonObject();
        scanConfig.addProperty("mod_forensics_scan", config != null && config.modForensicsScan());
        scanConfig.addProperty("corrupt_jar_walk", config != null && config.forensicsCorruptJarWalk());
        scanConfig.addProperty("index_on_report", config != null && config.forensicsIndexOnReport());
        facts.add("scan_config", scanConfig);
        return facts;
    }

    /**
     * What the forensics scan finds on disk: the mods-folder walk, the config health scan and the class index.
     * Read once by {@link #gatherDisk} so {@link #apply} can run without touching a file.
     */
    public record DiskFindings(
            List<CorruptedJarScanner.Hit> walkHits,
            List<ConfigHealthScanner.Issue> configHealth,
            boolean indexRequested,
            JarClassIndex.BuildStats builtStats,
            boolean indexBuildFailed,
            boolean indexStale,
            boolean cacheFileExists,
            JarClassIndex.BuildStats cachePeek) {
    }

    /** Reads everything {@link #apply} needs from disk. Returns null when the scan is switched off. */
    public static DiskFindings gatherDisk(JsonObject optional, ReportConfig config, String serverDir) {
        if (optional == null || config == null || !config.modForensicsScan()) {
            return null;
        }
        Path serverPath = serverDir != null && !serverDir.isBlank() ? Path.of(serverDir) : null;
        List<CorruptedJarScanner.Hit> walkHits = List.of();
        if (config.forensicsCorruptJarWalk() && serverPath != null) {
            walkHits = CorruptedJarScanner.scanModsDir(serverPath.resolve("mods"));
        }
        List<ConfigHealthScanner.Issue> health = serverPath != null ? ConfigHealthScanner.scan(serverPath) : null;

        boolean indexRequested = config.forensicsIndexOnReport() && serverPath != null;
        JarClassIndex.BuildStats built = null;
        boolean failed = false;
        boolean stale = false;
        boolean cacheExists = false;
        JarClassIndex.BuildStats peek = null;
        if (indexRequested) {
            try {
                Path modsDir = serverPath.resolve("mods");
                Path cache = JarClassIndex.defaultCachePath(serverDir);
                JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                        ? optional.getAsJsonArray("mods")
                        : ModJarMetadataReader.listModsFromDir(serverDir);
                JarClassIndex index = JarClassIndex.build(modsDir, mods, cache);
                built = index.stats();
                stale = index.isStale(modsDir);
            } catch (Exception e) {
                failed = true;
            }
        } else {
            Path cache = serverDir != null ? JarClassIndex.defaultCachePath(serverDir) : null;
            if (cache != null && Files.isRegularFile(cache)) {
                cacheExists = true;
                peek = JarClassIndex.peekCacheStats(cache);
            }
        }
        return new DiskFindings(walkHits, health, indexRequested, built, failed, stale, cacheExists, peek);
    }

    /**
     * L3 forensics collect into {@code optional}. Returns issue rows to add (id, message, severity).
     */
    public static List<JsonObject> applyToOptional(
            JsonObject optional,
            ReportConfig config,
            String serverDir,
            String logBlob,
            boolean hasActiveRuntimeCrash) {
        return apply(optional, config, gatherDisk(optional, config, serverDir), logBlob, hasActiveRuntimeCrash);
    }

    /** Same as {@link #applyToOptional} with the disk findings already gathered. No file access. */
    public static List<JsonObject> apply(
            JsonObject optional,
            ReportConfig config,
            DiskFindings disk,
            String logBlob,
            boolean hasActiveRuntimeCrash) {
        return apply(optional, config, disk, logBlob, hasActiveRuntimeCrash, null, null, null);
    }

    /**
     * Same, with the rulebook the report runs ({@code null}: the installed one), its limits ({@code null}: the
     * book's) and the server's scope ({@code null}: unknown). The rules {@code issue.mod.corrupt-jar},
     * {@code issue.config.corrupt} and {@code issue.mod.index-stale} decide whether each kind gives rows and their
     * severity (R15b spec 5.3, through {@link ReportIssueRules}); the scan still writes one row per hit (ruling D24),
     * with the sentences built here. A local report rule with a new id adds one row with its own summary.
     */
    public static List<JsonObject> apply(
            JsonObject optional,
            ReportConfig config,
            DiskFindings disk,
            String logBlob,
            boolean hasActiveRuntimeCrash,
            RulebookService rulebook,
            LimitResolver limits,
            ServerScope scope) {
        List<JsonObject> issues = new ArrayList<>();
        if (optional == null) {
            return issues;
        }
        if (config == null || !config.modForensicsScan() || disk == null) {
            optional.add("mod_forensics", emptyFacts(config));
            return issues;
        }
        JsonObject mf = emptyFacts(config);
        mf.addProperty("class_index_status", STATE_SKIPPED);

        List<CorruptedJarScanner.Hit> corrupt = new ArrayList<>();
        if (logBlob != null && !logBlob.isBlank()) {
            corrupt.addAll(CorruptedJarScanner.scanLogs(logBlob));
        }
        if (optional.has("startup_profile") && optional.get("startup_profile").isJsonObject()) {
            JsonObject sp = optional.getAsJsonObject("startup_profile");
            if (sp.has("stderr_excerpt") && sp.get("stderr_excerpt").isJsonArray()) {
                StringBuilder sb = new StringBuilder();
                for (var el : sp.getAsJsonArray("stderr_excerpt")) {
                    sb.append(el.getAsString()).append('\n');
                }
                corrupt.addAll(CorruptedJarScanner.scanLogs(sb.toString()));
            }
        }
        corrupt.addAll(disk.walkHits());
        JsonArray corruptJson = CorruptedJarScanner.toJson(corrupt);
        mf.add("corrupt_jars", corruptJson);

        List<ConfigHealthScanner.Issue> health = disk.configHealth();
        boolean indexStale = disk.indexRequested() && !disk.indexBuildFailed() && disk.indexStale();
        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(rulebook,
                reportBag(corrupt.size(), health == null ? 0 : health.size(), indexStale, hasActiveRuntimeCrash, scope),
                REPORT_IDS, ReportForensicsFrozen.INSTANCE, limits);
        String jarSeverity = severity(decided, CORRUPT_JAR_ID);
        String configSeverity = severity(decided, CONFIG_CORRUPT_ID);
        String staleSeverity = severity(decided, INDEX_STALE_ID);

        if (!jarSeverity.isEmpty()) {
            for (CorruptedJarScanner.Hit hit : corrupt) {
                String msg = hit.path() != null
                        ? RulebookText.say("text.issue.forensics_corrupt_jar_path",
                                RulebookText.values("path", hit.path(), "reason", hit.reason()))
                        : RulebookText.say("text.issue.forensics_corrupt_jar",
                                RulebookText.values("reason", hit.reason()));
                issues.add(row(CORRUPT_JAR_ID, msg, jarSeverity));
            }
        }

        if (health != null) {
            optional.add("config_health", ConfigHealthScanner.toJson(health));
            if (!configSeverity.isEmpty()) {
                for (ConfigHealthScanner.Issue hi : health) {
                    issues.add(row(CONFIG_CORRUPT_ID, RulebookText.say("text.common.config_issue_message",
                            RulebookText.values("path", hi.path(), "reason", hi.reason())), configSeverity));
                }
            }
        }

        if (optional.has("startup_profile") && optional.get("startup_profile").isJsonObject()) {
            JsonObject sp = optional.getAsJsonObject("startup_profile");
            if (sp.has("stderr_sources") && sp.get("stderr_sources").isJsonArray()) {
                mf.add("stderr_sources", sp.getAsJsonArray("stderr_sources").deepCopy());
            }
        }

        if (disk.indexRequested()) {
            if (disk.indexBuildFailed()) {
                mf.addProperty("class_index_status", STATE_ERROR);
            } else {
                JarClassIndex.BuildStats stats = disk.builtStats();
                mf.addProperty("class_index_status", STATE_READY);
                mf.addProperty("class_index_built_at", stats.builtAt());
                mf.addProperty("class_index_jar_count", stats.jarCount());
                mf.addProperty("class_index_entry_count", stats.entryCount());
                if (disk.indexStale() && !staleSeverity.isEmpty()) {
                    issues.add(row(INDEX_STALE_ID, RulebookText.say("text.issue.forensics_index_stale", Map.of()),
                            staleSeverity));
                }
            }
        } else if (disk.cacheFileExists()) {
            mf.addProperty("class_index_status", STATE_READY);
            JarClassIndex.BuildStats peek = disk.cachePeek();
            if (peek != null && peek.builtAt() != null) {
                mf.addProperty("class_index_built_at", peek.builtAt());
                mf.addProperty("class_index_jar_count", peek.jarCount());
                mf.addProperty("class_index_entry_count", peek.entryCount());
            }
        } else {
            mf.addProperty("class_index_status", STATE_IDLE);
        }

        optional.add("mod_forensics", mf);
        for (Map.Entry<String, AdviceDecision> e : decided.entrySet()) {
            String sev = e.getValue().severity();
            // The three built-in ids wrote their rows above; any other decided id is the row of a local or official report rule.
            if (!sev.isEmpty() && !REPORT_IDS.contains(e.getKey())
                    && e.getValue().data().get("summary") instanceof String summary && !summary.isBlank()) {
                issues.add(row(e.getKey(), summary, sev));
            }
        }
        return issues;
    }

    private static String severity(Map<String, AdviceDecision> decided, String id) {
        AdviceDecision d = decided.get(id);
        return d == null ? "" : d.severity();
    }

    private static JsonObject row(String id, String message, String severity) {
        JsonObject issue = new JsonObject();
        issue.addProperty("id", id);
        issue.addProperty("message", message);
        issue.addProperty("severity", severity);
        return issue;
    }
}
