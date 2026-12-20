package dev.mcstatus.watchtower.runtime;

/**
 * Thrown when a job is started after {@link Jobs#stopWorld} (world jobs) or {@link Jobs#stopAll} (all jobs)
 * and before {@link Jobs#start}. Nothing was scheduled.
 */
public final class JobsStopped extends RuntimeException {
    public JobsStopped(String jobName, Owner owner) {
        super("jobs stopped: " + jobName + " (" + owner + ") was not started");
    }
}
