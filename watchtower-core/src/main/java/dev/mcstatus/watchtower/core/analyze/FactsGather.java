package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.collect.ModForensicsCollector;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;

import dev.mcstatus.watchtower.core.util.Json;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.mcstatus.watchtower.core.analyze.FactsBuilder.array;
import static dev.mcstatus.watchtower.core.analyze.FactsBuilder.copyOrEmpty;
import static dev.mcstatus.watchtower.core.analyze.FactsBuilder.obj;

/**
 * The only step of the facts pipeline that reads from the outside world. It reads the server folder, the JVM and
 * the stored Modrinth cache once, in the order the old single-pass builder did, and hands the result to
 * {@link FactsBuilder#build(GatheredInputs)}.
 */
public final class FactsGather {

    private FactsGather() {
    }

    public static GatheredInputs gather(JsonObject stagingIn, Instant now, LimitResolver limits) {
        return gather(stagingIn, now, limits, null);
    }

    /**
     * {@code crashBook} is the live rulebook service the crash rules come from. Null means no live service
     * (unit tests): the registry then reads the built-in book and the server's local rules itself. The same
     * service rides on {@link GatheredInputs#rulebook()} to the report issue seam (R15b D5).
     */
    public static GatheredInputs gather(JsonObject stagingIn, Instant now, LimitResolver limits,
                                        dev.mcstatus.watchtower.core.rulebook.RulebookService crashBook) {
        JsonObject staging = stagingIn.deepCopy();
        JsonObject meta = copyOrEmpty(staging, "meta");
        JsonObject mc = copyOrEmpty(staging, "minecraft");
        JsonObject system = copyOrEmpty(staging, "system");
        JsonObject optionalRaw = obj(staging, "optional");
        JsonObject optional = optionalRaw != null ? optionalRaw : new JsonObject();
        String serverDir = Json.str(meta, "server_dir", null);

        // Crash classification: class index, rule files, log tails, crash file times.
        JarClassIndex classifyIndex = null;
        CrashRuleRegistry crashRules = null;
        String logLatest = "";
        String logStderr = "";
        List<String> preCrashLines = null;
        Map<String, Long> crashFileEpochs = new HashMap<>();
        JsonArray crashReports = array(mc, "new_crash_reports");
        if (crashReports != null && !crashReports.isEmpty()) {
            JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                    ? optional.getAsJsonArray("mods") : new JsonArray();
            classifyIndex = FactsBuilder.resolveClassIndexForClassify(meta, mods);
            Path crashServerDir = serverDir != null ? Path.of(serverDir) : null;
            boolean crashBuiltin = Json.bool(meta, "crash_rule_builtin", true);
            crashRules = crashBook != null
                    ? CrashRuleRegistry.load(crashServerDir, crashBuiltin, crashBook)
                    : CrashRuleRegistry.load(crashServerDir, crashBuiltin,
                            dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath(),
                            Json.str(meta, "watchtower_version", null));
            Path logPath = serverDir != null ? Path.of(serverDir, "logs", "latest.log") : null;
            logLatest = FactsBuilder.readLogTail(logPath, 256_000);
            logStderr = FactsBuilder.readStderrTail(serverDir, meta, 128_000);
            preCrashLines = PreCrashContextBuilder.readLogLines(logPath, stagingIn);
            for (JsonElement el : crashReports) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject c = el.getAsJsonObject();
                long fromFile = FactsBuilder.crashFileEpochSec(c, serverDir);
                if (fromFile > 0) {
                    crashFileEpochs.put(Json.str(c, "file", null), fromFile);
                }
            }
        }

        ModForensicsCollector.DiskFindings forensics =
                ModForensicsCollector.gatherDisk(optional, FactsBuilder.forensicsConfig(meta), serverDir);

        // A sample that arrives with the staging document wins; the live JVM is asked only when there is none.
        JsonObject jvmSample = null;
        boolean stagingHasSample = optional.has("jvm_health_sample") && optional.get("jvm_health_sample").isJsonObject();
        if (!stagingHasSample) {
            try {
                jvmSample = JvmHealthCollector.sampleReport(serverDir, Json.numOrNull(system, "java_xmx_gb"), limits);
            } catch (Exception e) {
                jvmSample = null;
            }
        }

        ServerPropertiesReader.Result serverProps = null;
        if (Json.bool(meta, "config_audit_enabled", true) && serverDir != null && !serverDir.isBlank()) {
            try {
                serverProps = ServerPropertiesReader.read(Path.of(serverDir));
            } catch (Exception e) {
                serverProps = null;
            }
        }

        IssueSuppressionStore suppressions = IssueSuppressionStore.load(
                FactsBuilder.statePathFromMeta(meta),
                Json.str(meta, "issue_suppressions", null),
                Json.str(meta, "issue_suppression_regex", null));

        GatheredInputs withoutModrinth = new GatheredInputs(staging, now, limits, suppressions, classifyIndex,
                crashRules, logLatest, logStderr, preCrashLines, Map.copyOf(crashFileEpochs), jvmSample, serverProps,
                forensics, Map.of(), crashBook);
        Map<String, ModrinthLookupService.SideInfo> modrinthInfo = ModrinthLookupService.gatherCrashSuspectInfo(
                withCrashSuspects(optional, withoutModrinth), ReportConfig.builder().modrinthLookup(true).build(),
                serverDir);
        return new GatheredInputs(staging, now, limits, suppressions, classifyIndex, crashRules,
                logLatest, logStderr, preCrashLines, Map.copyOf(crashFileEpochs), jvmSample, serverProps,
                forensics, modrinthInfo, crashBook);
    }

    /**
     * The Modrinth lookup lists crash suspects first, so they stay inside the per-report jar cap. The suspects are
     * only known once the crash summaries exist, which is part of the build. On a pack over the cap, build once
     * without Modrinth data and read the suspects from that. Smaller packs need no ordering and skip the extra build.
     */
    private static JsonObject withCrashSuspects(JsonObject optional, GatheredInputs inputs) {
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                ? optional.getAsJsonArray("mods") : null;
        JsonArray crashes = array(copyOrEmpty(inputs.staging(), "minecraft"), "new_crash_reports");
        if (mods == null || mods.size() <= ModrinthLookupService.maxJarsPerReport()
                || crashes == null || crashes.isEmpty()) {
            return optional;
        }
        JsonObject built = FactsBuilder.build(inputs);
        JsonObject builtOptional = obj(built, "optional");
        if (builtOptional == null || !builtOptional.has("crash_summaries")) {
            return optional;
        }
        JsonObject copy = optional.deepCopy();
        copy.add("crash_summaries", builtOptional.get("crash_summaries").deepCopy());
        return copy;
    }
}
