package dev.mcstatus.watchtower.core.rulebook;

import java.util.List;

/**
 * What one run found. {@code skipped} holds the rules that were not run or that hit a limit,
 * and also the format diagnostics (for example a missing fact in the text) of rules that did match.
 * {@code partial} is true when the per-scan budget ran out before every rule was checked.
 * {@code costNanos} is measured with the clock given to the runner.
 */
public record RunResult(List<Finding> findings, List<Diagnostic> skipped, boolean partial, long costNanos) {

    public RunResult {
        findings = findings == null ? List.of() : List.copyOf(findings);
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
    }
}
