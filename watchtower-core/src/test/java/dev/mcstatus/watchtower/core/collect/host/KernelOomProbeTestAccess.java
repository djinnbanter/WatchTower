package dev.mcstatus.watchtower.core.collect.host;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Test-only door to package-private members of {@link KernelOomProbe}, for tests that live in another package. */
public final class KernelOomProbeTestAccess {

    private KernelOomProbeTestAccess() {
    }

    public static boolean mergeErrors() {
        return KernelOomProbe.MERGE_ERRORS;
    }

    public static List<String> readTail(Path p, int max) throws IOException {
        return KernelOomProbe.readTail(p, max);
    }
}
