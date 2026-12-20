package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashMtimeScannerReviewTest {

    @TempDir
    Path temp;

    @Test
    void acknowledgedFileStaysOnDiskAndCountsAsReviewed() throws Exception {
        Path crash = temp.resolve("crash-reports").resolve("crash-a.txt");
        Files.createDirectories(crash.getParent());
        Files.writeString(crash, "test");
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.acknowledgeCrash(state, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"));

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(temp.toString(), state, false);

        assertEquals(0, scan.unreviewed());
        assertTrue(Files.isRegularFile(crash));
    }
}
