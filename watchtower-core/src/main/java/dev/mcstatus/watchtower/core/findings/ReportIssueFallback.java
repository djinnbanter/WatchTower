package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;

/**
 * Today's Java answer for one report issue id, asked only when no book could decide that id: the book is missing
 * or broken, or every rule with the id timed out, stalled, was paused, did not apply to this server or ran out of
 * budget. A row is a decision whose data carries {@code severity}; {@link AdviceDecision#none()} means no row.
 */
@FunctionalInterface
public interface ReportIssueFallback {

    AdviceDecision answer(String ruleId, Facts bag);
}
