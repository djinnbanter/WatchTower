package dev.mcstatus.watchtower.core.findings;

/** What one {@link Findings#evaluate} call cost: rules run, budgets started, time used, and whether the wall budget ran out. */
public record RunStats(int rulesRun, int budgets, long timeUsedNanos, boolean budgetHit) {}
