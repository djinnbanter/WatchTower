package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** After a rulebook change the crash list keeps the same files, the same count and the same reviewed marks. */
class CrashRereadOnBookChangeTest {

    private static final String BODY = """
            ---- Minecraft Crash Report ----
            Description: Mod loading failures have occurred; consult the issue messages for more details
            net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed
            -- Mod loading issue for: alloyed --
            """;

    @TempDir
    Path temp;

    @AfterEach
    void resetBook() {
        CrashMtimeScanner.setBookVersionForTest(null);
    }

    private Set<String> files(CrashMtimeScanner.ScanResult r) {
        Set<String> names = new TreeSet<>();
        r.entries().forEach(e -> names.add(e.file()));
        return names;
    }

    private CrashMtimeScanner.ScanResult settle(Path server, Path state) throws IOException {
        CrashMtimeScanner.ScanResult r = CrashMtimeScanner.scan(server.toString(), state);
        StateManager.updateCrashMtimeIndex(state, r.updatedIndex());
        StateManager.updateCrashFingerprintIndex(state, r.updatedFingerprints());
        return r;
    }

    @Test
    void crashesBlock_afterBookChange_sameCountsSameFiles() throws IOException {
        Path server = temp.resolve("server");
        Path dir = server.resolve("crash-reports");
        Files.createDirectories(dir);
        Path state = temp.resolve("state.json");
        for (int i = 0; i < 3; i++) {
            Path f = dir.resolve("crash-" + i + ".txt");
            Files.writeString(f, BODY, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000L + 1_000L * i));
        }
        CrashMtimeScanner.setBookVersionForTest("b1");
        settle(server, state);
        StateManager.acknowledgeCrash(state, "crash-0.txt", Instant.now());
        CrashMtimeScanner.ScanResult before = settle(server, state);

        CrashMtimeScanner.setBookVersionForTest("b2");
        CrashMtimeScanner.ScanResult after = settle(server, state);
        for (int i = 0; i < 2; i++) {
            after = settle(server, state);
        }

        assertEquals(2, before.unreviewed());
        assertEquals(before.unreviewed(), after.unreviewed());
        assertEquals(before.entries().size(), after.entries().size());
        assertEquals(files(before), files(after));
    }
}
