package dev.mcstatus.watchtower.core.fs;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Starts an external command. A seam so tests can inject failures (R50 D5). */
@FunctionalInterface
public interface Launcher {

    /**
     * @param env         variables to add to the child's environment
     * @param mergeErrors true when stderr goes into stdout (redirectErrorStream)
     */
    Process start(List<String> command, Map<String, String> env, boolean mergeErrors) throws IOException;
}
