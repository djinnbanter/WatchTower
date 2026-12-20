package dev.mcstatus.watchtower.core.report.dr;

import dev.mcstatus.watchtower.core.report.DrLogFileSelector;
import dev.mcstatus.watchtower.core.util.LogReader;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportDrFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Detects crash-loop patterns across restart attempts in a DR bundle window.
 */
public final class DrCrashLoopAnalyzer {

    private static final Pattern FAILURE_LINE = Pattern.compile(
            "(?i)(ERROR|FATAL|Exception|Mod loading has failed|Failed to start|ModLoadingException)");

    /** The report rule ids this analyzer raises (R15b spec 5.3, call 5). */
    public static final String CRASH_LOOP_ID = "issue.server.crash-loop";
    public static final String REPORT_MISSING_ID = "issue.crash.report-missing";

    static final Set<String> REPORT_IDS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            CRASH_LOOP_ID, REPORT_MISSING_ID)));

    /** The report facts the rules of those ids read. */
    public static final String FACT_RESTART_ATTEMPTS = "report.dr.restart_attempts";
    public static final String FACT_FAILURE_ATTEMPTS = "report.dr.failure_attempts";
    public static final String FACT_LOGS_ONLY_FAILURES = "report.dr.logs_only_failures";

    /** The facts this analyzer puts in its report bag ({@link #reportBag}), every one on every report. */
    public static final Set<String> REPORT_FACT_NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            FACT_RESTART_ATTEMPTS, FACT_FAILURE_ATTEMPTS, FACT_LOGS_ONLY_FAILURES)));

    private DrCrashLoopAnalyzer() {
    }

    /** The report bag the two crash-loop rules read: the attempt counts of the bundle window. */
    static Facts reportBag(long attempts, long failureAttempts, long logsOnly, ServerScope scope) {
        return Facts.builder(FactCatalogue.builtin())
                .put(FACT_RESTART_ATTEMPTS, attempts)
                .put(FACT_FAILURE_ATTEMPTS, failureAttempts)
                .put(FACT_LOGS_ONLY_FAILURES, logsOnly)
                .scope(scope)
                .build();
    }

    public static void applyToFacts(
            JsonObject facts,
            DrLogCorrelation.CorrelationResult correlation,
            DrLogFileSelector.DrLogSelection selection
    ) {
        applyToFacts(facts, correlation, selection, null, null);
    }

    /**
     * Same, with the rulebook the report runs ({@code null}: the installed one) and its limits ({@code null}: the
     * book's). The rules {@code issue.server.crash-loop} and {@code issue.crash.report-missing} decide whether each
     * row shows and its severity (R15b spec 5.3, through {@link ReportIssueRules}); the sentences, fix steps and
     * evidence are built here. A local report rule with a new id adds one row with its own summary.
     */
    public static void applyToFacts(
            JsonObject facts,
            DrLogCorrelation.CorrelationResult correlation,
            DrLogFileSelector.DrLogSelection selection,
            RulebookService rulebook,
            LimitResolver limits
    ) {
        if (facts == null || correlation == null) {
            return;
        }
        int attempts = correlation.attempts().size();
        long logsOnly = correlation.attempts().stream()
                .filter(a -> a.status() == DrLogCorrelation.CorrelationStatus.logs_only && a.failureSignals())
                .count();
        long failureAttempts = correlation.attempts().stream()
                .filter(DrLogCorrelation.AttemptCorrelation::failureSignals).count();

        Map<String, Integer> modCounts = new HashMap<>();
        collectModsFromFacts(facts, modCounts);
        JsonArray loopEvidence = new JsonArray();
        for (DrLogCorrelation.AttemptCorrelation a : correlation.attempts()) {
            if (!a.failureSignals()) {
                continue;
            }
            for (DrLogFileSelector.SelectedLogFile f : selection.regular()) {
                if (a.regularLogs().contains(f.zipEntryPath())) {
                    addFailureEvidence(loopEvidence, f, a, meta(facts));
                }
            }
        }

        // Only the mod the crash rows name counts, and only when it is the one that comes up most.
        int most = modCounts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<String> top = modCounts.entrySet().stream().filter(e -> e.getValue() == most).map(Map.Entry::getKey).toList();
        String topMod = top.size() == 1 ? top.get(0) : null;

        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(rulebook,
                reportBag(attempts, failureAttempts, logsOnly, ServerScope.fromMeta(meta(facts))), REPORT_IDS,
                ReportDrFrozen.INSTANCE, limits);

        String loopSeverity = severity(decided, CRASH_LOOP_ID);
        if (!loopSeverity.isEmpty()) {
            String msg = attempts >= 2
                    ? RulebookText.say("text.issue.dr_crash_loop_attempts", RulebookText.values("attempts", attempts))
                    : RulebookText.say("text.issue.dr_crash_loop_signals", Map.of());
            if (topMod != null) {
                msg += " " + RulebookText.say("text.issue.dr_crash_loop_mod", RulebookText.values("mod", topMod));
            }
            addDrIssue(facts, CRASH_LOOP_ID, loopSeverity, msg,
                    List.of(RulebookText.say("text.issue.dr_crash_loop_fix", Map.of())),
                    loopEvidence);
        }

        String missingSeverity = severity(decided, REPORT_MISSING_ID);
        if (!missingSeverity.isEmpty()) {
            JsonArray missingEv = new JsonArray();
            for (DrLogCorrelation.AttemptCorrelation a : correlation.attempts()) {
                if (a.status() == DrLogCorrelation.CorrelationStatus.logs_only && a.failureSignals()
                        && a.failureLine() != null) {
                    missingEv.add(a.failureLine());
                    if (missingEv.size() >= 3) {
                        break;
                    }
                }
            }
            addDrIssue(facts, REPORT_MISSING_ID, missingSeverity,
                    RulebookText.say("text.issue.dr_report_missing", RulebookText.values("count", logsOnly)),
                    List.of(RulebookText.say("text.issue.dr_report_missing_fix", Map.of())),
                    missingEv);
        }
        addLocalRows(facts, decided, REPORT_IDS);
    }

    /** The rows of local report rules with an id the asked set lacks: each gives one row with its own summary. */
    static void addLocalRows(JsonObject facts, Map<String, AdviceDecision> decided, Set<String> asked) {
        for (Map.Entry<String, AdviceDecision> e : decided.entrySet()) {
            String sev = e.getValue().severity();
            if (!sev.isEmpty() && !asked.contains(e.getKey())
                    && e.getValue().data().get("summary") instanceof String summary && !summary.isBlank()) {
                addDrIssue(facts, e.getKey(), sev, summary, null, null);
            }
        }
    }

    static String severity(Map<String, AdviceDecision> decided, String id) {
        AdviceDecision d = decided.get(id);
        return d == null ? "" : d.severity();
    }

    static JsonObject meta(JsonObject facts) {
        return facts.has("meta") && facts.get("meta").isJsonObject() ? facts.getAsJsonObject("meta") : null;
    }

    public static void addDrIssue(
            JsonObject facts,
            String id,
            String severity,
            String message,
            List<String> fixSteps,
            JsonArray evidence
    ) {
        JsonObject issue = new JsonObject();
        issue.addProperty("id", id);
        issue.addProperty("severity", severity);
        issue.addProperty("active", true);
        issue.addProperty("message", message);
        if (fixSteps != null && !fixSteps.isEmpty()) {
            issue.addProperty("fix", String.join(" ", fixSteps));
            JsonArray fixes = new JsonArray();
            for (String s : fixSteps) {
                fixes.add(s);
            }
            issue.add("fix_steps", fixes);
        }
        if (evidence != null && !evidence.isEmpty()) {
            issue.add("evidence", evidence);
        }
        addIssue(facts, issue);
    }

    private static void addFailureEvidence(JsonArray arr, DrLogFileSelector.SelectedLogFile f,
                                            DrLogCorrelation.AttemptCorrelation a, JsonObject staging) {
        if (a.failureLine() != null) {
            arr.add(a.failureLine());
            return;
        }
        JsonObject ev = findFirstFailureLine(f.sourcePath(), f.zipEntryPath(), staging);
        if (ev != null && arr.size() < 5) {
            arr.add(ev);
        }
    }

    static JsonObject findFirstFailureLine(java.nio.file.Path logFile, String zipEntry) {
        return findFirstFailureLine(logFile, zipEntry, null);
    }

    /** Same, and unreadable bytes in the log go to {@code staging}'s warnings (null: held for the next collection). */
    static JsonObject findFirstFailureLine(java.nio.file.Path logFile, String zipEntry, JsonObject staging) {
        try {
            List<String> lines = LogReader.readAllLines(logFile, staging);
            int start = Math.max(0, lines.size() - 5000);
            for (int i = start; i < lines.size(); i++) {
                String line = lines.get(i);
                if (FAILURE_LINE.matcher(line).find()) {
                    JsonObject ev = new JsonObject();
                    ev.addProperty("file", zipEntry);
                    ev.addProperty("line", i + 1);
                    String quote = line.strip();
                    if (quote.length() > 300) {
                        quote = quote.substring(0, 300);
                    }
                    ev.addProperty("quote", quote);
                    return ev;
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static void collectModsFromFacts(JsonObject facts, Map<String, Integer> modCounts) {
        if (!facts.has("optional") || !facts.get("optional").isJsonObject()) {
            return;
        }
        JsonObject opt = facts.getAsJsonObject("optional");
        if (!opt.has("crash_summaries") || !opt.get("crash_summaries").isJsonArray()) {
            return;
        }
        for (var el : opt.getAsJsonArray("crash_summaries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            if (c.has("suspect_mod_id") && !c.get("suspect_mod_id").getAsString().isBlank()) {
                modCounts.merge(c.get("suspect_mod_id").getAsString().toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
        }
    }

    private static void addIssue(JsonObject facts, JsonObject issue) {
        JsonArray issues = facts.has("issues") && facts.get("issues").isJsonArray()
                ? facts.getAsJsonArray("issues")
                : new JsonArray();
        for (var el : issues) {
            if (el.isJsonObject() && issue.get("id").getAsString().equals(el.getAsJsonObject().get("id").getAsString())) {
                return;
            }
        }
        issues.add(issue);
        facts.add("issues", issues);
    }
}
