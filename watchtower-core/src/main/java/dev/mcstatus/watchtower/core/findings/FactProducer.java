package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Set;

/**
 * Puts catalogue facts into a builder. A producer names every fact it can put, and puts nothing for a value
 * that is absent or of the wrong kind, so a rule that reads it is skipped rather than run on a guess.
 */
public interface FactProducer {

    /** Names of the facts this producer can put. */
    Set<String> produces();

    void produce(FactInputs in, Facts.Builder out);
}
