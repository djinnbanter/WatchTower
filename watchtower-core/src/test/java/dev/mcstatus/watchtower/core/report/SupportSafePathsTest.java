package dev.mcstatus.watchtower.core.report;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportSafePathsTest {

    @TempDir
    Path tmp;

    @Test
    void rejectsEveryUnsafeShape() {
        String[] bad = {
                "a:b.txt", "C:x", "x:y.log", "a/b.txt", "a\b.txt", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b",
                "a\u0000b", "a\u0007b", "..", "a..b", "../x", ".hidden-lead", "trail.", "trail ", " lead",
                "CON", "con.txt", "Nul.log", "AUX", "prn.x", "COM1", "com9.log", "LPT1", "lpt9.txt", "", " ", null};
        for (String s : bad) {
            assertFalse(SupportSafePaths.isSafeBasename(s), String.valueOf(s));
            assertNull(SupportSafePaths.resolveBasename(tmp, s), String.valueOf(s));
        }
    }

    @Test
    void realNamesStillWork() {
        String[] good = {
                "crash-2026-11-06_10.34.19-server.txt", "hs_err_pid123.log", "latest.log", "2026-11-06-1.log.gz",
                "my mod (1).txt", "mod-1.0+mc1.21.jar", "watchtower-facts-2026-08-14_09-00-00.json", "console.log", "com10.log"};
        for (String s : good) {
            assertTrue(SupportSafePaths.isSafeBasename(s), s);
            assertNotNull(SupportSafePaths.resolveBasename(tmp, s), s);
        }
    }

    @Test
    void resolvedPathStaysInsideTheFolder() throws Exception {
        Files.writeString(tmp.resolve("ok.txt"), "x");
        Path p = SupportSafePaths.resolveBasename(tmp, "ok.txt");
        assertEquals(tmp.toAbsolutePath().normalize().resolve("ok.txt"), p);
    }
}
