package dev.mcstatus.watchtower.core.findings;

import java.util.List;

/**
 * A rule that did not give an answer in one call. {@code reason} is one of the constants below;
 * {@code missingFacts} names the unknown fact when the reason is {@link #UNKNOWN_FACT}.
 */
public record SkippedRule(String ruleId, List<String> missingFacts, String reason, String message) {

    public static final String BUDGET = "budget";
    public static final String UNKNOWN_FACT = "unknown_fact";
    public static final String TIMEOUT = "timeout";
    public static final String ERROR = "error";
    /** A local or official rule reads a fact no producer sets yet, and the fact is not in this run. */
    public static final String PLANNED_FACT = "planned_fact";
    /** The regex search was not finished because the server was too busy to give it CPU time. Never a strike. */
    public static final String STALLED = "stalled";
    /** The rule hit the regex time limit three times in a row and is paused (it is tried again later). */
    public static final String SWITCHED_OFF = "switched_off";
    /** The rule limits itself by Minecraft version, loader or WatchTower version, and this server is outside it. */
    public static final String SCOPE = "scope";

    /** The rule's check group is switched off in watchtower.conf. */
    public static final String GROUP_OFF = "group_off";

    public SkippedRule {
        missingFacts = missingFacts == null ? List.of() : List.copyOf(missingFacts);
    }
}
