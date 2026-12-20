package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.Map;
import java.util.Set;

/**
 * The report seam (R15b spec 5.2). A report raiser puts its {@code report.*} facts in one bag and asks which of its
 * issue ids get a row. It is {@link AdviceRules}' pass for the {@code REPORT_ISSUE} kind: the family of a finding is
 * its rule id, only {@code window: report} and {@code window: both} rules run, and the severity is the schema word
 * ({@code critical}, {@code warning}, {@code info}), capped at {@code warning} for a rule that is not built-in, as
 * on the live page ({@link SeverityCeiling}).
 *
 * <p>Per asked id the answer is a row (the decision's data has {@code severity}), "no row"
 * ({@link AdviceDecision#noRow}: a rule with that id ran and did not fire, or the admin switched it off), or the
 * {@link ReportIssueFallback}'s answer when no book could decide: the installed book is asked first, then the
 * built-in book, and an id still undecided (a pause, a scope skip, a time-out, a stall, an error, the budget, a
 * broken book, no rule with the id) gets today's Java answer. The map also carries, after the asked ids, the row of
 * any installed or official report rule that fired with an id the built-in book does not have (its data carries
 * the rule's {@code title} and {@code summary}). Never throws, never null.
 */
public final class ReportIssueRules {

    private static final String KIND = "issues";

    /** The windows the report seam runs. */
    static final Set<String> WINDOWS = Set.of("report", "both");

    static final AdviceRules.Kind REPORT_ISSUE = new AdviceRules.Kind(KIND, f -> f.ruleId(),
            InsightRules::schemaSeverity, true, WINDOWS, RuleKind.ISSUE);

    private ReportIssueRules() {
    }

    /**
     * One answer per asked rule id, from {@code service} (the book the report pipeline already runs, {@link
     * dev.mcstatus.watchtower.core.analyze.GatheredInputs#rulebook()}), then the built-in book. A null
     * {@code service} reads the installed one.
     */
    public static Map<String, AdviceDecision> decideAll(RulebookService service, Facts bag, Set<String> ruleIds,
                                                        ReportIssueFallback fallback, LimitResolver limits) {
        return decideAll(service != null ? service : AdviceRules.liveService(), null, ruleIds, bag, fallback,
                AdviceRules.passWith(limits, KIND, WINDOWS));
    }

    /** Same, with the books and the pass given. A null {@code local} means none installed. */
    static Map<String, AdviceDecision> decideAll(RulebookService local, RulebookService builtin, Set<String> ruleIds,
                                                 Facts bag, ReportIssueFallback fallback, AdviceRules.Pass pass) {
        AdviceFallback asAdvice = fallback == null ? null : fallback::answer;
        return AdviceRules.decideAll(REPORT_ISSUE, local, builtin, ruleIds, bag, asAdvice, pass);
    }
}
