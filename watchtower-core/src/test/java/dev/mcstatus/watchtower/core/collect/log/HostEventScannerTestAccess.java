package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Test-only door to package-private members of {@link HostEventScanner}, for tests that live in another package. */
public final class HostEventScannerTestAccess {

    private HostEventScannerTestAccess() {
    }

    public static boolean mergeErrors() {
        return HostEventScanner.MERGE_ERRORS;
    }

    public static List<String> readFallbackFile(Path p, JsonObject staging) throws IOException {
        return HostEventScanner.readFallbackFile(p, staging);
    }
}
