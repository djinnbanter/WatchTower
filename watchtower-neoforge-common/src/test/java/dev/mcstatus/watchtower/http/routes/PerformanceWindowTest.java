package dev.mcstatus.watchtower.http.routes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R45 D15: {@code /api/performance/insights} and {@code /api/performance/dashboard} echo the window they
 * really used, and {@code data_hours} says how many hours of rows the answer can hold.
 */
class PerformanceWindowTest {

    @Test
    void unknownLabelIsAnsweredAsTheSpanUsed() {
        assertEquals("7d", OverviewRoutes.answeredWindow("24h"));
        assertEquals("7d", OverviewRoutes.answeredWindow("all"));
        assertEquals("7d", OverviewRoutes.answeredWindow(null));
        assertEquals("7d", OverviewRoutes.answeredWindow(" "));
    }

    @Test
    void knownLabelsStay() {
        assertEquals("7d", OverviewRoutes.answeredWindow("7d"));
        assertEquals("30d", OverviewRoutes.answeredWindow("30d"));
        assertEquals("30d", OverviewRoutes.answeredWindow("30D"));
    }

    @Test
    void dataHoursIsCutToRetention() {
        assertEquals(336, OverviewRoutes.dataHours(720, 14));
        assertEquals(168, OverviewRoutes.dataHours(168, 14));
        assertEquals(720, OverviewRoutes.dataHours(720, 30));
    }
}
