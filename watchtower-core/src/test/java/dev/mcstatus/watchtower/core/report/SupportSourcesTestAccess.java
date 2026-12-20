package dev.mcstatus.watchtower.core.report;

import java.nio.file.Path;

/** Test-source bridge: lets tests in other packages build a {@link SupportSources} without widening main code. */
public final class SupportSourcesTestAccess {
    private SupportSourcesTestAccess() {
    }

    public static SupportSources forServer(Path serverDir, String recordsSource) {
        return SupportSources.forServer(serverDir, recordsSource);
    }
}
