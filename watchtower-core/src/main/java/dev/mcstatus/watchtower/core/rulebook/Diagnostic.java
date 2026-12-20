package dev.mcstatus.watchtower.core.rulebook;

/**
 * One message about a rule file. line is 1-based; 0 means no line is known.
 * ruleId is null when the rule has no readable id yet.
 */
public record Diagnostic(Level level, String file, int line, String ruleId, String message) {

    /** Message prefix of every rule skipped because it reads an unknown fact. Same value as the catalogue's. */
    public static final String UNKNOWN_FACT = FactCatalogue.UNKNOWN_FACT;

    public enum Level { ERROR, WARNING, NOTICE }
}
