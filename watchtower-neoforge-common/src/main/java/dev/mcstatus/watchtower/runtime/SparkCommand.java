package dev.mcstatus.watchtower.runtime;

/** The only console commands WatchTower runs for itself. Both belong to the Spark mod. */
public enum SparkCommand {
    PROFILER_START("spark profiler start"),
    PROFILER_STOP_SAVE("spark profiler stop --save-to-file");

    private final String command;

    SparkCommand(String command) {
        this.command = command;
    }

    /** The command text, without a leading slash. */
    public String command() {
        return command;
    }
}
