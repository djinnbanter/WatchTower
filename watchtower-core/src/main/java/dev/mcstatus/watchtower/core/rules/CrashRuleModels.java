package dev.mcstatus.watchtower.core.rules;

import java.util.List;

/**
 * Immutable models for the crash rule listing: one pack ({@code builtin}) holding the built-in crash rules.
 */
public final class CrashRuleModels {

    public static final int SCHEMA_VERSION = 1;

    private CrashRuleModels() {
    }

    public record CrashRulePack(
            int schemaVersion,
            String id,
            String name,
            int priority,
            List<CrashRule> rules,
            String sourcePath,
            boolean builtin
    ) {
        public CrashRulePack {
            rules = rules == null ? List.of() : List.copyOf(rules);
        }
    }

    public record CrashRule(
            String id,
            int priority,
            String description,
            EmitSpec emit
    ) {
    }

    public record EmitSpec(
            String failureKind,
            String primaryModId,
            String confidence,
            List<String> fixHints,
            String issueId,
            boolean override,
            boolean noBlame,
            String category,
            String ruleTitle,
            String ruleSummary
    ) {
        public EmitSpec(String failureKind, String primaryModId, String confidence, List<String> fixHints,
                        String issueId, boolean override) {
            this(failureKind, primaryModId, confidence, fixHints, issueId, override, false, null, null, null);
        }

        public EmitSpec {
            fixHints = fixHints == null ? List.of() : List.copyOf(fixHints);
        }
    }
}
