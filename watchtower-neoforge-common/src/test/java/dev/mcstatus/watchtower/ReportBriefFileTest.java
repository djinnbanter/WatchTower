package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.report.ReportRef;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ReportBriefFileTest {

    private static final Path DIR = Path.of("reports");

    @Test
    void reportWithoutABriefGivesNoBriefPath() {
        assertNull(DashboardHttpServer.briefFile(DIR, new ReportRef("r1", "r1.json", null, 5L)));
    }

    @Test
    void reportWithABriefResolvesUnderTheReportDirectory() {
        assertEquals(DIR.resolve("r1-brief.md"),
                DashboardHttpServer.briefFile(DIR, new ReportRef("r1", "r1.json", "r1-brief.md", 5L)));
    }
}
