package dev.mcstatus.watchtower.core.storage;

/** Pids for tests that write a "foreign holder" into a lock file. */
final class TestPids {

    private TestPids() {
    }

    /**
     * A pid that no live process has right now. A fixed number such as 4242 can belong to a real process
     * (on a freshly booted Linux VM the pids are small and close together), and then the lock reads as held.
     */
    static long deadPid() {
        for (long pid = 2_000_000_000L; pid > 1_000_000_000L; pid -= 7) {
            if (ProcessHandle.of(pid).isEmpty()) {
                return pid;
            }
        }
        throw new IllegalStateException("no free pid found");
    }
}
