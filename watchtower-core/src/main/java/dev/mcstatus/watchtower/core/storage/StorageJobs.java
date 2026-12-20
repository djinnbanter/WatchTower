package dev.mcstatus.watchtower.core.storage;

/**
 * The small seam storage uses to run its background work as jobs (R51 D24). Core cannot reach the Jobs registry in
 * the common module, so common hands the handle one of these, built on that registry. A stop is then a Jobs stop:
 * it cancels the job and interrupts a run in progress.
 */
public interface StorageJobs {

    /** A scheduled job. */
    interface Handle {
        /** Stops later runs and interrupts a run in progress. Does not wait. Safe to call twice. */
        void cancel();

        /** Waits up to {@code waitMs} for a run in progress to end. True when nothing is running. */
        boolean awaitDone(long waitMs);
    }

    /** Runs {@code task} every {@code periodMs}, first after {@code initialDelayMs}. */
    Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task);

    /**
     * Runs {@code task} once, now, on a daemon thread of its own named exactly {@code threadName}. It is not a Jobs
     * job: storage closes after the Jobs stop, which refuses new jobs, and the stop backup must still run (D-52).
     */
    Handle once(String threadName, Runnable task);

    /** No scheduling: nothing runs. For callers that have no Jobs (the CLI, a store opened without a handle). */
    StorageJobs NONE = new StorageJobs() {
        private final Handle idle = new Handle() {
            @Override
            public void cancel() {
            }

            @Override
            public boolean awaitDone(long waitMs) {
                return true;
            }
        };

        @Override
        public Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task) {
            return idle;
        }

        @Override
        public Handle once(String name, Runnable task) {
            return idle;
        }
    };
}
