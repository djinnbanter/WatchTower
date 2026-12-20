package dev.mcstatus.watchtower.core.analyze;

/** How far the findings step of a report got, so a caller can tell "nothing found" from "not looked". */
public enum FindingsState {
    /** Every kind that a report runs was evaluated. */
    CHECKED,
    /** There was no stored ops cache to read, so the issue rules did not run. */
    ISSUES_NOT_CHECKED,
    /** The findings step threw. The facts and the brief are fine; the findings are empty. */
    FAILED
}
