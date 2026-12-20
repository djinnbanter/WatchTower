package dev.mcstatus.watchtower.core.ops.issues;

/** How a declared issue key leaves the ledger. */
public enum Resolve {
    /** Closes after the hold-down (passes and minutes) of clean evaluations. */
    AFTER_HOLD_DOWN,
    /** Closes when a later boot comes up clean. */
    ON_NEXT_CLEAN_BOOT,
    /** Only an admin review closes it. */
    ON_REVIEW,
    /** Nothing closes it except the admin or the code that raised it. */
    NEVER_AUTO
}
