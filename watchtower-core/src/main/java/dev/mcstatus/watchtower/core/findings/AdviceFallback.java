package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;

/**
 * Today's Java answer for one advice family, kept only as the last resort. {@link AdviceRules} calls it when
 * no installed book and no built-in book has a winning rule, or when the rule pass itself fails, so a page
 * never loses its verdict. Each advisor passes its own frozen copy of what it answered before the rules
 * took over. Deleted with the Java audit (R15).
 */
@FunctionalInterface
public interface AdviceFallback {

    /** The answer for {@code family} on this fact bag. May return null, which reads as {@link AdviceDecision#none()}. */
    AdviceDecision answer(String family, Facts facts);

    /** A fallback that has nothing to say. */
    static AdviceFallback nothing() {
        return (family, facts) -> AdviceDecision.none();
    }
}
