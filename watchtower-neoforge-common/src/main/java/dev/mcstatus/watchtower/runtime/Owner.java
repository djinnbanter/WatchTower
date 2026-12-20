package dev.mcstatus.watchtower.runtime;

/**
 * Who a job belongs to. {@link Jobs#stopWorld} stops {@code WORLD} jobs; {@link Jobs#stopAll} stops both,
 * world first.
 */
public enum Owner {
    /** Lives as long as the server process: auth sweep, dashboard threads, the HTTP pool. */
    SERVER,
    /**
     * Lives as long as one loaded world: scans, polls, captures. Not the disk writer: its final flush and storage
     * close run after the jobs stop budget, outside {@link Jobs} (D-52).
     */
    WORLD
}
