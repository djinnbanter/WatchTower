package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The healthy-boot scan writes one HTML page beside each crash text. */
class CrashPageScanTest {

    @TempDir
    Path server;

    @BeforeEach
    void reset() {
        CrashPageLog.resetForTests();
    }

    private Path crash(String name) throws Exception {
        Path reports = Files.createDirectories(server.resolve("crash-reports"));
        Path txt = reports.resolve(name);
        Files.writeString(txt, "---- Minecraft Crash Report ----\nDescription: Ticking entity\n", StandardCharsets.UTF_8);
        return txt;
    }

    @Test
    void scanCrashesWritesPages() throws Exception {
        crash("crash-2026-01-01_00.00.00-server.txt");
        crash("crash-2026-01-02_00.00.00-server.txt");
        OpsScanService.scanCrashes(new ModMutateRunnerTest.FakeServer(server));
        try (var s = Files.list(server.resolve("crash-reports"))) {
            assertEquals(2, s.filter(p -> p.getFileName().toString().endsWith(".html")).count());
        }
    }

    @Test
    void failedWriteLogsOnce() throws Exception {
        Path txt = crash("crash-2026-01-01_00.00.00-server.txt");
        Files.createDirectory(server.resolve("crash-reports").resolve("crash-2026-01-01_00.00.00-server.html"));
        assertNotNull(txt);
        var ctx = new ModMutateRunnerTest.FakeServer(server);
        OpsScanService.scanCrashes(ctx);
        assertTrue(CrashPageLog.logFailures(server, List.of("crash-2026-01-01_00.00.00-server.txt")) == 0,
                "the first scan already logged this file");
        OpsScanService.scanCrashes(ctx);
        assertEquals(0, CrashPageLog.logFailures(server, List.of("crash-2026-01-01_00.00.00-server.txt")));
        assertEquals(1, CrashPageLog.logFailures(server, List.of("other.txt")));
        assertEquals(0, CrashPageLog.logFailures(server, List.of("other.txt")));
    }

    @Test
    void pageWriteFailureDoesNotFailScan() throws Exception {
        crash("crash-2026-01-01_00.00.00-server.txt");
        Files.createDirectory(server.resolve("crash-reports").resolve("crash-2026-01-01_00.00.00-server.html"));
        CrashMtimeScanner.ScanResult r = OpsScanService.scanCrashes(new ModMutateRunnerTest.FakeServer(server));
        assertNotNull(r);
    }
}
