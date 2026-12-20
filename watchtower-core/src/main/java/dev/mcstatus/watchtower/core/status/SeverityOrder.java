package dev.mcstatus.watchtower.core.status;

import java.util.Locale;

/** The one severity order: higher is worse. Unknown or null ranks 0, below info. */
public final class SeverityOrder {
    private SeverityOrder() {
    }

    public static int rank(String severity) {
        if (severity == null) {
            return 0;
        }
        return switch (severity.trim().toLowerCase(Locale.ROOT)) {
            case "critical", "error", "danger" -> 3;
            case "warning", "warn" -> 2;
            case "info" -> 1;
            default -> 0;
        };
    }

    /** Worst first: a negative result means {@code a} is worse than {@code b}. */
    public static int compareWorstFirst(String a, String b) {
        return Integer.compare(rank(b), rank(a));
    }
}
