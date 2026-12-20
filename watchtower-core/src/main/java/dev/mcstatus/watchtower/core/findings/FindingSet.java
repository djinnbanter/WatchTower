package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Finding;
import java.util.List;

/**
 * Everything one {@link Findings#evaluate} call produced, per kind, plus the rules it skipped and what it cost.
 * {@code issues} is every issue finding in bag order; {@code issueBags} is the same findings grouped by the
 * fact bag that raised them.
 */
public record FindingSet(List<Finding> crash, List<Finding> issues, List<Finding> insights, List<Finding> advice,
                         List<SkippedRule> skipped, RunStats stats, List<BagFindings> issueBags) {

    public FindingSet {
        crash = crash == null ? List.of() : List.copyOf(crash);
        issues = issues == null ? List.of() : List.copyOf(issues);
        insights = insights == null ? List.of() : List.copyOf(insights);
        advice = advice == null ? List.of() : List.copyOf(advice);
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
        issueBags = issueBags == null ? List.of() : List.copyOf(issueBags);
    }

    public FindingSet(List<Finding> crash, List<Finding> issues, List<Finding> insights, List<Finding> advice,
                      List<SkippedRule> skipped, RunStats stats) {
        this(crash, issues, insights, advice, skipped, stats, null);
    }
}
