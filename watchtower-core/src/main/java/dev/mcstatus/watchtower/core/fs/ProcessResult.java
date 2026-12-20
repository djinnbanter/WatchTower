package dev.mcstatus.watchtower.core.fs;

/** What a {@link ProcessRunner} run produced. */
public record ProcessResult(int exit, String stdout, String stderr, boolean stdoutTruncated,
                            boolean stderrTruncated, boolean timedOut, boolean unavailable) {

    /** The run could not happen or was refused (for example the job runner has stopped). */
    public static ProcessResult failed(String why) {
        return new ProcessResult(-1, "", why == null ? "" : why, false, false, false, false);
    }

    /** The program is not there (missing from PATH, or not for this OS). */
    public static ProcessResult unavailableResult(String why) {
        return new ProcessResult(-1, "", why == null ? "" : why, false, false, false, true);
    }

    public boolean truncated() {
        return stdoutTruncated || stderrTruncated;
    }

    /** Exit 0, no time-out, and the program exists. */
    public boolean ok() {
        return exit == 0 && !timedOut && !unavailable;
    }
}
