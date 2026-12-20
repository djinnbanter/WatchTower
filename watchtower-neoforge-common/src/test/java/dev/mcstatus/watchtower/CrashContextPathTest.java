package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crash-context id to time step: ids that are not real paths must answer "not found", never throw. */
class CrashContextPathTest {

    @TempDir
    Path tmp;

    private Path crashDir() throws Exception {
        Path dir = tmp.resolve("crash-reports");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("crash-2026-11-06_10.34.19-server.txt"), "x");
        Files.writeString(tmp.resolve("outside.txt"), "x");
        return dir;
    }

    @Test
    void normalCrashFileGivesItsModifiedTime() throws Exception {
        assertTrue(CrashRoutes.crashEpochFor(crashDir(), "crash-2026-11-06_10.34.19-server.txt") > 0);
    }

    @Test
    void idWithColonIsNotFoundNotAnException() throws Exception {
        assertEquals(0L, CrashRoutes.crashEpochFor(crashDir(), "some:thing.txt"));
    }

    @Test
    void driveRelativeIdNeverTouchesAnotherDrive() throws Exception {
        assertEquals(0L, CrashRoutes.crashEpochFor(crashDir(), "a:b.txt"));
        assertEquals(0L, CrashRoutes.crashEpochFor(crashDir(), "C:crash.txt"));
    }

    @Test
    void otherIllegalCharactersAreNotFound() throws Exception {
        Path dir = crashDir();
        for (String bad : new String[] {"a*b.txt", "a?b.txt", "a<b.txt", "a|b.txt", "a\"b.txt", "a\u0000b.txt"}) {
            assertEquals(0L, CrashRoutes.crashEpochFor(dir, bad), bad);
        }
    }

    @Test
    void externalKillIdGivesTheKillTime() throws Exception {
        long epoch = CrashRoutes.crashEpochFor(crashDir(), "external-kill-2026-11-06T10:34:19.987825900Z");
        assertEquals(java.time.Instant.parse("2026-11-06T10:34:19Z").getEpochSecond(), epoch);
    }

    @Test
    void externalKillIdWithOffsetGivesTheSameInstant() throws Exception {
        long epoch = CrashRoutes.crashEpochFor(crashDir(), "external-kill-2026-11-06T12:34:19+02:00");
        assertEquals(java.time.Instant.parse("2026-11-06T10:34:19Z").getEpochSecond(), epoch);
    }

    @Test
    void externalKillIdWithGarbageTimeIsNotFound() throws Exception {
        assertEquals(0L, CrashRoutes.crashEpochFor(crashDir(), "external-kill-not-a-time"));
    }

    @Test
    void traversalNeverReachesAFileOutsideTheCrashFolder() throws Exception {
        Path dir = crashDir();
        assertEquals(0L, CrashRoutes.crashEpochFor(dir, "../outside.txt"));
        assertEquals(0L, CrashRoutes.crashEpochFor(dir, "..\\outside.txt"));
        assertEquals(0L, CrashRoutes.crashEpochFor(dir, "..%2Foutside.txt"));
        assertEquals(0L, CrashRoutes.crashEpochFor(dir, tmp.resolve("outside.txt").toString()));
    }
}
