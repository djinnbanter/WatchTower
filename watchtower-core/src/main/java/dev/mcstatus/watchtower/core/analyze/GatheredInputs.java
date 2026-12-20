package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.ModForensicsCollector;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Everything the facts build needs from outside the staging document: file contents, the state of the running JVM
 * and the clock. {@link FactsGather} fills it in one pass; {@link FactsBuilder#build(GatheredInputs)} then works
 * on this alone and opens no file.
 *
 * <p>Fields that depend on the crash list are empty when the staging document has no crash reports. A null field
 * means "could not be read" and the build treats it the same way the old code treated a failed read.
 *
 * @param staging         the collected data, copied by the gather step so later changes by the caller do not leak in
 * @param suppressions    the ignore rules from the state file and the config
 * @param classifyIndex   class index used to name the mod behind a crash; null when forensics is off or unreadable
 * @param crashRules      built-in and operator crash rules
 * @param logLatest       last 256 kB of {@code logs/latest.log}
 * @param logStderr       last 128 kB of each stderr log
 * @param preCrashLogLines last lines of {@code latest.log} for the pre-crash excerpt; null when the log is missing
 * @param crashFileEpochs crash report file name to its last-modified second, for rows that carry no time
 * @param jvmSample       a live JVM sample, taken only when staging carries none; null when it failed
 * @param serverProps     {@code server.properties}; null when the audit is off or the file cannot be read
 * @param forensics       what the mod forensics scan found on disk; null when the scan is off
 * @param modrinthInfo    cached Modrinth identity per mod id
 * @param rulebook        the rulebook service the report runs (the one the crash rules come from), for the report
 *                        issue seam; null when none was given, and then the seam reads the installed one
 */
public record GatheredInputs(
        JsonObject staging,
        Instant now,
        LimitResolver limits,
        IssueSuppressionStore suppressions,
        JarClassIndex classifyIndex,
        CrashRuleRegistry crashRules,
        String logLatest,
        String logStderr,
        List<String> preCrashLogLines,
        Map<String, Long> crashFileEpochs,
        JsonObject jvmSample,
        ServerPropertiesReader.Result serverProps,
        ModForensicsCollector.DiskFindings forensics,
        Map<String, ModrinthLookupService.SideInfo> modrinthInfo,
        RulebookService rulebook) {
}
