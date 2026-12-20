package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;

/**
 * Today's Java answer for one Insights card id, kept only as the last resort. {@link InsightRules} calls it when
 * no installed book and no built-in book has a winning rule for the id, or when the rule pass itself fails, so
 * an Insights page never loses a card. Deleted with the Java audit (R15).
 */
@FunctionalInterface
public interface InsightFallback {

    /** The answer for rule id {@code ruleId} on this fact bag. May return null, which reads as {@link AdviceDecision#none()}. */
    AdviceDecision answer(String ruleId, Facts facts);
}
