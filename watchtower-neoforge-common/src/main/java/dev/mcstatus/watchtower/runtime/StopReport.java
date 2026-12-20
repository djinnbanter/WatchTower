package dev.mcstatus.watchtower.runtime;

import java.util.List;

/**
 * What a stop did: the job names that finished inside the wait, and the ones still running when it ran out.
 * A job in {@code stillRunning} is left behind as a daemon thread; the caller names it in the log.
 */
public record StopReport(List<String> stopped, List<String> stillRunning) {
    public StopReport {
        stopped = List.copyOf(stopped);
        stillRunning = List.copyOf(stillRunning);
    }

    /** True when every job stopped inside the wait. */
    public boolean clean() {
        return stillRunning.isEmpty();
    }
}
