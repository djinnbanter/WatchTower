package dev.mcstatus.watchtower.runtime;

import java.time.Instant;

/**
 * One line of {@link Jobs#status()}. Counts are in memory and start at zero on each server start, so
 * {@code failures > 0} means "failed since this server start".
 *
 * @param lastOkAt    when a run last finished without throwing, or null
 * @param lastErrorAt when a run last threw, or null
 * @param lastError   the last throw as {@code SimpleClassName: message}, or null
 */
public record JobStatus(
        String name,
        Owner owner,
        Kind kind,
        State state,
        Instant lastOkAt,
        Instant lastErrorAt,
        String lastError,
        long runs,
        long failures) {

    public enum Kind {
        /** Runs again and again on a fixed delay or rate. */
        PERIODIC,
        /** Runs once (after an optional delay). Several runs may share one name. */
        ONCE,
        /** Runs on request; a second request while one runs is turned away. */
        SINGLE_FLIGHT,
        /** A thread the caller drives itself (a loop or a queue), made through {@link Jobs#threadFactory}. */
        THREAD,
        /** Threads of a pool (the HTTP pool), made through {@link Jobs#poolThreadFactory}; stopped last. */
        POOL
    }

    public enum State {
        /** Registered, nothing running right now. */
        WAITING,
        /** A run is in progress. */
        RUNNING,
        /** Stopped and not started again yet (single-flight jobs keep their line across a stop). */
        STOPPED
    }

    /** True when the job has thrown at least once since this server start. */
    public boolean failedSinceStart() {
        return failures > 0;
    }
}
