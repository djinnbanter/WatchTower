package dev.mcstatus.watchtower.cli;

/** The exit codes of every command. Scripts may rely on 0 meaning success. */
final class CliExit {

    /** Done. */
    static final int OK = 0;
    /** Failed while running (read error, bad bundle, write error). */
    static final int FAILED = 1;
    /** Bad usage (unknown flag, missing value, bad path). */
    static final int USAGE = 2;
    /** The server state does not allow it (running, or unknown, for {@code --into-live}). */
    static final int SERVER_STATE = 3;

    private CliExit() {
    }
}
