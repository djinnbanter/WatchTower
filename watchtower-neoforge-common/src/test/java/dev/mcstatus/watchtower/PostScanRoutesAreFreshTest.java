package dev.mcstatus.watchtower;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** R42 review I1: a button that starts a scan or a build answers with that run, so its route calls the fresh variant. */
class PostScanRoutesAreFreshTest {

    private static final String ROUTES = "src/main/java/dev/mcstatus/watchtower/http/routes/";

    private static String read(String file) throws Exception {
        return Files.readString(Path.of(ROUTES + file));
    }

    @Test
    void scanAndGenerateRoutesUseTheFreshVariant() throws Exception {
        List<String[]> expected = List.of(
                new String[] {"BackupRoutes.java", "BackupScanCache.scanAnswer("},
                new String[] {"CrashRoutes.java", "CrashScanCache.scanAnswer("},
                new String[] {"ModRoutes.java", "ModsScanCache.scanAnswer("},
                new String[] {"ModRoutes.java", "CorruptJarScanCache.scanAnswer("},
                new String[] {"ReportRoutes.java", "ActivityScanCache.scanAnswer("},
                new String[] {"WeeklyDigestRoutes.java", "WeeklyDigestCache.generateAnswer("});
        for (String[] pair : expected) {
            assertTrue(read(pair[0]).contains(pair[1]), pair[0] + " must call " + pair[1]);
        }
        assertFalse(read("CrashRoutes.java").contains("CrashScanCache.get("), "the Scan button must not read stored data");
        assertFalse(read("WeeklyDigestRoutes.java").contains("WeeklyDigestCache.get("),
                "generate must not read stored data");
    }
}
