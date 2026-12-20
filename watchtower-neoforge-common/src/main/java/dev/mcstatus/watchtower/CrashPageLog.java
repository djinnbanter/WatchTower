package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Logs one WARN per failed crash page file per boot. */
final class CrashPageLog {

    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private CrashPageLog() {
    }

    /** Warns for each file not warned about yet. Returns how many warnings it wrote. */
    static int logFailures(Path serverDir, List<String> failedFiles) {
        int logged = 0;
        for (String file : failedFiles) {
            if (SEEN.add(serverDir.toAbsolutePath().normalize() + "|" + file)) {
                ModRuntime.logger().warn("Could not write the report page for crash file {}", file);
                logged++;
            }
        }
        return logged;
    }

    static void resetForTests() {
        SEEN.clear();
    }
}
