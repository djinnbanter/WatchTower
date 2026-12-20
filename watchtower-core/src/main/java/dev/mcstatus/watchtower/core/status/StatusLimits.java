package dev.mcstatus.watchtower.core.status;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

/**
 * The two limits the grade reads: how many low-TPS minutes in 24 hours, and how high the MSPT p95 may go,
 * before the server counts as degraded. Overview passes the configured values.
 */
public record StatusLimits(double msptWarn, int lowTpsMinutesThreshold24h) {

    /** The limits as the resolver gives them: conf first, then the live book. */
    public static StatusLimits of(LimitResolver limits) {
        double mspt = limits.value("limit.band.mspt.danger");
        int lowTps = (int) limits.value("limit.scorecard.low_tps_minutes_24h");
        return new StatusLimits(mspt, lowTps);
    }

    /** The limits of the running server; before startup installs a rulebook, the built-in book alone. */
    public static StatusLimits live() {
        RulebookService s = RulebookHolder.installed();
        return of(s != null ? s.limitResolver() : LimitResolver.bookOnly(RulebookService.builtinBook()));
    }
}
