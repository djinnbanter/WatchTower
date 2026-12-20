package dev.mcstatus.watchtower.core.net;

import java.time.Instant;
import java.util.List;

/**
 * What one call looks like right now, for the Internet use list. Counts and times only, never a request body.
 *
 * @param lastResult {@code ok}, {@code failed} or {@code refused}; null before the first attempt
 * @param lastHttpStatus the status code when the last attempt ended on a non-2xx answer; null otherwise
 */
public record OutboundStatus(
        String name,
        String sends,
        List<String> hosts,
        String confKey,
        boolean on,
        boolean defaultOn,
        long attempts,
        Instant lastAttempt,
        String lastResult,
        Integer lastHttpStatus) {
}
