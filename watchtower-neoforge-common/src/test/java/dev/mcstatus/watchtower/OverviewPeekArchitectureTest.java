package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverviewPeekArchitectureTest {

    @Test
    void httpDoesNotBuildTheOverviewTeasers() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("private void applyScorecardAndOpsMeta");
        int end = src.indexOf("private void attachRestartHygiene");
        if (end < 0) {
            end = src.indexOf("private void attachModRestartNudge");
        }
        String method = src.substring(start, end);
        assertTrue(method.contains("OverviewMetaBuilder.applyOpsMeta("), method);
        assertFalse(method.contains("meta.add(\"crash_tldr\""), method);
        assertFalse(method.contains("meta.add(\"performance_insights_tldr\""), method);
    }
}
